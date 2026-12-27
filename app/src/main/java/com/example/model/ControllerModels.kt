package com.example.model

import com.example.data.ControllerSettings
import com.example.sensor.SwingPhase

sealed interface ConnectionState {
  data object Searching : ConnectionState

  data class Connected(
    val ip: String,
    val host: String,
    val udpPort: Int,
    val feedbackPort: Int,
  ) : ConnectionState
}

data class TelemetrySnapshot(
  val measuredHz: Int = 0,
  val rttMs: Int? = null,
  val linearAccelMag: Float = 0f,
  val gyroDegPerSec: Float = 0f,
  val peakAccelMs2: Float = 0f,
  val peakGyroDegPerSec: Float = 0f,
  val swingPhase: SwingPhase = SwingPhase.IDLE,
  val isUsingProjectedGravity: Boolean = false,
  val packetCount: Long = 0L,
  val pingTxCount: Long = 0L,
  val pongRxCount: Long = 0L,
  val lastError: String? = null,
)

data class MatchPromptState(
  val runningPromptActive: Boolean = false,
  val drsPromptActive: Boolean = false,
  val drsRemainingFraction: Float = 0f,
  val drsExpiresAtMs: Long = 0L,
  val lastEventLabel: String? = null,
  val zeroPulseCounter: Int = 0,
  val hitFlashCounter: Int = 0,
  val isWicketFlash: Boolean = false,
)

data class SensorAvailability(
  val hasAccelerometer: Boolean = false,
  val hasLinearAcceleration: Boolean = false,
  val hasGyroscope: Boolean = false,
  val hasRotationVector: Boolean = false,
)

data class ControllerUiState(
  val connection: ConnectionState = ConnectionState.Searching,
  val settings: ControllerSettings = ControllerSettings(),
  val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
  val prompts: MatchPromptState = MatchPromptState(),
  val sensors: SensorAvailability = SensorAvailability(),
  val isSettingsSheetOpen: Boolean = false,
)
