package com.example.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.example.protocol.CricketProtocol
import com.example.protocol.Crk3Event
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Zero-touch automatic LAN discovery, lock-on, keepalive PING/PONG RTT, and seamless auto-reconnect engine.
 *
 * Step A: Acquires MulticastLock("openwii_auto") + WIFI_MODE_FULL_LOW_LATENCY, then binds
 *         0.0.0.0:5007 (unicast CRK3) and 0.0.0.0:5006 (broadcast JSON beacon) BEFORE sending probes.
 * Step B: Every 350ms while SEARCHING, sends 12-byte Little-Endian CRK2 PING to port 5005 on:
 *         (1) manual override / last known PC IP,
 *         (2) every active non-loopback IPv4 subnet broadcast address via NetworkInterface,
 *         (3) global broadcast 255.255.255.255.
 * Step C: Locks on immediately when CRK3 arrives on 5007 (primary) or valid JSON beacon on 5006 (secondary).
 * Step D: While CONNECTED, pings every 1000ms. If no CRK3 arrives for > 2500ms, drops back to SEARCHING.
 */
class AutoConnectManager(
  private val context: Context,
  private val onConnected: (ip: String, host: String, udpPort: Int, feedbackPort: Int) -> Unit,
  private val onDisconnectedToSearching: () -> Unit,
  private val onCrk3Event: (Crk3Event) -> Unit,
) {

  private var sessionScope: CoroutineScope? = null

  private var multicastLock: WifiManager.MulticastLock? = null
  private var wifiLock: WifiManager.WifiLock? = null

  @Volatile private var feedbackSocket: DatagramSocket? = null
  @Volatile private var beaconSocket: DatagramSocket? = null
  @Volatile private var probeSocket: DatagramSocket? = null

  private val running = AtomicBoolean(false)
  private val isConnected = AtomicBoolean(false)

  @Volatile private var lockedIp: String = ""
  @Volatile private var lockedHost: String = ""
  @Volatile private var targetUdpPort: Int = CricketProtocol.DEFAULT_SENSOR_PORT
  @Volatile private var targetFeedbackPort: Int = CricketProtocol.DEFAULT_FEEDBACK_PORT
  @Volatile private var lastKnownIp: String = ""
  @Volatile private var manualOverrideIp: String = ""

  private val pingTokenSeq = AtomicInteger(0)
  private val pendingPings = ConcurrentHashMap<Int, Long>()
  private val pingTxCount = AtomicLong(0L)
  private val pongRxCount = AtomicLong(0L)
  @Volatile private var latestRttMs: Int? = null
  @Volatile private var lastCrk3RxMs: Long = 0L

  private var feedbackJob: Job? = null
  private var beaconJob: Job? = null
  private var probeJob: Job? = null

  val currentPingTx: Long get() = pingTxCount.get()
  val currentPongRx: Long get() = pongRxCount.get()
  val currentRttMs: Int? get() = if (isConnected.get()) latestRttMs else null
  val currentLockedIp: String? get() = if (isConnected.get() && lockedIp.isNotEmpty()) lockedIp else null

  fun updateEndpoints(
    lastKnownIp: String,
    manualOverrideIp: String,
    udpPort: Int,
    feedbackPort: Int,
  ) {
    this.lastKnownIp = CricketProtocol.normalizeIp(lastKnownIp)
    val cleanOverride = CricketProtocol.normalizeIp(manualOverrideIp)
    val overrideChanged = cleanOverride != this.manualOverrideIp
    val portsChanged = udpPort != this.targetUdpPort || feedbackPort != this.targetFeedbackPort
    this.manualOverrideIp = cleanOverride
    this.targetUdpPort = udpPort.coerceIn(1, 65535)
    this.targetFeedbackPort = feedbackPort.coerceIn(1, 65535)

    // If user entered a new manual IP override or changed ports while running, re-probe cleanly
    if (running.get() && (overrideChanged || portsChanged)) {
      if (portsChanged) {
        val savedLast = this.lastKnownIp
        val savedOverride = this.manualOverrideIp
        val savedUdp = this.targetUdpPort
        val savedFb = this.targetFeedbackPort
        stop()
        start(savedLast, savedOverride, savedUdp, savedFb)
      } else {
        dropToSearching()
      }
    }
  }

  fun start(
    lastKnownIp: String,
    manualOverrideIp: String,
    udpPort: Int = CricketProtocol.DEFAULT_SENSOR_PORT,
    feedbackPort: Int = CricketProtocol.DEFAULT_FEEDBACK_PORT,
  ) {
    if (!running.compareAndSet(false, true)) return

    this.lastKnownIp = CricketProtocol.normalizeIp(lastKnownIp)
    this.manualOverrideIp = CricketProtocol.normalizeIp(manualOverrideIp)
    this.targetUdpPort = udpPort.coerceIn(1, 65535)
    this.targetFeedbackPort = feedbackPort.coerceIn(1, 65535)
    this.isConnected.set(false)
    this.lockedIp = ""
    this.lockedHost = ""
    this.latestRttMs = null
    this.lastCrk3RxMs = 0L
    this.pendingPings.clear()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    sessionScope = scope

    scope.launch {
      // STEP A: Acquire locks and open listeners FIRST (before sending any probes)
      acquireWifiLocks()
      val fbSocket = openFeedbackSocket(targetFeedbackPort)
      val bcSocket = openBeaconSocket(CricketProtocol.DEFAULT_DISCOVERY_PORT)
      val prSocket = openProbeSocket()

      feedbackSocket = fbSocket
      beaconSocket = bcSocket
      probeSocket = prSocket

      if (fbSocket != null) {
        feedbackJob = scope.launch { runFeedbackListener(fbSocket) }
      }
      if (bcSocket != null) {
        beaconJob = scope.launch { runBeaconListener(bcSocket) }
      }
      if (prSocket != null) {
        probeJob = scope.launch { runProbingLoop(scope, prSocket) }
      }
    }
  }

  private fun acquireWifiLocks() {
    val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
    multicastLock =
      wifi.createMulticastLock("openwii_auto").apply {
        setReferenceCounted(false)
        try {
          if (!isHeld) acquire()
        } catch (e: Exception) {
          Log.w(TAG, "MulticastLock acquire failed: ${e.message}")
        }
      }

    val mode =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
      } else {
        @Suppress("DEPRECATION")
        WifiManager.WIFI_MODE_FULL_HIGH_PERF
      }
    wifiLock =
      wifi.createWifiLock(mode, "OpenWiiCricket::AutoLowLatency").apply {
        setReferenceCounted(false)
        try {
          if (!isHeld) acquire()
        } catch (e: Exception) {
          Log.w(TAG, "WifiLock acquire failed: ${e.message}")
        }
      }
  }

  private fun releaseWifiLocks() {
    try {
      if (multicastLock?.isHeld == true) multicastLock?.release()
    } catch (_: Exception) {
    }
    multicastLock = null

    try {
      if (wifiLock?.isHeld == true) wifiLock?.release()
    } catch (_: Exception) {
    }
    wifiLock = null
  }

  private fun openFeedbackSocket(port: Int): DatagramSocket? =
    try {
      DatagramSocket(null).apply {
        reuseAddress = true
        receiveBufferSize = 32 * 1024
        soTimeout = 400
        bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to bind UDP feedback socket on 0.0.0.0:$port", e)
      null
    }

  private fun openBeaconSocket(port: Int): DatagramSocket? =
    try {
      DatagramSocket(null).apply {
        reuseAddress = true
        broadcast = true
        receiveBufferSize = 32 * 1024
        soTimeout = 500
        bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
      }
    } catch (e: Exception) {
      Log.w(TAG, "Failed to bind UDP beacon socket on 0.0.0.0:$port", e)
      null
    }

  private fun openProbeSocket(): DatagramSocket? =
    try {
      DatagramSocket().apply {
        reuseAddress = true
        broadcast = true
        try {
          trafficClass = 0xB8 // DSCP EF low-latency hint
        } catch (_: Exception) {
        }
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to open UDP probe socket", e)
      null
    }

  private fun runFeedbackListener(socket: DatagramSocket) {
    val buffer = ByteArray(256)
    val packet = DatagramPacket(buffer, buffer.size)

    while (running.get() && !socket.isClosed) {
      try {
        packet.length = buffer.size
        socket.receive(packet)
        val event = CricketProtocol.decodeCrk3(packet.data, packet.length) ?: continue
        val senderIp = packet.address?.hostAddress?.let { CricketProtocol.normalizeIp(it) }.orEmpty()
        if (!CricketProtocol.isValidIpv4(senderIp)) continue

        val nowMs = SystemClock.elapsedRealtime()
        lastCrk3RxMs = nowMs

        if (event.eventId == CricketProtocol.FeedbackEventId.PONG) {
          pongRxCount.incrementAndGet()
          val sentAtNs = pendingPings.remove(event.durationOrToken)
          if (sentAtNs != null) {
            latestRttMs = ((SystemClock.elapsedRealtimeNanos() - sentAtNs) / 1_000_000L)
              .toInt()
              .coerceAtLeast(0)
          }
        }

        // Primary trigger: valid CRK3 packet on UDP 5007 locks on immediately
        if (!isConnected.get() || lockedIp != senderIp) {
          val hostLabel = if (lockedHost.isNotEmpty() && lockedIp == senderIp) lockedHost else senderIp
          lockOntoHost(senderIp, hostLabel, targetUdpPort, targetFeedbackPort)
        }

        onCrk3Event(event)
      } catch (_: SocketTimeoutException) {
        // Keep checking running flag
      } catch (e: Exception) {
        if (running.get() && !socket.isClosed) {
          Log.w(TAG, "Transient CRK3 receive error: ${e.message}")
        }
      }
    }
  }

  private fun runBeaconListener(socket: DatagramSocket) {
    val buffer = ByteArray(4096)
    val packet = DatagramPacket(buffer, buffer.size)

    while (running.get() && !socket.isClosed) {
      try {
        packet.length = buffer.size
        socket.receive(packet)
        val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
        val senderIp = packet.address?.hostAddress?.let { CricketProtocol.normalizeIp(it) }
        val parsed = CricketProtocol.parsePairingPayload(
          rawInput = text,
          fallbackSenderIp = senderIp,
          requireIpv4 = true,
        ) ?: continue

        // Secondary trigger: valid OPENWII_CRICKET JSON beacon on 5006
        targetUdpPort = parsed.udpPort
        targetFeedbackPort = parsed.feedbackPort
        lastCrk3RxMs = SystemClock.elapsedRealtime()
        probeSocket?.let { sendPingToTargets(it, listOf(parsed.ip), parsed.udpPort) }

        if (!isConnected.get() || lockedIp != parsed.ip || lockedHost != parsed.host) {
          lockOntoHost(parsed.ip, parsed.host, parsed.udpPort, parsed.feedbackPort)
        }
      } catch (_: SocketTimeoutException) {
        // Keep checking running flag
      } catch (e: Exception) {
        if (running.get() && !socket.isClosed) {
          Log.w(TAG, "Transient beacon receive error: ${e.message}")
        }
      }
    }
  }

  private suspend fun runProbingLoop(scope: CoroutineScope, socket: DatagramSocket) {
    while (running.get() && !socket.isClosed && scope.isActive) {
      if (isConnected.get()) {
        // Step D: Check heartbeat timeout (> 2500ms without CRK3)
        val nowMs = SystemClock.elapsedRealtime()
        if (lastCrk3RxMs > 0L && nowMs - lastCrk3RxMs > CONNECTION_TIMEOUT_MS) {
          dropToSearching()
          continue
        }
        // Keepalive PING every 1000ms for live RTT measurement
        sendPingToTargets(socket, listOf(lockedIp), targetUdpPort)
        delay(KEEPALIVE_INTERVAL_MS)
      } else {
        // Step B: Active probing every 350ms across last known/override IP, subnet broadcasts, and 255.255.255.255
        val targets = collectProbeTargets(
          manualOverrideIp = manualOverrideIp,
          lastKnownIp = lastKnownIp,
        )
        sendPingToTargets(socket, targets, targetUdpPort)
        delay(SEARCH_PROBE_INTERVAL_MS)
      }
    }
  }

  private fun sendPingToTargets(socket: DatagramSocket, targets: List<String>, port: Int) {
    if (targets.isEmpty() || socket.isClosed) return
    val token = pingTokenSeq.incrementAndGet()
    val payload = buildPingPacket(token)
    pendingPings[token] = SystemClock.elapsedRealtimeNanos()
    if (pendingPings.size > 24) {
      val cutoff = token - 20
      pendingPings.keys.removeIf { it < cutoff }
    }

    var sentAny = false
    for (target in targets) {
      if (target.isBlank()) continue
      try {
        val address = InetAddress.getByName(target)
        val packet = DatagramPacket(payload, payload.size, address, port)
        socket.send(packet)
        sentAny = true
      } catch (_: Exception) {
        // Individual unreachable target shouldn't interrupt other broadcast addresses
      }
    }
    if (sentAny) {
      pingTxCount.incrementAndGet()
    }
  }

  private fun lockOntoHost(ip: String, host: String, udpPort: Int, feedbackPort: Int) {
    lockedIp = ip
    lockedHost = host.ifEmpty { ip }
    lastKnownIp = ip
    lastCrk3RxMs = SystemClock.elapsedRealtime()
    isConnected.set(true)
    onConnected(ip, lockedHost, udpPort, feedbackPort)
  }

  private fun dropToSearching() {
    val wasConnected = isConnected.getAndSet(false)
    latestRttMs = null
    lockedIp = ""
    lockedHost = ""
    if (wasConnected) {
      onDisconnectedToSearching()
    }
  }

  fun stop() {
    if (!running.compareAndSet(true, false)) return
    isConnected.set(false)
    feedbackJob?.cancel()
    beaconJob?.cancel()
    probeJob?.cancel()
    feedbackJob = null
    beaconJob = null
    probeJob = null

    try {
      feedbackSocket?.close()
    } catch (_: Exception) {
    }
    try {
      beaconSocket?.close()
    } catch (_: Exception) {
    }
    try {
      probeSocket?.close()
    } catch (_: Exception) {
    }
    feedbackSocket = null
    beaconSocket = null
    probeSocket = null

    releaseWifiLocks()
    sessionScope?.cancel()
    sessionScope = null
  }

  companion object {
    private const val TAG = "AutoConnectManager"
    const val SEARCH_PROBE_INTERVAL_MS = 350L
    const val KEEPALIVE_INTERVAL_MS = 1000L
    const val CONNECTION_TIMEOUT_MS = 2500L
    const val GLOBAL_BROADCAST_IP = "255.255.255.255"

    /**
     * Strictly Little-Endian 12-byte CRK2 PING packet:
     * [0..3]  0x43524B32
     * [4..7]  6 (PING)
     * [8..11] pingToken
     */
    fun buildPingPacket(pingToken: Int): ByteArray {
      val buffer = ByteBuffer.allocate(CricketProtocol.CRK2_SIZE_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN)
      buffer.putInt(CricketProtocol.MAGIC_CRK2)
      buffer.putInt(CricketProtocol.CommandId.PING)
      buffer.putInt(pingToken)
      return buffer.array()
    }

    /**
     * Collects deduplicated probe targets:
     * 1. Optional manual override IP (if valid IPv4)
     * 2. Last known PC IP (if valid IPv4)
     * 3. Every active non-loopback IPv4 subnet broadcast address via NetworkInterface
     * 4. Global broadcast 255.255.255.255
     */
    fun collectProbeTargets(
      manualOverrideIp: String,
      lastKnownIp: String,
      subnetBroadcasts: List<String> = enumerateSubnetBroadcasts(),
    ): List<String> {
      val targets = LinkedHashSet<String>()
      val cleanOverride = CricketProtocol.normalizeIp(manualOverrideIp)
      if (CricketProtocol.isValidIpv4(cleanOverride)) {
        targets.add(cleanOverride)
      }
      val cleanLast = CricketProtocol.normalizeIp(lastKnownIp)
      if (CricketProtocol.isValidIpv4(cleanLast)) {
        targets.add(cleanLast)
      }
      for (bcast in subnetBroadcasts) {
        val clean = CricketProtocol.normalizeIp(bcast)
        if (CricketProtocol.isValidIpv4(clean)) {
          targets.add(clean)
        }
      }
      targets.add(GLOBAL_BROADCAST_IP)
      return targets.toList()
    }

    fun enumerateSubnetBroadcasts(): List<String> {
      val results = LinkedHashSet<String>()
      try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        while (interfaces.hasMoreElements()) {
          val nif = interfaces.nextElement()
          if (!nif.isUp || nif.isLoopback) continue
          for (addr in nif.interfaceAddresses) {
            val local = addr.address
            val broadcast = addr.broadcast
            if (local is Inet4Address && !local.isLoopbackAddress && broadcast is Inet4Address) {
              broadcast.hostAddress?.let { results.add(it) }
            }
          }
        }
      } catch (e: Exception) {
        Log.w(TAG, "Failed to enumerate IPv4 broadcast addresses: ${e.message}")
      }
      return results.toList()
    }
  }
}
