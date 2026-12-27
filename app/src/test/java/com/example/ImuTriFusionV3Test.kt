package com.example

import com.example.data.BattingStance
import com.example.sensor.ImuTriFusionV3
import com.example.sensor.SwingPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImuTriFusionV3Test {

  @Test
  fun `stationary gyro bias calibrates out and projected gravity yields zero linear accel`() {
    val fusion = ImuTriFusionV3()

    repeat(120) {
      fusion.update(
        dtSecRaw = 0.005f,
        rawGx = 0.04f,
        rawGy = -0.02f,
        rawGz = 0.03f,
        rawAx = 0f,
        rawAy = 0f,
        rawAz = ImuTriFusionV3.GRAVITY_MS2,
        hasRawAccel = true,
        linAx = 0f,
        linAy = 0f,
        linAz = 0f,
        hasFreshLinear = false,
        refQw = 1f,
        refQx = 0f,
        refQy = 0f,
        refQz = 0f,
        hasRefQuat = true,
        invertX = false,
        stance = BattingStance.RHB,
        sensitivity = 1.0f,
      )
    }

    assertTrue("Gyro bias X should converge near zero", abs(fusion.outGx) < 0.01f)
    assertTrue("Gyro bias Y should converge near zero", abs(fusion.outGy) < 0.01f)
    assertTrue("Gyro bias Z should converge near zero", abs(fusion.outGz) < 0.01f)
    assertTrue("Projected gravity should yield ~0 m/s² at rest", fusion.outLinearMag < 0.05f)
    assertTrue(fusion.outUsingProjectedGravity)
    assertEquals(SwingPhase.IDLE, fusion.outSwingPhase)
  }

  @Test
  fun `zeroStance snapshots conjugate so relative output quaternion becomes identity`() {
    val fusion = ImuTriFusionV3()
    // 90-degree rotation around Y axis: [cos(45), 0, sin(45), 0]
    val c = 0.70710677f
    fusion.update(
      dtSecRaw = 0.005f,
      rawGx = 0f,
      rawGy = 0f,
      rawGz = 0f,
      rawAx = 0f,
      rawAy = 0f,
      rawAz = ImuTriFusionV3.GRAVITY_MS2,
      hasRawAccel = true,
      linAx = 0f,
      linAy = 0f,
      linAz = 0f,
      hasFreshLinear = true,
      refQw = c,
      refQx = 0f,
      refQy = c,
      refQz = 0f,
      hasRefQuat = true,
      invertX = false,
      stance = BattingStance.RHB,
      sensitivity = 1.0f,
    )

    fusion.zeroStance()
    fusion.update(
      dtSecRaw = 0.005f,
      rawGx = 0f,
      rawGy = 0f,
      rawGz = 0f,
      rawAx = 0f,
      rawAy = 0f,
      rawAz = ImuTriFusionV3.GRAVITY_MS2,
      hasRawAccel = true,
      linAx = 0f,
      linAy = 0f,
      linAz = 0f,
      hasFreshLinear = true,
      refQw = c,
      refQx = 0f,
      refQy = c,
      refQz = 0f,
      hasRefQuat = true,
      invertX = false,
      stance = BattingStance.RHB,
      sensitivity = 1.0f,
    )

    assertEquals(1.0f, fusion.outQw, 1e-4f)
    assertEquals(0.0f, fusion.outQx, 1e-4f)
    assertEquals(0.0f, fusion.outQy, 1e-4f)
    assertEquals(0.0f, fusion.outQz, 1e-4f)
  }

  @Test
  fun `swing phase transitions cleanly from IDLE to ARMED to SWINGING and records peak`() {
    val fusion = ImuTriFusionV3()

    // Calm start
    fusion.update(
      dtSecRaw = 0.005f,
      rawGx = 0f, rawGy = 0f, rawGz = 0f,
      rawAx = 0f, rawAy = 0f, rawAz = ImuTriFusionV3.GRAVITY_MS2, hasRawAccel = true,
      linAx = 0f, linAy = 0f, linAz = 0f, hasFreshLinear = true,
      refQw = 1f, refQx = 0f, refQy = 0f, refQz = 0f, hasRefQuat = true,
      invertX = false, stance = BattingStance.RHB, sensitivity = 1.0f,
    )
    assertEquals(SwingPhase.IDLE, fusion.outSwingPhase)

    // Backlift pickup -> ARMED
    fusion.update(
      dtSecRaw = 0.005f,
      rawGx = 1.6f, rawGy = 0f, rawGz = 0f,
      rawAx = 0f, rawAy = 3.5f, rawAz = ImuTriFusionV3.GRAVITY_MS2, hasRawAccel = true,
      linAx = 0f, linAy = 3.5f, linAz = 0f, hasFreshLinear = true,
      refQw = 1f, refQx = 0f, refQy = 0f, refQz = 0f, hasRefQuat = true,
      invertX = false, stance = BattingStance.RHB, sensitivity = 1.0f,
    )
    assertEquals(SwingPhase.ARMED, fusion.outSwingPhase)

    // Explosive swing -> SWINGING
    fusion.update(
      dtSecRaw = 0.005f,
      rawGx = 6.0f, rawGy = 0f, rawGz = 0f,
      rawAx = 0f, rawAy = 14.0f, rawAz = ImuTriFusionV3.GRAVITY_MS2, hasRawAccel = true,
      linAx = 0f, linAy = 14.0f, linAz = 0f, hasFreshLinear = true,
      refQw = 1f, refQx = 0f, refQy = 0f, refQz = 0f, hasRefQuat = true,
      invertX = false, stance = BattingStance.RHB, sensitivity = 1.0f,
    )
    assertEquals(SwingPhase.SWINGING, fusion.outSwingPhase)
    assertTrue(fusion.outPeakAccelMs2 > 12f)
    assertTrue(fusion.outPeakGyroDegPerSec > 300f)
  }

  @Test
  fun `invertX and LHB mirror horizontal axis consistently`() {
    val fusion = ImuTriFusionV3()
    fusion.update(
      dtSecRaw = 0.005f,
      rawGx = 2.0f, rawGy = 0f, rawGz = 0f,
      rawAx = 5.0f, rawAy = 0f, rawAz = ImuTriFusionV3.GRAVITY_MS2, hasRawAccel = true,
      linAx = 5.0f, linAy = 0f, linAz = 0f, hasFreshLinear = true,
      refQw = 1f, refQx = 0f, refQy = 0f, refQz = 0f, hasRefQuat = true,
      invertX = true, stance = BattingStance.RHB, sensitivity = 1.0f,
    )
    assertTrue("RHB + invertX should negate gx", fusion.outGx < -1.5f)
    assertTrue("RHB + invertX should negate lx", fusion.outLx < -4.0f)

    fusion.update(
      dtSecRaw = 0.005f,
      rawGx = 2.0f, rawGy = 0f, rawGz = 0f,
      rawAx = 5.0f, rawAy = 0f, rawAz = ImuTriFusionV3.GRAVITY_MS2, hasRawAccel = true,
      linAx = 5.0f, linAy = 0f, linAz = 0f, hasFreshLinear = true,
      refQw = 1f, refQx = 0f, refQy = 0f, refQz = 0f, hasRefQuat = true,
      invertX = false, stance = BattingStance.LHB, sensitivity = 1.0f,
    )
    assertTrue("LHB mirrors horizontal X axis", fusion.outGx < -1.5f)
    assertTrue("LHB mirrors linear X acceleration", fusion.outLx < -4.0f)
  }
}
