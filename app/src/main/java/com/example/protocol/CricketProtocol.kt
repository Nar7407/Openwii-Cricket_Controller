package com.example.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

/**
 * Exact binary LAN UDP protocol shared byte-for-byte with OpenWii Cricket (Windows).
 * All multi-byte integers and floats are encoded in Little-Endian byte order.
 */
object CricketProtocol {
  const val APP_IDENTIFIER = "OPENWII_CRICKET"
  const val PROTOCOL_VERSION = 1

  const val DEFAULT_SENSOR_PORT = 5005
  const val DEFAULT_DISCOVERY_PORT = 5006
  const val DEFAULT_FEEDBACK_PORT = 5007

  /** ASCII "CRK1" in big-endian integer hex representation (0x43 'C', 0x52 'R', 0x4B 'K', 0x31 '1'). */
  const val MAGIC_CRK1 = 0x43524B31
  const val MAGIC_CRK2 = 0x43524B32
  const val MAGIC_CRK3 = 0x43524B33

  const val CRK1_SIZE_BYTES = 56
  const val CRK2_SIZE_BYTES = 12
  const val CRK3_SIZE_BYTES = 16

  private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
  private val HOST_REGEX = Regex("""^[a-zA-Z0-9][a-zA-Z0-9.\-]{0,253}$""")
  private val URI_SCHEME_REGEX = Regex("""^openwii://""", RegexOption.IGNORE_CASE)

  object CommandId {
    const val ZERO_STANCE = 1
    const val PUSH_RUN = 2
    const val STAY_RUN = 3
    const val DRS_REVIEW = 4
    const val PAUSE_TOGGLE = 5
    const val PING = 6
  }

  object FeedbackEventId {
    const val RELEASE_TICK = 1
    const val SWEET_SPOT_HIT = 2
    const val EDGE_HIT = 3
    const val BOWLED_WICKET = 4
    const val ZERO_CONFIRM = 5
    const val RUNNING_PROMPT_ON = 6
    const val RUNNING_PROMPT_OFF = 7
    const val DRS_PROMPT_ON = 8
    const val PONG = 9
  }

  /**
   * Encodes a 56-byte CRK1 sensor packet into a pre-allocated Little-Endian ByteBuffer
   * with zero heap allocation.
   *
   * Layout:
   * - [0..3]   Int       Magic 0x43524B31
   * - [4..7]   Int       Monotonic seq
   * - [8..15]  Long      timestampUs (elapsedRealtimeNanos / 1000L)
   * - [16..31] Float[4]  qw, qx, qy, qz
   * - [32..43] Float[3]  lx, ly, lz
   * - [44..55] Float[3]  gx, gy, gz
   */
  fun encodeCrk1Into(
    buffer: ByteBuffer,
    seq: Int,
    timestampUs: Long,
    qw: Float,
    qx: Float,
    qy: Float,
    qz: Float,
    lx: Float,
    ly: Float,
    lz: Float,
    gx: Float,
    gy: Float,
    gz: Float,
  ) {
    buffer.order(ByteOrder.LITTLE_ENDIAN)
    buffer.clear()
    buffer.putInt(MAGIC_CRK1)
    buffer.putInt(seq)
    buffer.putLong(timestampUs)
    buffer.putFloat(qw)
    buffer.putFloat(qx)
    buffer.putFloat(qy)
    buffer.putFloat(qz)
    buffer.putFloat(lx)
    buffer.putFloat(ly)
    buffer.putFloat(lz)
    buffer.putFloat(gx)
    buffer.putFloat(gy)
    buffer.putFloat(gz)
  }

  /**
   * Encodes a 12-byte CRK2 command packet into a pre-allocated Little-Endian ByteBuffer.
   *
   * Layout:
   * - [0..3]  Int  Magic 0x43524B32
   * - [4..7]  Int  cmdId
   * - [8..11] Int  payload (sequence token for PING, 0 otherwise)
   */
  fun encodeCrk2Into(buffer: ByteBuffer, cmdId: Int, payload: Int = 0) {
    buffer.order(ByteOrder.LITTLE_ENDIAN)
    buffer.clear()
    buffer.putInt(MAGIC_CRK2)
    buffer.putInt(cmdId)
    buffer.putInt(payload)
  }

  fun encodeCrk2(cmdId: Int, payload: Int = 0): ByteArray {
    val bytes = ByteArray(CRK2_SIZE_BYTES)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    encodeCrk2Into(buffer, cmdId, payload)
    return bytes
  }

  /**
   * Decodes a 16-byte Little-Endian CRK3 haptics & match-state event packet.
   * Returns null if packet is too short or magic does not match 0x43524B33.
   */
  fun decodeCrk3(bytes: ByteArray, length: Int = bytes.size): Crk3Event? {
    if (length < CRK3_SIZE_BYTES || bytes.size < CRK3_SIZE_BYTES) return null
    val buffer = ByteBuffer.wrap(bytes, 0, CRK3_SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    val magic = buffer.int
    if (magic != MAGIC_CRK3) return null
    val eventId = buffer.int
    val rawIntensity = buffer.float
    val intensity = if (rawIntensity.isNaN()) 0f else rawIntensity.coerceIn(0f, 1f)
    val durationOrToken = buffer.int
    return Crk3Event(eventId = eventId, intensity = intensity, durationOrToken = durationOrToken)
  }

  /**
   * Unified forgiving parser shared by BOTH UDP 5006 discovery beacons and QR pairing codes.
   *
   * Accepts:
   * 1. Standard JSON: {"app":"OPENWII_CRICKET","v":1,"ip":"192.168.1.12","host":"PC","udpPort":5005,"feedbackPort":5007}
   * 2. Alternate JSON keys: ip | hostIp | address; udpPort | port (default 5005); feedbackPort (default 5007);
   *    case-insensitive app matching (and allows omitted app key if valid IPv4 is present).
   * 3. Plain text / URI fallback: 192.168.x.x, 192.168.x.x:5005, or openwii://192.168.x.x:5005.
   */
  fun parsePairingPayload(
    rawInput: String,
    fallbackSenderIp: String? = null,
    requireIpv4: Boolean = true,
  ): DiscoveredPcPayload? {
    val trimmed = rawInput.trim().trim('\u0000', '\uFEFF')
    if (trimmed.isEmpty()) return null

    // JSON payload path
    if (trimmed.startsWith("{")) {
      return runCatching {
        val obj = JSONObject(trimmed)
        val app = obj.optString("app", "").trim()
        if (app.isNotEmpty() && !app.equals(APP_IDENTIFIER, ignoreCase = true)) {
          return@runCatching null
        }

        val version = parseOptionalPort(obj, "v", PROTOCOL_VERSION)

        val rawIp = firstNonBlank(
          obj.optString("ip", ""),
          obj.optString("hostIp", ""),
          obj.optString("address", ""),
        )
        val candidateIp = normalizeIp(rawIp.ifEmpty { fallbackSenderIp.orEmpty() })
        if (requireIpv4) {
          if (!isValidIpv4(candidateIp)) return@runCatching null
        } else {
          if (!isValidHostOrIp(candidateIp)) return@runCatching null
        }

        val udpPort = parseOptionalPort(obj, "udpPort", parseOptionalPort(obj, "port", DEFAULT_SENSOR_PORT))
        if (udpPort !in 1..65535) return@runCatching null

        val feedbackPort = parseOptionalPort(obj, "feedbackPort", DEFAULT_FEEDBACK_PORT)
        if (feedbackPort !in 1..65535) return@runCatching null

        val host = obj.optString("host", "").trim().ifEmpty { candidateIp }

        DiscoveredPcPayload(
          host = host,
          ip = candidateIp,
          udpPort = udpPort,
          feedbackPort = feedbackPort,
          version = version,
        )
      }.getOrNull()
    }

    // Plain text / openwii:// URI fallback (e.g. "192.168.1.12", "192.168.1.12:5005", "openwii://192.168.1.12:5005")
    val withoutScheme = trimmed
      .replace(URI_SCHEME_REGEX, "")
      .substringBefore("/")
      .substringBefore("?")
      .trim()

    if (withoutScheme.isEmpty()) return null

    val colonIndex = withoutScheme.lastIndexOf(':')
    val ipPart: String
    val portPart: Int
    if (colonIndex > 0) {
      ipPart = normalizeIp(withoutScheme.substring(0, colonIndex))
      val parsedPort = withoutScheme.substring(colonIndex + 1).trim().toIntOrNull() ?: return null
      if (parsedPort !in 1..65535) return null
      portPart = parsedPort
    } else {
      ipPart = normalizeIp(withoutScheme)
      portPart = DEFAULT_SENSOR_PORT
    }

    if (!isValidIpv4(ipPart)) return null

    return DiscoveredPcPayload(
      host = ipPart,
      ip = ipPart,
      udpPort = portPart,
      feedbackPort = DEFAULT_FEEDBACK_PORT,
      version = PROTOCOL_VERSION,
    )
  }

  /**
   * Backward-compatible alias for discovery beacon parsing.
   */
  fun parseDiscoveryPayload(jsonText: String, fallbackSenderIp: String? = null): DiscoveredPcPayload? {
    val trimmed = jsonText.trim()
    if (!trimmed.startsWith("{")) return null
    return parsePairingPayload(trimmed, fallbackSenderIp = fallbackSenderIp, requireIpv4 = true)
  }

  /**
   * Formats a raw QR scan error message with up to the first 60 sanitized characters.
   */
  fun formatInvalidQrError(rawValue: String): String {
    val sanitized = rawValue
      .replace("\r", " ")
      .replace("\n", " ")
      .trim()
      .take(60)
    return "Invalid QR: \"$sanitized\""
  }

  /**
   * Strips leading slashes and IPv4-mapped IPv6 prefixes (e.g. "::ffff:192.168.1.12").
   */
  fun normalizeIp(raw: String): String {
    var s = raw.trim().removePrefix("/")
    if (s.startsWith("::ffff:", ignoreCase = true)) {
      s = s.substring(7)
    }
    return s.trim()
  }

  fun isValidIpv4(input: String): Boolean {
    val trimmed = input.trim()
    if (!IPV4_REGEX.matches(trimmed)) return false
    return trimmed.split('.').all { part ->
      val value = part.toIntOrNull() ?: return@all false
      value in 0..255
    }
  }

  fun isValidHostOrIp(input: String): Boolean {
    val trimmed = input.trim()
    if (trimmed.isEmpty() || trimmed.contains(" ")) return false
    if (IPV4_REGEX.matches(trimmed)) return isValidIpv4(trimmed)
    return HOST_REGEX.matches(trimmed)
  }

  private fun firstNonBlank(vararg values: String): String {
    for (v in values) {
      val t = v.trim()
      if (t.isNotEmpty() && !t.equals("null", ignoreCase = true)) return t
    }
    return ""
  }

  private fun parseOptionalPort(obj: JSONObject, key: String, default: Int): Int {
    if (!obj.has(key) || obj.isNull(key)) return default
    val raw = obj.opt(key) ?: return default
    return when (raw) {
      is Number -> raw.toInt()
      is String -> raw.trim().toIntOrNull() ?: -1
      else -> -1
    }
  }
}

data class Crk3Event(
  val eventId: Int,
  val intensity: Float,
  val durationOrToken: Int,
)

data class DiscoveredPcPayload(
  val host: String,
  val ip: String,
  val udpPort: Int,
  val feedbackPort: Int,
  val version: Int = CricketProtocol.PROTOCOL_VERSION,
)

/**
 * Fast low-latency high-pass gravity filter used automatically when a device lacks
 * hardware-fused Sensor.TYPE_LINEAR_ACCELERATION.
 * Converges cleanly on the gravity vector so standing still yields ~0.0 m/s².
 */
class GravityHighPassFilter(private val alpha: Float = 0.85f) {
  private var initialized = false
  private var gravityX = 0f
  private var gravityY = 0f
  private var gravityZ = 0f

  val out = FloatArray(3)

  fun filter(ax: Float, ay: Float, az: Float): FloatArray {
    if (!initialized) {
      gravityX = ax
      gravityY = ay
      gravityZ = az
      initialized = true
      out[0] = 0f
      out[1] = 0f
      out[2] = 0f
      return out
    }
    gravityX = alpha * gravityX + (1f - alpha) * ax
    gravityY = alpha * gravityY + (1f - alpha) * ay
    gravityZ = alpha * gravityZ + (1f - alpha) * az
    out[0] = ax - gravityX
    out[1] = ay - gravityY
    out[2] = az - gravityZ
    return out
  }

  fun reset() {
    initialized = false
    gravityX = 0f
    gravityY = 0f
    gravityZ = 0f
    out[0] = 0f
    out[1] = 0f
    out[2] = 0f
  }
}
