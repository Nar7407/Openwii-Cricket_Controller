package com.example.haptics

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.protocol.CricketProtocol
import kotlin.math.roundToInt

/**
 * Plays crisp low-latency CRK3 haptic patterns scaled by event intensity and user gain.
 * Uses VibratorManager on Android 12+ and legacy Vibrator on Android 8-11.
 */
class CricketHaptics(context: Context) {

  private val vibrator: Vibrator? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val manager = context.getSystemService(VibratorManager::class.java)
      manager?.defaultVibrator
    } else {
      @Suppress("DEPRECATION")
      context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

  private val hasAmplitudeControl: Boolean
    get() = vibrator?.hasAmplitudeControl() == true

  fun playEvent(eventId: Int, eventIntensity: Float, globalGain: Float) {
    val vib = vibrator ?: return
    if (!vib.hasVibrator()) return
    val combined = (eventIntensity.coerceIn(0f, 1f) * globalGain.coerceIn(0f, 1f))
    if (combined <= 0.01f) return

    when (eventId) {
      CricketProtocol.FeedbackEventId.RELEASE_TICK -> {
        playOneShot(durationMs = 15L, amplitude = scaleAmplitude(combined * 0.55f))
      }
      CricketProtocol.FeedbackEventId.SWEET_SPOT_HIT -> {
        playOneShot(durationMs = 35L, amplitude = scaleAmplitude(combined.coerceAtLeast(0.85f * globalGain)))
      }
      CricketProtocol.FeedbackEventId.EDGE_HIT -> {
        val amp = scaleAmplitude(combined * 0.72f)
        playWaveform(
          timings = longArrayOf(0L, 12L, 25L, 12L),
          amplitudes = intArrayOf(0, amp, 0, amp),
        )
      }
      CricketProtocol.FeedbackEventId.BOWLED_WICKET -> {
        val heavy = scaleAmplitude(combined)
        val medium = scaleAmplitude(combined * 0.8f)
        playWaveform(
          timings = longArrayOf(0L, 40L, 30L, 60L, 25L, 80L),
          amplitudes = intArrayOf(0, medium, 0, heavy, 0, heavy),
        )
      }
      CricketProtocol.FeedbackEventId.ZERO_CONFIRM -> {
        playOneShot(durationMs = 20L, amplitude = scaleAmplitude(combined * 0.75f))
      }
    }
  }

  fun playUiTap(globalGain: Float) {
    val vib = vibrator ?: return
    if (!vib.hasVibrator() || globalGain <= 0.01f) return
    playOneShot(durationMs = 14L, amplitude = scaleAmplitude(0.5f * globalGain))
  }

  private fun scaleAmplitude(norm: Float): Int {
    if (!hasAmplitudeControl) return VibrationEffect.DEFAULT_AMPLITUDE
    return (norm.coerceIn(0.05f, 1f) * 255f).roundToInt().coerceIn(1, 255)
  }

  private fun playOneShot(durationMs: Long, amplitude: Int) {
    val vib = vibrator ?: return
    val effect = VibrationEffect.createOneShot(durationMs, amplitude)
    vib.vibrate(effect)
  }

  private fun playWaveform(timings: LongArray, amplitudes: IntArray) {
    val vib = vibrator ?: return
    val effect =
      if (hasAmplitudeControl) {
        VibrationEffect.createWaveform(timings, amplitudes, -1)
      } else {
        VibrationEffect.createWaveform(timings, -1)
      }
    vib.vibrate(effect)
  }
}
