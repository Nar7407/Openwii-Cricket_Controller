package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.protocol.CricketProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.controllerDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "openwii_cricket_settings"
)

enum class BattingStance(val code: String) {
  RHB("RHB"),
  LHB("LHB"),
}

data class ControllerSettings(
  val lastIp: String = "",
  val manualIpOverride: String = "",
  val udpPort: Int = CricketProtocol.DEFAULT_SENSOR_PORT,
  val feedbackPort: Int = CricketProtocol.DEFAULT_FEEDBACK_PORT,
  val stance: BattingStance = BattingStance.RHB,
  val invertX: Boolean = false,
  val sensitivity: Float = 1.0f,
  val hapticsIntensity: Float = 0.85f,
  val volumeDownZero: Boolean = true,
  val rateCapHz: Int = 200,
)

class SettingsRepository(private val context: Context) {

  private object Keys {
    val LAST_IP = stringPreferencesKey("last_ip")
    val MANUAL_IP_OVERRIDE = stringPreferencesKey("manual_ip_override")
    val UDP_PORT = intPreferencesKey("udp_port")
    val FEEDBACK_PORT = intPreferencesKey("feedback_port")
    val STANCE = stringPreferencesKey("stance")
    val INVERT_X = booleanPreferencesKey("invert_x")
    val SENSITIVITY = floatPreferencesKey("sensitivity")
    val HAPTICS_INTENSITY = floatPreferencesKey("haptics_intensity")
    val VOLUME_DOWN_ZERO = booleanPreferencesKey("volume_down_zero")
    val RATE_CAP_HZ = intPreferencesKey("rate_cap_hz")
  }

  val settingsFlow: Flow<ControllerSettings> =
    context.controllerDataStore.data
      .catch { exception ->
        if (exception is IOException) {
          emit(androidx.datastore.preferences.core.emptyPreferences())
        } else {
          throw exception
        }
      }
      .map { prefs ->
        val stanceStr = prefs[Keys.STANCE] ?: BattingStance.RHB.code
        val stance = if (stanceStr == BattingStance.LHB.code) BattingStance.LHB else BattingStance.RHB
        val rawRate = prefs[Keys.RATE_CAP_HZ] ?: 200
        val rateCap = if (rawRate in SUPPORTED_RATE_CAPS) rawRate else 200
        ControllerSettings(
          lastIp = prefs[Keys.LAST_IP].orEmpty(),
          manualIpOverride = prefs[Keys.MANUAL_IP_OVERRIDE].orEmpty(),
          udpPort = (prefs[Keys.UDP_PORT] ?: CricketProtocol.DEFAULT_SENSOR_PORT).coerceIn(1, 65535),
          feedbackPort = (prefs[Keys.FEEDBACK_PORT] ?: CricketProtocol.DEFAULT_FEEDBACK_PORT).coerceIn(1, 65535),
          stance = stance,
          invertX = prefs[Keys.INVERT_X] ?: false,
          sensitivity = (prefs[Keys.SENSITIVITY] ?: 1.0f).coerceIn(0.5f, 1.5f),
          hapticsIntensity = (prefs[Keys.HAPTICS_INTENSITY] ?: 0.85f).coerceIn(0f, 1f),
          volumeDownZero = prefs[Keys.VOLUME_DOWN_ZERO] ?: true,
          rateCapHz = rateCap,
        )
      }

  suspend fun saveLastIp(ip: String) {
    val normalized = CricketProtocol.normalizeIp(ip)
    if (!CricketProtocol.isValidIpv4(normalized)) return
    context.controllerDataStore.edit { prefs ->
      prefs[Keys.LAST_IP] = normalized
    }
  }

  suspend fun saveManualOverride(ip: String, udpPort: Int, feedbackPort: Int) {
    val normalized = CricketProtocol.normalizeIp(ip)
    context.controllerDataStore.edit { prefs ->
      prefs[Keys.MANUAL_IP_OVERRIDE] = normalized
      prefs[Keys.UDP_PORT] = udpPort.coerceIn(1, 65535)
      prefs[Keys.FEEDBACK_PORT] = feedbackPort.coerceIn(1, 65535)
    }
  }

  suspend fun clearManualOverride() {
    context.controllerDataStore.edit { prefs ->
      prefs[Keys.MANUAL_IP_OVERRIDE] = ""
      prefs[Keys.UDP_PORT] = CricketProtocol.DEFAULT_SENSOR_PORT
      prefs[Keys.FEEDBACK_PORT] = CricketProtocol.DEFAULT_FEEDBACK_PORT
    }
  }

  suspend fun updateStance(stance: BattingStance) {
    context.controllerDataStore.edit { prefs -> prefs[Keys.STANCE] = stance.code }
  }

  suspend fun updateInvertX(invertX: Boolean) {
    context.controllerDataStore.edit { prefs -> prefs[Keys.INVERT_X] = invertX }
  }

  suspend fun updateSensitivity(sensitivity: Float) {
    context.controllerDataStore.edit { prefs -> prefs[Keys.SENSITIVITY] = sensitivity.coerceIn(0.5f, 1.5f) }
  }

  suspend fun updateHapticsIntensity(intensity: Float) {
    context.controllerDataStore.edit { prefs -> prefs[Keys.HAPTICS_INTENSITY] = intensity.coerceIn(0f, 1f) }
  }

  suspend fun updateVolumeDownZero(enabled: Boolean) {
    context.controllerDataStore.edit { prefs -> prefs[Keys.VOLUME_DOWN_ZERO] = enabled }
  }

  suspend fun updateRateCapHz(rateHz: Int) {
    val safeRate = if (rateHz in SUPPORTED_RATE_CAPS) rateHz else 200
    context.controllerDataStore.edit { prefs -> prefs[Keys.RATE_CAP_HZ] = safeRate }
  }

  companion object {
    val SUPPORTED_RATE_CAPS = listOf(120, 200, 250)
  }
}
