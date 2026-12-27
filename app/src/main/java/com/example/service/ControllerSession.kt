package com.example.service

import com.example.data.BattingStance
import com.example.model.ConnectionState
import com.example.model.MatchPromptState
import com.example.model.SensorAvailability
import com.example.model.TelemetrySnapshot
import com.example.protocol.CricketProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-local reactive bridge between ControllerForegroundService and ViewModel/UI.
 */
object ControllerSession {

  private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Searching)
  val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

  private val _telemetry = MutableStateFlow(TelemetrySnapshot())
  val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

  private val _prompts = MutableStateFlow(MatchPromptState())
  val prompts: StateFlow<MatchPromptState> = _prompts.asStateFlow()

  private val _sensors = MutableStateFlow(SensorAvailability())
  val sensors: StateFlow<SensorAvailability> = _sensors.asStateFlow()

  @Volatile private var commandHandler: ((cmdId: Int, payload: Int) -> Unit)? = null
  @Volatile private var configHandler: ((rateCapHz: Int, invertX: Boolean, stance: BattingStance, sensitivity: Float, hapticsGain: Float) -> Unit)? = null
  @Volatile private var endpointHandler: ((lastIp: String, manualOverrideIp: String, udpPort: Int, feedbackPort: Int) -> Unit)? = null
  @Volatile private var hapticTestHandler: (() -> Unit)? = null

  fun attachServiceHandlers(
    onCommand: (cmdId: Int, payload: Int) -> Unit,
    onConfig: (rateCapHz: Int, invertX: Boolean, stance: BattingStance, sensitivity: Float, hapticsGain: Float) -> Unit,
    onEndpoints: (lastIp: String, manualOverrideIp: String, udpPort: Int, feedbackPort: Int) -> Unit,
    onHapticTest: () -> Unit,
  ) {
    commandHandler = onCommand
    configHandler = onConfig
    endpointHandler = onEndpoints
    hapticTestHandler = onHapticTest
  }

  fun detachServiceHandlers() {
    commandHandler = null
    configHandler = null
    endpointHandler = null
    hapticTestHandler = null
  }

  fun setConnected(ip: String, host: String, udpPort: Int, feedbackPort: Int) {
    _connection.value = ConnectionState.Connected(
      ip = ip,
      host = host,
      udpPort = udpPort,
      feedbackPort = feedbackPort,
    )
    _prompts.update { it.copy(lastEventLabel = "CONNECTED") }
  }

  fun setSearching() {
    _connection.value = ConnectionState.Searching
    _prompts.update {
      it.copy(
        runningPromptActive = false,
        drsPromptActive = false,
        drsRemainingFraction = 0f,
        drsExpiresAtMs = 0L,
      )
    }
  }

  fun updateSensors(availability: SensorAvailability) {
    _sensors.value = availability
  }

  fun updateTelemetry(snapshot: TelemetrySnapshot) {
    _telemetry.value = snapshot
  }

  fun updatePrompts(transform: (MatchPromptState) -> MatchPromptState) {
    _prompts.update(transform)
  }

  fun sendCommand(cmdId: Int, payload: Int = 0) {
    commandHandler?.invoke(cmdId, payload)
    if (cmdId == CricketProtocol.CommandId.ZERO_STANCE) {
      _prompts.update {
        it.copy(
          zeroPulseCounter = it.zeroPulseCounter + 1,
          lastEventLabel = "STANCE ZEROED",
        )
      }
    } else if (cmdId == CricketProtocol.CommandId.PUSH_RUN || cmdId == CricketProtocol.CommandId.STAY_RUN) {
      _prompts.update {
        it.copy(
          runningPromptActive = false,
          lastEventLabel = if (cmdId == CricketProtocol.CommandId.PUSH_RUN) "PUSH RUN SENT" else "STAY SENT",
        )
      }
    } else if (cmdId == CricketProtocol.CommandId.DRS_REVIEW) {
      _prompts.update {
        it.copy(
          drsPromptActive = false,
          drsRemainingFraction = 0f,
          drsExpiresAtMs = 0L,
          lastEventLabel = "DRS APPEALED",
        )
      }
    }
  }

  fun updateLiveConfig(
    rateCapHz: Int,
    invertX: Boolean,
    stance: BattingStance,
    sensitivity: Float,
    hapticsGain: Float,
  ) {
    configHandler?.invoke(rateCapHz, invertX, stance, sensitivity, hapticsGain)
  }

  fun updateLiveEndpoints(lastIp: String, manualOverrideIp: String, udpPort: Int, feedbackPort: Int) {
    endpointHandler?.invoke(lastIp, manualOverrideIp, udpPort, feedbackPort)
  }

  fun triggerHapticTest() {
    hapticTestHandler?.invoke()
  }
}
