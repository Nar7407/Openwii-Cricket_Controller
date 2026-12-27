package com.example.sensor

import com.example.data.BattingStance
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class SwingPhase(val label: String) {
  IDLE("IDLE"),
  ARMED("ARMED (BACKLIFT)"),
  SWINGING("SWINGING"),
}

data class TriFusionOutput(
  val qw: Float = 1f,
  val qx: Float = 0f,
  val qy: Float = 0f,
  val qz: Float = 0f,
  val lx: Float = 0f,
  val ly: Float = 0f,
  val lz: Float = 0f,
  val gx: Float = 0f,
  val gy: Float = 0f,
  val gz: Float = 0f,
  val linearAccelMag: Float = 0f,
  val gyroDegPerSec: Float = 0f,
  val peakAccelMs2: Float = 0f,
  val peakGyroDegPerSec: Float = 0f,
  val swingPhase: SwingPhase = SwingPhase.IDLE,
  val usingProjectedGravity: Boolean = false,
)

/**
 * `imu_tri_fusion_v3` tri-sensor fusion engine matching the website's DeviceMotion basis:
 * +X right across portrait screen, +Y up toward top speaker, +Z out of screen toward user.
 *
 * Fuses:
 * 1. Gyroscope (rad/s) with automatic stationary gyro-bias calibration
 * 2. Accelerometer (m/s²) + optional Linear Acceleration with quaternion-projected gravity subtraction
 * 3. Game Rotation Vector / Rotation Vector anchor via adaptive SLERP
 *    (alpha = 0.04 during fast swings, alpha = 0.15 when calm)
 *
 * Hot path is allocation-free using primitive fields and a single pre-allocated output snapshot.
 */
class ImuTriFusionV3 {

  // Fused world-to-device orientation quaternion [w, x, y, z]
  private var qW = 1f
  private var qX = 0f
  private var qY = 0f
  private var qZ = 0f
  private var initializedFromRef = false

  // Conjugate snapshot taken during ZERO STANCE
  private var zeroInvW = 1f
  private var zeroInvX = 0f
  private var zeroInvY = 0f
  private var zeroInvZ = 0f

  // Automatic stationary gyroscope bias estimate (rad/s)
  private var biasX = 0f
  private var biasY = 0f
  private var biasZ = 0f
  private var fastBiasSamplesLeft = 0

  // Swing phase & peak tracking
  private var currentPhase = SwingPhase.IDLE
  private var phaseHoldMs = 0f
  private var idleResetMs = 0f
  private var peakAccel = 0f
  private var peakGyroDeg = 0f

  // Latest zero-allocation output values
  @Volatile var outQw = 1f; private set
  @Volatile var outQx = 0f; private set
  @Volatile var outQy = 0f; private set
  @Volatile var outQz = 0f; private set

  @Volatile var outLx = 0f; private set
  @Volatile var outLy = 0f; private set
  @Volatile var outLz = 0f; private set

  @Volatile var outGx = 0f; private set
  @Volatile var outGy = 0f; private set
  @Volatile var outGz = 0f; private set

  @Volatile var outLinearMag = 0f; private set
  @Volatile var outGyroDegPerSec = 0f; private set
  @Volatile var outPeakAccelMs2 = 0f; private set
  @Volatile var outPeakGyroDegPerSec = 0f; private set
  @Volatile var outSwingPhase: SwingPhase = SwingPhase.IDLE; private set
  @Volatile var outUsingProjectedGravity = false; private set

  /**
   * Snapshots qZeroInv = conjugate(qFused), clears peak readouts, and triggers rapid
   * gyro-bias recalibration while the user holds stance calmly.
   */
  fun zeroStance() {
    zeroInvW = qW
    zeroInvX = -qX
    zeroInvY = -qY
    zeroInvZ = -qZ
    fastBiasSamplesLeft = 40
    peakAccel = 0f
    peakGyroDeg = 0f
    idleResetMs = 0f
    phaseHoldMs = 0f
    currentPhase = SwingPhase.IDLE
    outPeakAccelMs2 = 0f
    outPeakGyroDegPerSec = 0f
    outSwingPhase = SwingPhase.IDLE
  }

  fun reset() {
    qW = 1f; qX = 0f; qY = 0f; qZ = 0f
    zeroInvW = 1f; zeroInvX = 0f; zeroInvY = 0f; zeroInvZ = 0f
    biasX = 0f; biasY = 0f; biasZ = 0f
    fastBiasSamplesLeft = 0
    initializedFromRef = false
    peakAccel = 0f
    peakGyroDeg = 0f
    currentPhase = SwingPhase.IDLE
    phaseHoldMs = 0f
    idleResetMs = 0f
    outQw = 1f; outQx = 0f; outQy = 0f; outQz = 0f
    outLx = 0f; outLy = 0f; outLz = 0f
    outGx = 0f; outGy = 0f; outGz = 0f
    outLinearMag = 0f
    outGyroDegPerSec = 0f
    outPeakAccelMs2 = 0f
    outPeakGyroDegPerSec = 0f
    outSwingPhase = SwingPhase.IDLE
    outUsingProjectedGravity = false
  }

  fun update(
    dtSecRaw: Float,
    rawGx: Float,
    rawGy: Float,
    rawGz: Float,
    rawAx: Float,
    rawAy: Float,
    rawAz: Float,
    hasRawAccel: Boolean,
    linAx: Float,
    linAy: Float,
    linAz: Float,
    hasFreshLinear: Boolean,
    refQw: Float,
    refQx: Float,
    refQy: Float,
    refQz: Float,
    hasRefQuat: Boolean,
    invertX: Boolean,
    stance: BattingStance,
    sensitivity: Float,
  ) {
    val dt = dtSecRaw.coerceIn(0.0005f, 0.05f)
    val safeSens = sensitivity.coerceIn(0.5f, 1.5f)

    // 1. Stationary gyro-bias calibration
    val rawGyroMag = sqrt(rawGx * rawGx + rawGy * rawGy + rawGz * rawGz)
    val rawAccMag = if (hasRawAccel) sqrt(rawAx * rawAx + rawAy * rawAy + rawAz * rawAz) else GRAVITY_MS2
    val isCalmForBias = rawGyroMag < CALM_GYRO_RAD && abs(rawAccMag - GRAVITY_MS2) < CALM_ACC_TOLERANCE
    if (isCalmForBias) {
      val gain = if (fastBiasSamplesLeft > 0) {
        fastBiasSamplesLeft--
        0.15f
      } else {
        0.025f
      }
      biasX += gain * (rawGx - biasX)
      biasY += gain * (rawGy - biasY)
      biasZ += gain * (rawGz - biasZ)
    }

    // Bias-corrected angular velocity (rad/s)
    val cgx = rawGx - biasX
    val cgy = rawGy - biasY
    val cgz = rawGz - biasZ
    val corrGyroMag = sqrt(cgx * cgx + cgy * cgy + cgz * cgz)

    // 2. Initialize orientation immediately on first reference quaternion
    if (!initializedFromRef && hasRefQuat) {
      val rNorm = norm4(refQw, refQx, refQy, refQz)
      if (rNorm > 1e-5f) {
        qW = refQw / rNorm
        qX = refQx / rNorm
        qY = refQy / rNorm
        qZ = refQz / rNorm
        zeroInvW = qW
        zeroInvX = -qX
        zeroInvY = -qY
        zeroInvZ = -qZ
        initializedFromRef = true
      }
    } else {
      // Exact exponential map integration of bias-corrected gyroscope onto qFused
      integrateGyro(cgx, cgy, cgz, dt)
    }

    // 3. Adaptive SLERP anchor correction: alpha = 0.04 during fast swings, 0.15 when calm
    val prevLinEst = if (hasFreshLinear) {
      sqrt(linAx * linAx + linAy * linAy + linAz * linAz)
    } else {
      abs(rawAccMag - GRAVITY_MS2)
    }
    val isFastSwing = corrGyroMag > FAST_SWING_GYRO_RAD || prevLinEst > FAST_SWING_ACC_MS2
    val slerpAlpha = if (isFastSwing) ALPHA_FAST_SWING else ALPHA_CALM

    if (hasRefQuat) {
      slerpToward(refQw, refQx, refQy, refQz, slerpAlpha)
    } else if (hasRawAccel && rawAccMag > 2.0f && rawAccMag < 20.0f) {
      // Gravity tilt-only complementary correction when no rotation vector exists
      applyGravityTiltCorrection(rawAx / rawAccMag, rawAy / rawAccMag, rawAz / rawAccMag, slerpAlpha * 0.5f)
    }

    // 4. Quaternion-projected gravity subtraction: dynAcc = rawAcc - rotate(q_inv, [0, 0, 9.80665])
    var lx = 0f
    var ly = 0f
    var lz = 0f
    var usedProjected = false

    val hasValidLinear = hasFreshLinear &&
      linAx.isFinite() && linAy.isFinite() && linAz.isFinite() &&
      abs(linAx) < MAX_VALID_ACC_MS2 && abs(linAy) < MAX_VALID_ACC_MS2 && abs(linAz) < MAX_VALID_ACC_MS2

    if (hasRawAccel) {
      // Gravity in device frame = rotate(conjugate(qFused), [0, 0, g])
      val gBodyX = 2f * (qX * qZ - qW * qY) * GRAVITY_MS2
      val gBodyY = 2f * (qY * qZ + qW * qX) * GRAVITY_MS2
      val gBodyZ = (qW * qW - qX * qX - qY * qY + qZ * qZ) * GRAVITY_MS2
      val projX = rawAx - gBodyX
      val projY = rawAy - gBodyY
      val projZ = rawAz - gBodyZ

      if (hasValidLinear) {
        // Blend hardware linear acceleration with quaternion-projected dynamic acceleration
        lx = 0.75f * linAx + 0.25f * projX
        ly = 0.75f * linAy + 0.25f * projY
        lz = 0.75f * linAz + 0.25f * projZ
        usedProjected = false
      } else {
        lx = projX
        ly = projY
        lz = projZ
        usedProjected = true
      }
    } else if (hasValidLinear) {
      lx = linAx
      ly = linAy
      lz = linAz
    }

    // 5. Apply ZERO STANCE relative quaternion: qRel = normalize(qZeroInv * qFused)
    var relW = zeroInvW * qW - zeroInvX * qX - zeroInvY * qY - zeroInvZ * qZ
    var relX = zeroInvW * qX + zeroInvX * qW + zeroInvY * qZ - zeroInvZ * qY
    var relY = zeroInvW * qY - zeroInvX * qZ + zeroInvY * qW + zeroInvZ * qX
    var relZ = zeroInvW * qZ + zeroInvX * qY - zeroInvY * qX + zeroInvZ * qW
    val relNorm = norm4(relW, relX, relY, relZ)
    if (relNorm > 1e-6f) {
      relW /= relNorm; relX /= relNorm; relY /= relNorm; relZ /= relNorm
    } else {
      relW = 1f; relX = 0f; relY = 0f; relZ = 0f
    }

    // 6. Apply RHB / LHB + INVERT X-AXIS consistently with website convention
    val effectiveFlipX = if (stance == BattingStance.LHB) !invertX else invertX
    val finalQw = relW
    val finalQx = relX
    val finalQy = if (effectiveFlipX) -relY else relY
    val finalQz = if (effectiveFlipX) -relZ else relZ

    val finalLx = if (effectiveFlipX) -lx else lx
    val finalLy = ly
    val finalLz = lz

    val finalGx = if (effectiveFlipX) -cgx else cgx
    val finalGy = cgy
    val finalGz = cgz

    // 7. Swing phase state machine (IDLE / ARMED (BACKLIFT) / SWINGING) + peak meters
    val linMag = sqrt(finalLx * finalLx + finalLy * finalLy + finalLz * finalLz)
    val gyroDeg = (corrGyroMag * RAD_TO_DEG).toFloat()
    val dtMs = dt * 1000f

    val swingAccThreshold = SWING_ACC_BASE / safeSens
    val swingGyroThreshold = SWING_GYRO_DEG_BASE / safeSens
    val armedAccThreshold = ARMED_ACC_BASE / safeSens
    val armedGyroThreshold = ARMED_GYRO_DEG_BASE / safeSens

    when {
      linMag >= swingAccThreshold || gyroDeg >= swingGyroThreshold -> {
        currentPhase = SwingPhase.SWINGING
        phaseHoldMs = SWING_HOLD_MS
        idleResetMs = 0f
      }
      currentPhase == SwingPhase.SWINGING && phaseHoldMs > 0f -> {
        phaseHoldMs -= dtMs
        idleResetMs = 0f
      }
      linMag >= armedAccThreshold || gyroDeg >= armedGyroThreshold -> {
        currentPhase = SwingPhase.ARMED
        phaseHoldMs = ARMED_HOLD_MS
        idleResetMs = 0f
      }
      currentPhase == SwingPhase.ARMED && phaseHoldMs > 0f -> {
        phaseHoldMs -= dtMs
        idleResetMs = 0f
      }
      else -> {
        currentPhase = SwingPhase.IDLE
        idleResetMs += dtMs
        if (idleResetMs >= PEAK_DECAY_IDLE_MS) {
          peakAccel *= 0.92f
          peakGyroDeg *= 0.92f
          if (peakAccel < 0.2f) peakAccel = 0f
          if (peakGyroDeg < 5f) peakGyroDeg = 0f
        }
      }
    }

    if (linMag > peakAccel) peakAccel = linMag
    if (gyroDeg > peakGyroDeg) peakGyroDeg = gyroDeg

    // Publish atomic volatile outputs
    outQw = finalQw
    outQx = finalQx
    outQy = finalQy
    outQz = finalQz

    outLx = finalLx
    outLy = finalLy
    outLz = finalLz

    outGx = finalGx
    outGy = finalGy
    outGz = finalGz

    outLinearMag = linMag
    outGyroDegPerSec = gyroDeg
    outPeakAccelMs2 = peakAccel
    outPeakGyroDegPerSec = peakGyroDeg
    outSwingPhase = currentPhase
    outUsingProjectedGravity = usedProjected
  }

  private fun integrateGyro(gx: Float, gy: Float, gz: Float, dt: Float) {
    val omegaMag = sqrt(gx * gx + gy * gy + gz * gz)
    val dqW: Float
    val dqX: Float
    val dqY: Float
    val dqZ: Float
    if (omegaMag > 1e-6f) {
      val halfTheta = 0.5f * omegaMag * dt
      val s = sin(halfTheta) / omegaMag
      dqW = cos(halfTheta)
      dqX = gx * s
      dqY = gy * s
      dqZ = gz * s
    } else {
      dqW = 1f
      dqX = 0.5f * gx * dt
      dqY = 0.5f * gy * dt
      dqZ = 0.5f * gz * dt
    }

    val nw = qW * dqW - qX * dqX - qY * dqY - qZ * dqZ
    val nx = qW * dqX + qX * dqW + qY * dqZ - qZ * dqY
    val ny = qW * dqY - qX * dqZ + qY * dqW + qZ * dqX
    val nz = qW * dqZ + qX * dqY - qY * dqX + qZ * dqW
    val inv = 1f / norm4(nw, nx, ny, nz).coerceAtLeast(1e-6f)
    qW = nw * inv
    qX = nx * inv
    qY = ny * inv
    qZ = nz * inv
  }

  private fun slerpToward(tWIn: Float, tXIn: Float, tYIn: Float, tZIn: Float, alpha: Float) {
    val tNorm = norm4(tWIn, tXIn, tYIn, tZIn)
    if (tNorm < 1e-5f) return
    var tw = tWIn / tNorm
    var tx = tXIn / tNorm
    var ty = tYIn / tNorm
    var tz = tZIn / tNorm

    var dot = qW * tw + qX * tx + qY * ty + qZ * tz
    // Shortest-path hemisphere sign flip
    if (dot < 0f) {
      dot = -dot
      tw = -tw
      tx = -tx
      ty = -ty
      tz = -tz
    }

    val nw: Float
    val nx: Float
    val ny: Float
    val nz: Float
    if (dot > 0.9995f) {
      nw = qW + alpha * (tw - qW)
      nx = qX + alpha * (tx - qX)
      ny = qY + alpha * (ty - qY)
      nz = qZ + alpha * (tz - qZ)
    } else {
      val theta0 = acos(dot.coerceIn(-1f, 1f))
      val sinTheta0 = sin(theta0)
      val theta = theta0 * alpha
      val s0 = sin(theta0 - theta) / sinTheta0
      val s1 = sin(theta) / sinTheta0
      nw = s0 * qW + s1 * tw
      nx = s0 * qX + s1 * tx
      ny = s0 * qY + s1 * ty
      nz = s0 * qZ + s1 * tz
    }

    val inv = 1f / norm4(nw, nx, ny, nz).coerceAtLeast(1e-6f)
    qW = nw * inv
    qX = nx * inv
    qY = ny * inv
    qZ = nz * inv
  }

  private fun applyGravityTiltCorrection(ax: Float, ay: Float, az: Float, gain: Float) {
    // Expected unit gravity in device frame = conjugate(q) * [0, 0, 1]
    val ex = 2f * (qX * qZ - qW * qY)
    val ey = 2f * (qY * qZ + qW * qX)
    val ez = qW * qW - qX * qX - qY * qY + qZ * qZ
    // Cross product error (measured x expected)
    val errX = ay * ez - az * ey
    val errY = az * ex - ax * ez
    val errZ = ax * ey - ay * ex
    integrateGyro(errX * gain * 20f, errY * gain * 20f, errZ * gain * 20f, 0.005f)
  }

  private fun norm4(w: Float, x: Float, y: Float, z: Float): Float =
    sqrt(w * w + x * x + y * y + z * z)

  companion object {
    const val GRAVITY_MS2 = 9.80665f
    const val ALPHA_FAST_SWING = 0.04f
    const val ALPHA_CALM = 0.15f

    private const val RAD_TO_DEG = 180.0 / PI
    private const val CALM_GYRO_RAD = 0.14f
    private const val CALM_ACC_TOLERANCE = 0.7f
    private const val FAST_SWING_GYRO_RAD = 2.0f
    private const val FAST_SWING_ACC_MS2 = 4.0f
    private const val MAX_VALID_ACC_MS2 = 120f

    private const val ARMED_ACC_BASE = 2.0f
    private const val ARMED_GYRO_DEG_BASE = 65f
    private const val SWING_ACC_BASE = 6.5f
    private const val SWING_GYRO_DEG_BASE = 210f

    private const val SWING_HOLD_MS = 280f
    private const val ARMED_HOLD_MS = 350f
    private const val PEAK_DECAY_IDLE_MS = 2200f
  }
}
