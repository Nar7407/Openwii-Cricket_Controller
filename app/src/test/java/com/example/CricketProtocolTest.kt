package com.example

import com.example.network.AutoConnectManager
import com.example.protocol.CricketProtocol
import com.example.protocol.GravityHighPassFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CricketProtocolTest {

  @Test
  fun `encodeCrk1Into writes exact 56 byte little endian layout`() {
    val bytes = ByteArray(CricketProtocol.CRK1_SIZE_BYTES)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    CricketProtocol.encodeCrk1Into(
      buffer = buffer,
      seq = 42,
      timestampUs = 123_456_789L,
      qw = 0.7071f,
      qx = 0.0f,
      qy = 0.7071f,
      qz = 0.0f,
      lx = 1.5f,
      ly = -2.25f,
      lz = 9.75f,
      gx = 0.5f,
      gy = -1.0f,
      gz = 3.25f,
    )

    val reader = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals(56, buffer.position())
    assertEquals(0x43524B31, reader.int)
    assertEquals(42, reader.int)
    assertEquals(123_456_789L, reader.long)
    assertEquals(0.7071f, reader.float, 1e-5f)
    assertEquals(0.0f, reader.float, 1e-5f)
    assertEquals(0.7071f, reader.float, 1e-5f)
    assertEquals(0.0f, reader.float, 1e-5f)
    assertEquals(1.5f, reader.float, 1e-5f)
    assertEquals(-2.25f, reader.float, 1e-5f)
    assertEquals(9.75f, reader.float, 1e-5f)
    assertEquals(0.5f, reader.float, 1e-5f)
    assertEquals(-1.0f, reader.float, 1e-5f)
    assertEquals(3.25f, reader.float, 1e-5f)
  }

  @Test
  fun `buildPingPacket writes strict 12 byte little endian CRK2 PING`() {
    val bytes = AutoConnectManager.buildPingPacket(pingToken = 77)
    assertEquals(12, bytes.size)
    // Verify raw Little-Endian byte sequence for 0x43524B32: 0x32, 0x4B, 0x52, 0x43
    assertEquals(0x32.toByte(), bytes[0])
    assertEquals(0x4B.toByte(), bytes[1])
    assertEquals(0x52.toByte(), bytes[2])
    assertEquals(0x43.toByte(), bytes[3])
    val reader = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals(0x43524B32, reader.int)
    assertEquals(6, reader.int)
    assertEquals(77, reader.int)
  }

  @Test
  fun `decodeCrk3 validates magic clamps intensity and reads token`() {
    val bytes = ByteArray(16)
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
      putInt(0x43524B33)
      putInt(CricketProtocol.FeedbackEventId.SWEET_SPOT_HIT)
      putFloat(1.4f)
      putInt(35)
    }

    val event = CricketProtocol.decodeCrk3(bytes)
    assertNotNull(event)
    assertEquals(CricketProtocol.FeedbackEventId.SWEET_SPOT_HIT, event!!.eventId)
    assertEquals(1.0f, event.intensity, 1e-5f)
    assertEquals(35, event.durationOrToken)

    bytes[0] = 0x00
    assertNull(CricketProtocol.decodeCrk3(bytes))
    assertNull(CricketProtocol.decodeCrk3(ByteArray(8)))
  }

  @Test
  fun `collectProbeTargets prioritizes override lastIp subnet broadcasts and global broadcast`() {
    val targets = AutoConnectManager.collectProbeTargets(
      manualOverrideIp = "192.168.1.50",
      lastKnownIp = "192.168.1.12",
      subnetBroadcasts = listOf("192.168.1.255", "192.168.1.255"),
    )
    assertEquals(
      listOf("192.168.1.50", "192.168.1.12", "192.168.1.255", "255.255.255.255"),
      targets,
    )
  }

  @Test
  fun `parsePairingPayload parses UDP 5006 beacons and normalizes ipv6 mapped sender`() {
    val broadcastJson =
      """{"app":"OPENWII_CRICKET","v":1,"host":"LAPTOP-WIN","udpPort":5005,"feedbackPort":5007}"""
    val parsed = CricketProtocol.parsePairingPayload(broadcastJson, fallbackSenderIp = "::ffff:192.168.1.12")
    assertNotNull(parsed)
    assertEquals("LAPTOP-WIN", parsed!!.host)
    assertEquals("192.168.1.12", parsed.ip)
    assertEquals(5005, parsed.udpPort)
    assertEquals(5007, parsed.feedbackPort)

    assertNull(CricketProtocol.parsePairingPayload("""{"app":"OTHER","host":"X"}""", "192.168.1.2"))
  }

  @Test
  fun `isValidIpv4 validates strictly`() {
    assertTrue(CricketProtocol.isValidIpv4("192.168.1.12"))
    assertFalse(CricketProtocol.isValidIpv4("999.168.1.1"))
    assertFalse(CricketProtocol.isValidIpv4("LAPTOP-WIN.local"))
    assertFalse(CricketProtocol.isValidIpv4(""))
  }

  @Test
  fun `gravity high pass filter settles near zero when stationary`() {
    val filter = GravityHighPassFilter(alpha = 0.85f)
    var out = floatArrayOf(0f, 0f, 0f)
    repeat(30) {
      out = filter.filter(0.0f, 9.81f, 0.0f)
    }
    assertTrue(abs(out[0]) < 0.05f)
    assertTrue(abs(out[1]) < 0.05f)
    assertTrue(abs(out[2]) < 0.05f)
  }
}
