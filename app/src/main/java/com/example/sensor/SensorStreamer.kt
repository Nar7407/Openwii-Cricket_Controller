package com.example.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.example.data.BattingStance
import com.example.model.SensorAvailability
import com.example.model.TelemetrySnapshot
import com.example.protocol.CricketProtocol
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Tri-sensor IMU capture & 200 Hz (configurable 120/200/250 Hz) UDP TX engine powered by ImuTriFusionV3.
 *
 * - Registers all sensors immediately on launch (200 Hz / 5000 us first, SENSOR_DELAY_GAME fallback).
 * - Copies latest raw samples into @Volatile fields in onSensorChanged (zero heap allocation).
 * - Dedicated ImuTxThread runs ImuTriFusionV3.update(dt) continuously so local HUD responds even while
 *   SEARCHING FOR PC..., and packs exact 56-byte Little-Endian CRK1 packets to <pcIp>:5005 when CONNECTED.
 */
class SensorStreamer(context: Context) : SensorEventListener {

  private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

  private val rotationSensor: Sensor? =
    sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
      ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

  private val linearAccelSensor: Sensor? =
    sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

  private val accelerometerSensor: Sensor? =
    sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

  private val gyroscopeSensor: Sensor? =
    sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

  private val fusion = ImuTriFusionV3()

  // Live registration status flags
  @Volatile private var regAccelOk = false
  @Volatile private var regLinearOk = false
  @Volatile private var regGyroOk = false
  @Volatile private var regRotationOk = false

  val availability: SensorAvailability
    get() = SensorAvailability(
      hasAccelerometer = regAccelOk,
      hasLinearAcceleration = regLinearOk,
      hasGyroscope = regGyroOk,
      hasRotationVector = regRotationOk,
    )

  // Dedicated high-priority threads
  private var sensorThread: HandlerThread? = null
  private var sensorHandler: Handler? = null
  private var txExecutor: ScheduledExecutorService? = null
  private var cmdThread: HandlerThread? = null
  private var cmdHandler: Handler? = null

  // Single reusable UDP socket & pre-allocated Little-Endian buffers
  @Volatile private var udpSocket: DatagramSocket? = null
  private var cachedTargetIp: String? = null
  private var cachedTargetPort: Int = -1
  private var cachedTargetAddress: InetAddress? = null

  private val crk1Bytes = ByteArray(CricketProtocol.CRK1_SIZE_BYTES)
  private val crk1Buffer = ByteBuffer.wrap(crk1Bytes).order(ByteOrder.LITTLE_ENDIAN)
  private var crk1Packet: DatagramPacket? = null

  private val crk2Bytes = ByteArray(CricketProtocol.CRK2_SIZE_BYTES)
  private val crk2Buffer = ByteBuffer.wrap(crk2Bytes).order(ByteOrder.LITTLE_ENDIAN)
  private var crk2Packet: DatagramPacket? = null

  // Scratch array confined strictly to sensorThread
  private val rotQuatScratch = floatArrayOf(1f, 0f, 0f, 0f)

  // Raw sensor samples written in onSensorChanged, fused on ImuTxThread
  @Volatile private var rawRefQw: Float = 1f
  @Volatile private var rawRefQx: Float = 0f
  @Volatile private var rawRefQy: Float = 0f
  @Volatile private var rawRefQz: Float = 0f
  @Volatile private var hasRefQuat: Boolean = false

  @Volatile private var rawAx: Float = 0f
  @Volatile private var rawAy: Float = 0f
  @Volatile private var rawAz: Float = ImuTriFusionV3.GRAVITY_MS2
  @Volatile private var hasRawAccel: Boolean = false

  @Volatile private var rawLinX: Float = 0f
  @Volatile private var rawLinY: Float = 0f
  @Volatile private var rawLinZ: Float = 0f
  @Volatile private var lastLinearEventMs: Long = 0L

  @Volatile private var rawGx: Float = 0f
  @Volatile private var rawGy: Float = 0f
  @Volatile private var rawGz: Float = 0f

  @Volatile private var hasAnySensorEvent: Boolean = false

  // Configuration controlled live by Settings sheet
  @Volatile private var targetIp: String? = null
  @Volatile private var targetPort: Int = CricketProtocol.DEFAULT_SENSOR_PORT
  @Volatile private var invertX: Boolean = false
  @Volatile private var stance: BattingStance = BattingStance.RHB
  @Volatile private var sensitivity: Float = 1.0f
  @Volatile private var rateCapHz: Int = 200
  @Volatile private var lastError: String? = null

  private val pendingZeroStance = AtomicBoolean(false)
  private val sensorsRunning = AtomicBoolean(false)
  private val seqCounter = AtomicInteger(0)
  private val totalPacketsSent = AtomicLong(0L)

  // Exact CRK1 packets sent per second calculation
  private var lastTickNs: Long = 0L
  private var lastHzSampleNs: Long = 0L
  private var lastHzPacketCount: Long = 0L
  @Volatile private var measuredTxHz: Int = 0

  fun startSensors(
    rateCapHz: Int,
    invertX: Boolean,
    stance: BattingStance,
    sensitivity: Float,
  ) {
    this.invertX = invertX
    this.stance = stance
    this.sensitivity = sensitivity.coerceIn(0.5f, 1.5f)
    val safeRate = rateCapHz.coerceIn(60, 250)
    val rateChanged = this.rateCapHz != safeRate
    this.rateCapHz = safeRate

    if (!sensorsRunning.compareAndSet(false, true)) {
      if (rateChanged) restartTxScheduler()
      return
    }

    lastError = null
    fusion.reset()
    pendingZeroStance.set(false)
    seqCounter.set(0)
    totalPacketsSent.set(0L)
    lastTickNs = SystemClock.elapsedRealtimeNanos()
    lastHzSampleNs = lastTickNs
    lastHzPacketCount = 0L
    measuredTxHz = 0
    hasAnySensorEvent = false
    hasRefQuat = false
    hasRawAccel = false
    lastLinearEventMs = 0L

    // 1. Register sensors on dedicated URGENT_AUDIO HandlerThread
    val sThread = HandlerThread("ImuSensorThread", Process.THREAD_PRIORITY_URGENT_AUDIO)
    sThread.start()
    val sHandler = Handler(sThread.looper)
    sensorThread = sThread
    sensorHandler = sHandler

    sHandler.post {
      regRotationOk = registerSensorSafe(rotationSensor, sHandler, "ROT")
      regLinearOk = registerSensorSafe(linearAccelSensor, sHandler, "LIN")
      regAccelOk = registerSensorSafe(accelerometerSensor, sHandler, "ACC")
      regGyroOk = registerSensorSafe(gyroscopeSensor, sHandler, "GYR")

      if (!regAccelOk && !regLinearOk && !regGyroOk && !regRotationOk) {
        lastError = "no_sensors_registered"
      }
    }

    // 2. Open reusable UDP socket for CRK1/CRK2
    val cThread = HandlerThread("ImuCmdThread", Process.THREAD_PRIORITY_URGENT_AUDIO)
    cThread.start()
    val cHandler = Handler(cThread.looper)
    cmdThread = cThread
    cmdHandler = cHandler

    cHandler.post {
      ensureSocketOpen()
    }

    // 3. Start decoupled fixed-rate tri-fusion + CRK1 TX loop (default 200 Hz)
    restartTxScheduler()
  }

  private fun registerSensorSafe(sensor: Sensor?, handler: Handler, label: String): Boolean {
    if (sensor == null) return false
    // Attempt 1: 5000 us (200 Hz) — safe and fast on Android 12–15
    try {
      if (sensorManager.registerListener(this, sensor, 5000, handler)) {
        return true
      }
    } catch (se: SecurityException) {
      Log.w(TAG, "$label 200Hz denied (${se.message}); falling back to SENSOR_DELAY_GAME")
    } catch (e: Exception) {
      Log.w(TAG, "$label 200Hz error (${e.message}); falling back to SENSOR_DELAY_GAME")
    }

    // Attempt 2: Safe fallback SENSOR_DELAY_GAME (~50–100 Hz)
    return try {
      val ok = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, handler)
      if (!ok) {
        lastError = "${label}_reg_false"
      }
      ok
    } catch (e: Exception) {
      lastError = "${label}_${e.javaClass.simpleName}"
      Log.e(TAG, "$label fallback registration failed", e)
      false
    }
  }

  private fun restartTxScheduler() {
    txExecutor?.shutdownNow()
    txExecutor = null
    if (!sensorsRunning.get()) return

    val periodUs = (1_000_000L / rateCapHz.coerceIn(60, 250).toLong()).coerceAtLeast(4000L)
    val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
      Thread({
        try {
          Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Exception) {
        }
        runnable.run()
      }, "ImuTxThread").apply { isDaemon = true }
    }
    txExecutor = executor
    lastTickNs = SystemClock.elapsedRealtimeNanos()
    executor.scheduleAtFixedRate(
      { runFusionAndTransmit() },
      periodUs,
      periodUs,
      TimeUnit.MICROSECONDS,
    )
  }

  private fun ensureSocketOpen(): DatagramSocket? {
    val existing = udpSocket
    if (existing != null && !existing.isClosed) return existing
    return try {
      DatagramSocket().apply {
        reuseAddress = true
        sendBufferSize = 64 * 1024
        try {
          trafficClass = 0xB8 // DSCP EF low-latency hint
        } catch (_: Exception) {
        }
      }.also { udpSocket = it }
    } catch (e: Exception) {
      lastError = "sock_${e.javaClass.simpleName}"
      Log.e(TAG, "Failed to open CRK1 UDP socket", e)
      null
    }
  }

  fun setTarget(ip: String?, port: Int = CricketProtocol.DEFAULT_SENSOR_PORT) {
    if (ip.isNullOrBlank()) {
      targetIp = null
      measuredTxHz = 0
      return
    }
    val clean = CricketProtocol.normalizeIp(ip)
    if (!CricketProtocol.isValidIpv4(clean)) {
      lastError = "bad_ip"
      return
    }
    if (targetIp != clean || targetPort != port) {
      seqCounter.set(0)
      lastHzSampleNs = SystemClock.elapsedRealtimeNanos()
      lastHzPacketCount = totalPacketsSent.get()
    }
    targetPort = port.coerceIn(1, 65535)
    targetIp = clean
  }

  fun updateConfig(
    rateCapHz: Int,
    invertX: Boolean,
    stance: BattingStance,
    sensitivity: Float,
  ) {
    this.invertX = invertX
    this.stance = stance
    this.sensitivity = sensitivity.coerceIn(0.5f, 1.5f)
    val safeRate = rateCapHz.coerceIn(60, 250)
    if (this.rateCapHz != safeRate) {
      this.rateCapHz = safeRate
      if (sensorsRunning.get()) {
        restartTxScheduler()
      }
    }
  }

  /**
   * Snapshots qZeroInv = conjugate(qFused) atomically on the fusion thread and resets gyro bias.
   */
  fun zeroStance() {
    pendingZeroStance.set(true)
  }

  fun sendCommand(cmdId: Int, payload: Int = 0) {
    if (cmdId == CricketProtocol.CommandId.ZERO_STANCE) {
      zeroStance()
    }
    val ip = targetIp ?: return
    val port = targetPort
    val handler = cmdHandler ?: return
    handler.post {
      val socket = ensureSocketOpen() ?: return@post
      try {
        val address = resolveTarget(ip, port) ?: return@post
        CricketProtocol.encodeCrk2Into(crk2Buffer, cmdId, payload)
        val packet = crk2Packet?.also {
          it.address = address
          it.port = port
          it.length = CricketProtocol.CRK2_SIZE_BYTES
        } ?: DatagramPacket(crk2Bytes, CricketProtocol.CRK2_SIZE_BYTES, address, port).also {
          crk2Packet = it
        }
        socket.send(packet)
      } catch (e: Exception) {
        lastError = "cmd_${e.javaClass.simpleName}"
      }
    }
  }

  private fun resolveTarget(ip: String, port: Int): InetAddress? {
    if (cachedTargetIp == ip && cachedTargetPort == port && cachedTargetAddress != null) {
      return cachedTargetAddress
    }
    return try {
      val addr = InetAddress.getByName(ip)
      cachedTargetIp = ip
      cachedTargetPort = port
      cachedTargetAddress = addr
      addr
    } catch (e: Exception) {
      lastError = "dns_${e.javaClass.simpleName}"
      null
    }
  }

  private fun runFusionAndTransmit() {
    val nowNs = SystemClock.elapsedRealtimeNanos()
    val dtSec = if (lastTickNs > 0L) (nowNs - lastTickNs) / 1_000_000_000f else 0.005f
    lastTickNs = nowNs

    if (!hasAnySensorEvent) return

    val nowMs = SystemClock.elapsedRealtime()
    val hasFreshLinear = regLinearOk && (nowMs - lastLinearEventMs <= 300L)

    // Always run imu_tri_fusion_v3 so local gauge reacts immediately even while SEARCHING
    fusion.update(
      dtSecRaw = dtSec,
      rawGx = rawGx,
      rawGy = rawGy,
      rawGz = rawGz,
      rawAx = rawAx,
      rawAy = rawAy,
      rawAz = rawAz,
      hasRawAccel = hasRawAccel,
      linAx = rawLinX,
      linAy = rawLinY,
      linAz = rawLinZ,
      hasFreshLinear = hasFreshLinear,
      refQw = rawRefQw,
      refQx = rawRefQx,
      refQy = rawRefQy,
      refQz = rawRefQz,
      hasRefQuat = hasRefQuat,
      invertX = invertX,
      stance = stance,
      sensitivity = sensitivity,
    )

    if (pendingZeroStance.compareAndSet(true, false)) {
      fusion.zeroStance()
    }

    val ip = targetIp ?: return
    val port = targetPort
    val socket = ensureSocketOpen() ?: return
    val address = resolveTarget(ip, port) ?: return

    val seq = seqCounter.incrementAndGet() // starts at 1
    val timestampUs = nowNs / 1000L

    CricketProtocol.encodeCrk1Into(
      buffer = crk1Buffer,
      seq = seq,
      timestampUs = timestampUs,
      qw = fusion.outQw,
      qx = fusion.outQx,
      qy = fusion.outQy,
      qz = fusion.outQz,
      lx = fusion.outLx,
      ly = fusion.outLy,
      lz = fusion.outLz,
      gx = fusion.outGx,
      gy = fusion.outGy,
      gz = fusion.outGz,
    )

    try {
      val packet = crk1Packet?.also {
        it.address = address
        it.port = port
        it.length = CricketProtocol.CRK1_SIZE_BYTES
      } ?: DatagramPacket(crk1Bytes, CricketProtocol.CRK1_SIZE_BYTES, address, port).also {
        crk1Packet = it
      }
      socket.send(packet)
      totalPacketsSent.incrementAndGet()
    } catch (e: Exception) {
      lastError = "tx_${e.javaClass.simpleName}"
    }
  }

  override fun onSensorChanged(event: SensorEvent) {
    when (event.sensor.type) {
      Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR -> {
        SensorManager.getQuaternionFromVector(rotQuatScratch, event.values)
        rawRefQw = rotQuatScratch[0]
        rawRefQx = rotQuatScratch[1]
        rawRefQy = rotQuatScratch[2]
        rawRefQz = rotQuatScratch[3]
        hasRefQuat = true
        hasAnySensorEvent = true
      }

      Sensor.TYPE_LINEAR_ACCELERATION -> {
        rawLinX = event.values[0]
        rawLinY = event.values[1]
        rawLinZ = event.values[2]
        lastLinearEventMs = SystemClock.elapsedRealtime()
        hasAnySensorEvent = true
      }

      Sensor.TYPE_ACCELEROMETER -> {
        rawAx = event.values[0]
        rawAy = event.values[1]
        rawAz = event.values[2]
        hasRawAccel = true
        hasAnySensorEvent = true
      }

      Sensor.TYPE_GYROSCOPE -> {
        rawGx = event.values[0]
        rawGy = event.values[1]
        rawGz = event.values[2]
        hasAnySensorEvent = true
      }
    }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
    // Keep hot path allocation-free.
  }

  fun snapshotTelemetry(rttMs: Int?): TelemetrySnapshot {
    val nowNs = SystemClock.elapsedRealtimeNanos()
    val sent = totalPacketsSent.get()
    val elapsedNs = nowNs - lastHzSampleNs
    if (elapsedNs >= 500_000_000L) {
      val delta = (sent - lastHzPacketCount).coerceAtLeast(0L)
      measuredTxHz = if (targetIp == null) {
        0
      } else {
        ((delta * 1_000_000_000L) / elapsedNs).toInt().coerceAtLeast(0)
      }
      lastHzSampleNs = nowNs
      lastHzPacketCount = sent
    }

    return TelemetrySnapshot(
      measuredHz = measuredTxHz,
      rttMs = rttMs,
      linearAccelMag = fusion.outLinearMag,
      gyroDegPerSec = fusion.outGyroDegPerSec,
      peakAccelMs2 = fusion.outPeakAccelMs2,
      peakGyroDegPerSec = fusion.outPeakGyroDegPerSec,
      swingPhase = fusion.outSwingPhase,
      isUsingProjectedGravity = fusion.outUsingProjectedGravity,
      packetCount = sent,
      lastError = lastError,
    )
  }

  fun stopSensors() {
    if (!sensorsRunning.compareAndSet(true, false)) return
    targetIp = null
    measuredTxHz = 0

    txExecutor?.shutdownNow()
    txExecutor = null

    val sHandler = sensorHandler
    val sThread = sensorThread
    sensorHandler = null
    sensorThread = null
    if (sHandler != null) {
      sHandler.post {
        try {
          sensorManager.unregisterListener(this)
        } catch (_: Exception) {
        }
      }
      sThread?.quitSafely()
    } else {
      try {
        sensorManager.unregisterListener(this)
      } catch (_: Exception) {
      }
    }

    val cHandler = cmdHandler
    val cThread = cmdThread
    cmdHandler = null
    cmdThread = null
    if (cHandler != null) {
      cHandler.post {
        try {
          udpSocket?.close()
        } catch (_: Exception) {
        }
        udpSocket = null
        crk1Packet = null
        crk2Packet = null
        cachedTargetAddress = null
        cachedTargetIp = null
      }
      cThread?.quitSafely()
    } else {
      try {
        udpSocket?.close()
      } catch (_: Exception) {
      }
      udpSocket = null
    }
  }

  companion object {
    private const val TAG = "SensorStreamer"
  }
}
