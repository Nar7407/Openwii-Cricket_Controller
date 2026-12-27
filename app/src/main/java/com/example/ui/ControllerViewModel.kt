package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BattingStance
import com.example.data.ControllerSettings
import com.example.data.SettingsRepository
import com.example.model.ControllerUiState
import com.example.protocol.CricketProtocol
import com.example.service.ControllerForegroundService
import com.example.service.ControllerSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ControllerViewModel(application: Application) : AndroidViewModel(application) {

  private val settingsRepo = SettingsRepository(application)
  private val isSettingsOpen = MutableStateFlow(false)
  private val latestSettings = MutableStateFlow(ControllerSettings())

  val uiState: StateFlow<ControllerUiState> =
    combine(
      ControllerSession.connection,
      settingsRepo.settingsFlow,
      ControllerSession.telemetry,
      ControllerSession.prompts,
      combine(ControllerSession.sensors, isSettingsOpen) { sensors, settingsOpen ->
        sensors to settingsOpen
      },
    ) { connection, settings, telemetry, prompts, (sensors, settingsOpen) ->
      latestSettings.value = settings
      ControllerUiState(
        connection = connection,
        settings = settings,
        telemetry = telemetry,
        prompts = prompts,
        sensors = sensors,
        isSettingsSheetOpen = settingsOpen,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5000L),
      initialValue = ControllerUiState(),
    )

  fun ensureAutoConnectRunning() {
    ControllerForegroundService.ensureStarted(getApplication())
  }

  fun sendZeroStance() {
    ControllerSession.sendCommand(CricketProtocol.CommandId.ZERO_STANCE)
  }

  fun sendPushRun() {
    ControllerSession.sendCommand(CricketProtocol.CommandId.PUSH_RUN)
  }

  fun sendStayRun() {
    ControllerSession.sendCommand(CricketProtocol.CommandId.STAY_RUN)
  }

  fun sendDrsReview() {
    ControllerSession.sendCommand(CricketProtocol.CommandId.DRS_REVIEW)
  }

  fun sendPauseToggle() {
    ControllerSession.sendCommand(CricketProtocol.CommandId.PAUSE_TOGGLE)
  }

  fun onVolumeDownPressed(): Boolean {
    return if (latestSettings.value.volumeDownZero) {
      sendZeroStance()
      true
    } else {
      false
    }
  }

  fun testHaptics() {
    ControllerSession.triggerHapticTest()
  }

  fun openSettings() {
    isSettingsOpen.value = true
  }

  fun closeSettings() {
    isSettingsOpen.value = false
  }

  fun setStance(stance: BattingStance) {
    val s = latestSettings.value
    ControllerSession.updateLiveConfig(s.rateCapHz, s.invertX, stance, s.sensitivity, s.hapticsIntensity)
    viewModelScope.launch { settingsRepo.updateStance(stance) }
  }

  fun setInvertX(invert: Boolean) {
    val s = latestSettings.value
    ControllerSession.updateLiveConfig(s.rateCapHz, invert, s.stance, s.sensitivity, s.hapticsIntensity)
    viewModelScope.launch { settingsRepo.updateInvertX(invert) }
  }

  fun setSensitivity(sensitivity: Float) {
    val clamped = sensitivity.coerceIn(0.5f, 1.5f)
    val s = latestSettings.value
    ControllerSession.updateLiveConfig(s.rateCapHz, s.invertX, s.stance, clamped, s.hapticsIntensity)
    viewModelScope.launch { settingsRepo.updateSensitivity(clamped) }
  }

  fun setHapticsIntensity(intensity: Float) {
    val clamped = intensity.coerceIn(0f, 1f)
    val s = latestSettings.value
    ControllerSession.updateLiveConfig(s.rateCapHz, s.invertX, s.stance, s.sensitivity, clamped)
    viewModelScope.launch { settingsRepo.updateHapticsIntensity(clamped) }
  }

  fun setVolumeDownZero(enabled: Boolean) {
    viewModelScope.launch { settingsRepo.updateVolumeDownZero(enabled) }
  }

  fun setRateCapHz(rateHz: Int) {
    val s = latestSettings.value
    ControllerSession.updateLiveConfig(rateHz, s.invertX, s.stance, s.sensitivity, s.hapticsIntensity)
    viewModelScope.launch { settingsRepo.updateRateCapHz(rateHz) }
  }

  fun saveManualOverride(ip: String, udpPort: Int, feedbackPort: Int) {
    val cleanIp = CricketProtocol.normalizeIp(ip)
    val safeUdp = udpPort.coerceIn(1, 65535)
    val safeFb = feedbackPort.coerceIn(1, 65535)
    val lastIp = latestSettings.value.lastIp
    ControllerSession.updateLiveEndpoints(lastIp, cleanIp, safeUdp, safeFb)
    viewModelScope.launch {
      settingsRepo.saveManualOverride(cleanIp, safeUdp, safeFb)
    }
    isSettingsOpen.value = false
  }

  fun clearManualOverride() {
    val lastIp = latestSettings.value.lastIp
    ControllerSession.updateLiveEndpoints(
      lastIp = lastIp,
      manualOverrideIp = "",
      udpPort = CricketProtocol.DEFAULT_SENSOR_PORT,
      feedbackPort = CricketProtocol.DEFAULT_FEEDBACK_PORT,
    )
    viewModelScope.launch {
      settingsRepo.clearManualOverride()
    }
  }
}
