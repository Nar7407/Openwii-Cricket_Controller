package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.BattingStance
import com.example.data.SettingsRepository
import com.example.haptics.CricketHaptics
import com.example.network.AutoConnectManager
import com.example.protocol.CricketProtocol
import com.example.protocol.Crk3Event
import com.example.sensor.SensorStreamer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Zero-touch background service owning:
 * - SensorStreamer powered by ImuTriFusionV3 (200 Hz live tri-sensor fusion)
 * - AutoConnectManager (MulticastLock + WIFI_MODE_FULL_LOW_LATENCY + UDP 5007/5006 + 350ms probing)
 * - CricketHaptics (CRK3 tiered waveforms matching website timings)
 * - PowerManager.PARTIAL_WAKE_LOCK
 */
class ControllerForegroundService : Service() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private lateinit var settingsRepo: SettingsRepository
  private lateinit var sensorStreamer: SensorStreamer
  private lateinit var haptics: CricketHaptics
  private lateinit var autoConnect: AutoConnectManager

  private var wakeLock: PowerManager.WakeLock? = null
  private var telemetryJob: Job? = null
  private var started = false

  @Volatile private var hapticsGain: Float = 0.85f
  @Volatile private var rateCapHz: Int = 200
  @Volatile private var invertX: Boolean = false
  @Volatile private var stance: BattingStance = BattingStance.RHB
  @Volatile private var sensitivity: Float = 1.0f
  @Volatile private var activeIp: String? = null

  override fun onCreate() {
    super.onCreate()
    settingsRepo = SettingsRepository(this)
    sensorStreamer = SensorStreamer(this)
    haptics = CricketHaptics(this)
    autoConnect = AutoConnectManager(
      context = this,
      onConnected = { ip, host, udpPort, feedbackPort ->
        handleConnected(ip, host, udpPort, feedbackPort)
      },
      onDisconnectedToSearching = {
        handleDisconnectedToSearching()
      },
      onCrk3Event = { event ->
        handleCrk3Event(event)
      },
    )
    ControllerSession.updateSensors(sensorStreamer.availability)
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopAll()
      stopSelf()
      return START_NOT_STICKY
    }

    val notification = buildNotification(ip = null, rateCapHz = rateCapHz)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }

    if (!started) {
      started = true
      acquireWakeLock()
      attachHandlers()
      serviceScope.launch {
        val settings = settingsRepo.settingsFlow.first()
        hapticsGain = settings.hapticsIntensity
        rateCapHz = settings.rateCapHz
        invertX = settings.invertX
        stance = settings.stance
        sensitivity = settings.sensitivity

        // Start tri-sensor fusion immediately so gauge & swing phase respond even while SEARCHING
        sensorStreamer.startSensors(
          rateCapHz = rateCapHz,
          invertX = invertX,
          stance = stance,
          sensitivity = sensitivity,
        )
        ControllerSession.updateSensors(sensorStreamer.availability)
        ControllerSession.setSearching()
        startTelemetryLoop()

        autoConnect.start(
          lastKnownIp = settings.lastIp,
          manualOverrideIp = settings.manualIpOverride,
          udpPort = settings.udpPort,
          feedbackPort = settings.feedbackPort,
        )
      }
    }

    return START_STICKY
  }

  private fun attachHandlers() {
    ControllerSession.attachServiceHandlers(
      onCommand = { cmdId, payload ->
        sensorStreamer.sendCommand(cmdId, payload)
        if (cmdId == CricketProtocol.CommandId.ZERO_STANCE) {
          haptics.playEvent(
            eventId = CricketProtocol.FeedbackEventId.ZERO_CONFIRM,
            eventIntensity = 0.7f,
            globalGain = hapticsGain,
          )
        } else if (
          cmdId == CricketProtocol.CommandId.PUSH_RUN ||
          cmdId == CricketProtocol.CommandId.STAY_RUN ||
          cmdId == CricketProtocol.CommandId.DRS_REVIEW ||
          cmdId == CricketProtocol.CommandId.PAUSE_TOGGLE
        ) {
          haptics.playUiTap(hapticsGain)
        }
      },
      onConfig = { newRate, newInvertX, newStance, newSens, newGain ->
        hapticsGain = newGain
        rateCapHz = newRate
        invertX = newInvertX
        stance = newStance
        sensitivity = newSens
        sensorStreamer.updateConfig(newRate, newInvertX, newStance, newSens)
        updateNotification(activeIp, newRate)
      },
      onEndpoints = { lastIp, manualOverrideIp, udpPort, feedbackPort ->
        autoConnect.updateEndpoints(
          lastKnownIp = lastIp,
          manualOverrideIp = manualOverrideIp,
          udpPort = udpPort,
          feedbackPort = feedbackPort,
        )
      },
      onHapticTest = {
        haptics.playEvent(
          eventId = CricketProtocol.FeedbackEventId.SWEET_SPOT_HIT,
          eventIntensity = 0.9f,
          globalGain = hapticsGain,
        )
      },
    )
  }

  private fun handleConnected(ip: String, host: String, udpPort: Int, feedbackPort: Int) {
    val previousIp = activeIp
    activeIp = ip
    sensorStreamer.setTarget(ip = ip, port = udpPort)

    if (previousIp != ip) {
      serviceScope.launch {
        settingsRepo.saveLastIp(ip)
      }
      haptics.playEvent(
        eventId = CricketProtocol.FeedbackEventId.ZERO_CONFIRM,
        eventIntensity = 0.75f,
        globalGain = hapticsGain,
      )
    }

    ControllerSession.setConnected(ip = ip, host = host, udpPort = udpPort, feedbackPort = feedbackPort)
    updateNotification(ip = ip, rateCapHz = rateCapHz)
  }

  private fun handleDisconnectedToSearching() {
    activeIp = null
    sensorStreamer.setTarget(null)
    ControllerSession.setSearching()
    updateNotification(ip = null, rateCapHz = rateCapHz)
  }

  private fun handleCrk3Event(event: Crk3Event) {
    when (event.eventId) {
      CricketProtocol.FeedbackEventId.RELEASE_TICK -> {
        haptics.playEvent(event.eventId, event.intensity, hapticsGain)
      }
      CricketProtocol.FeedbackEventId.SWEET_SPOT_HIT -> {
        haptics.playEvent(event.eventId, event.intensity, hapticsGain)
        ControllerSession.updatePrompts {
          it.copy(
            hitFlashCounter = it.hitFlashCounter + 1,
            isWicketFlash = false,
            lastEventLabel = "SWEET SPOT",
          )
        }
      }
      CricketProtocol.FeedbackEventId.EDGE_HIT -> {
        haptics.playEvent(event.eventId, event.intensity, hapticsGain)
        ControllerSession.updatePrompts {
          it.copy(lastEventLabel = "EDGE")
        }
      }
      CricketProtocol.FeedbackEventId.BOWLED_WICKET -> {
        haptics.playEvent(event.eventId, event.intensity, hapticsGain)
        ControllerSession.updatePrompts {
          it.copy(
            hitFlashCounter = it.hitFlashCounter + 1,
            isWicketFlash = true,
            lastEventLabel = "BOWLED!",
          )
        }
      }
      CricketProtocol.FeedbackEventId.ZERO_CONFIRM -> {
        haptics.playEvent(event.eventId, event.intensity, hapticsGain)
        ControllerSession.updatePrompts {
          it.copy(
            zeroPulseCounter = it.zeroPulseCounter + 1,
            lastEventLabel = "STANCE ZEROED",
          )
        }
      }
      CricketProtocol.FeedbackEventId.RUNNING_PROMPT_ON -> {
        ControllerSession.updatePrompts {
          it.copy(runningPromptActive = true, lastEventLabel = "RUN CALL?")
        }
      }
      CricketProtocol.FeedbackEventId.RUNNING_PROMPT_OFF -> {
        ControllerSession.updatePrompts {
          it.copy(runningPromptActive = false)
        }
      }
      CricketProtocol.FeedbackEventId.DRS_PROMPT_ON -> {
        val expiresAt = SystemClock.elapsedRealtime() + DRS_WINDOW_MS
        ControllerSession.updatePrompts {
          it.copy(
            drsPromptActive = true,
            drsExpiresAtMs = expiresAt,
            drsRemainingFraction = 1f,
            lastEventLabel = "DRS AVAILABLE",
          )
        }
      }
      CricketProtocol.FeedbackEventId.PONG -> {
        // Tracked inside AutoConnectManager
      }
    }
  }

  private fun startTelemetryLoop() {
    telemetryJob?.cancel()
    telemetryJob = serviceScope.launch {
      while (isActive) {
        val base = sensorStreamer.snapshotTelemetry(autoConnect.currentRttMs)
        ControllerSession.updateSensors(sensorStreamer.availability)
        ControllerSession.updateTelemetry(
          base.copy(
            pingTxCount = autoConnect.currentPingTx,
            pongRxCount = autoConnect.currentPongRx,
          ),
        )
        val nowMs = SystemClock.elapsedRealtime()
        ControllerSession.updatePrompts { prompts ->
          if (prompts.drsPromptActive && prompts.drsExpiresAtMs > 0L) {
            val remaining = prompts.drsExpiresAtMs - nowMs
            if (remaining <= 0L) {
              prompts.copy(
                drsPromptActive = false,
                drsRemainingFraction = 0f,
                drsExpiresAtMs = 0L,
              )
            } else {
              prompts.copy(
                drsRemainingFraction = (remaining.toFloat() / DRS_WINDOW_MS.toFloat()).coerceIn(0f, 1f),
              )
            }
          } else {
            prompts
          }
        }
        delay(66L) // ~15 Hz
      }
    }
  }

  private fun acquireWakeLock() {
    val powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    if (powerManager != null) {
      wakeLock =
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenWiiCricket::ImuWakeLock").apply {
          setReferenceCounted(false)
          if (!isHeld) acquire(60 * 60 * 1000L)
        }
    }
  }

  private fun releaseWakeLock() {
    try {
      if (wakeLock?.isHeld == true) wakeLock?.release()
    } catch (_: Exception) {
    }
    wakeLock = null
  }

  private fun stopAll() {
    started = false
    activeIp = null
    telemetryJob?.cancel()
    telemetryJob = null
    if (::autoConnect.isInitialized) {
      autoConnect.stop()
    }
    if (::sensorStreamer.isInitialized) {
      sensorStreamer.stopSensors()
    }
    releaseWakeLock()
    ControllerSession.detachServiceHandlers()
    ControllerSession.setSearching()
    stopForeground(STOP_FOREGROUND_REMOVE)
  }

  override fun onDestroy() {
    stopAll()
    serviceScope.cancel()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun createNotificationChannel() {
    val manager = getSystemService(NotificationManager::class.java) ?: return
    val channel = NotificationChannel(
      CHANNEL_ID,
      getString(R.string.fgs_channel_name),
      NotificationManager.IMPORTANCE_LOW,
    ).apply {
      description = getString(R.string.fgs_channel_desc)
      setShowBadge(false)
    }
    manager.createNotificationChannel(channel)
  }

  private fun buildNotification(ip: String?, rateCapHz: Int): Notification {
    val openIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val contentPendingIntent = PendingIntent.getActivity(
      this,
      0,
      openIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val title = if (ip != null) {
      getString(R.string.fgs_notif_connected_title)
    } else {
      getString(R.string.fgs_notif_searching_title)
    }
    val text = if (ip != null) {
      getString(R.string.fgs_notif_connected_text, ip, rateCapHz)
    } else {
      getString(R.string.fgs_notif_searching_text)
    }

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(title)
      .setContentText(text)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .setContentIntent(contentPendingIntent)
      .build()
  }

  private fun updateNotification(ip: String?, rateCapHz: Int) {
    val manager = getSystemService(NotificationManager::class.java) ?: return
    manager.notify(NOTIFICATION_ID, buildNotification(ip, rateCapHz))
  }

  companion object {
    private const val CHANNEL_ID = "openwii_cricket_stream"
    private const val NOTIFICATION_ID = 5005
    private const val DRS_WINDOW_MS = 4000L

    const val ACTION_START = "com.example.action.START_AUTO"
    const val ACTION_STOP = "com.example.action.STOP_AUTO"

    fun ensureStarted(context: Context) {
      val intent = Intent(context, ControllerForegroundService::class.java).apply {
        action = ACTION_START
      }
      context.startForegroundService(intent)
    }

    fun stop(context: Context) {
      val intent = Intent(context, ControllerForegroundService::class.java).apply {
        action = ACTION_STOP
      }
      context.startService(intent)
    }
  }
}
