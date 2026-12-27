package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.BattingStance
import com.example.model.ConnectionState
import com.example.model.ControllerUiState
import com.example.sensor.SwingPhase
import java.util.Locale

@Composable
fun ControllerScreen(
  uiState: ControllerUiState,
  onZeroStance: () -> Unit,
  onPushRun: () -> Unit,
  onStayRun: () -> Unit,
  onDrsReview: () -> Unit,
  onPauseToggle: () -> Unit,
  onToggleStance: () -> Unit,
  onTestHaptics: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val zeroRipple = remember { Animatable(0f) }
  val hitFlash = remember { Animatable(0f) }

  // Flash concentric emerald ripple whenever ZERO STANCE fires (tap, Volume Down, or CRK3 ZERO_CONFIRM)
  LaunchedEffect(uiState.prompts.zeroPulseCounter) {
    if (uiState.prompts.zeroPulseCounter > 0) {
      zeroRipple.snapTo(1f)
      zeroRipple.animateTo(0f, animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing))
    }
  }

  // Brief impact flash on SWEET_SPOT_HIT or BOWLED_WICKET
  LaunchedEffect(uiState.prompts.hitFlashCounter) {
    if (uiState.prompts.hitFlashCounter > 0) {
      hitFlash.snapTo(1f)
      hitFlash.animateTo(0f, animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing))
    }
  }

  val connected = uiState.connection as? ConnectionState.Connected

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .statusBarsPadding()
      .navigationBarsPadding()
      .padding(horizontal = 14.dp, vertical = 6.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    // 1. Minimal Top Bar: Auto-Connect Status Pill + Tiny Subtle Settings Gear
    AutoConnectTopBar(
      connection = uiState.connection,
      hz = uiState.telemetry.measuredHz,
      rttMs = uiState.telemetry.rttMs,
      onOpenSettings = onOpenSettings,
    )

    // 2. Upper Context Zone (~35% height)
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .weight(0.35f),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      MotionStatusBar(
        linearAccelMag = uiState.telemetry.linearAccelMag,
        gyroDegPerSec = uiState.telemetry.gyroDegPerSec,
        peakAccelMs2 = uiState.telemetry.peakAccelMs2,
        peakGyroDegPerSec = uiState.telemetry.peakGyroDegPerSec,
        swingPhase = uiState.telemetry.swingPhase,
        usingProjectedGravity = uiState.telemetry.isUsingProjectedGravity,
        stance = uiState.settings.stance,
        onToggleStance = onToggleStance,
      )

      val promptMode = when {
        uiState.prompts.runningPromptActive -> PromptMode.RUNNING
        uiState.prompts.drsPromptActive -> PromptMode.DRS
        else -> PromptMode.IDLE
      }

      AnimatedContent(
        targetState = promptMode,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(150)) },
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f),
        label = "matchContextMode",
      ) { mode ->
        when (mode) {
          PromptMode.RUNNING -> {
            RunningDecisionPanel(
              onPushRun = onPushRun,
              onStayRun = onStayRun,
            )
          }
          PromptMode.DRS -> {
            DrsReviewPanel(
              remainingFraction = uiState.prompts.drsRemainingFraction,
              onDrsReview = onDrsReview,
            )
          }
          PromptMode.IDLE -> {
            ReadyContextPanel(
              isConnected = connected != null,
              lastEventLabel = uiState.prompts.lastEventLabel,
              isWicket = uiState.prompts.isWicketFlash,
              udpPort = connected?.udpPort ?: uiState.settings.udpPort,
              volumeDownZero = uiState.settings.volumeDownZero,
              rateCapHz = uiState.settings.rateCapHz,
              onPauseToggle = onPauseToggle,
              onTestHaptics = onTestHaptics,
            )
          }
        }
      }
    }

    // 3. Lower Blind-Tap Zone (~55% height)
    BlindTapZeroPad(
      rippleProgress = zeroRipple.value,
      hitFlashProgress = hitFlash.value,
      isWicketFlash = uiState.prompts.isWicketFlash,
      lastEventLabel = uiState.prompts.lastEventLabel,
      volumeDownZero = uiState.settings.volumeDownZero,
      onZeroStance = onZeroStance,
      modifier = Modifier
        .fillMaxWidth()
        .weight(0.55f),
    )

    // 4. Tiny 1-Line Live Sensor & TX Diagnostic Footer
    val aMark = if (uiState.sensors.hasAccelerometer) "✓" else "✗"
    val lMark = if (uiState.sensors.hasLinearAcceleration) "✓" else "✗"
    val gMark = if (uiState.sensors.hasGyroscope) "✓" else "✗"
    val rMark = if (uiState.sensors.hasRotationVector) "✓" else "✗"
    val accFormatted = remember(uiState.telemetry.linearAccelMag) {
      String.format(Locale.US, "%.1f", uiState.telemetry.linearAccelMag)
    }
    val errText = uiState.telemetry.lastError?.take(18) ?: "none"
    Text(
      text = "SENS: A$aMark L$lMark G$gMark R$rMark | ACC: $accFormatted m/s² | TX: ${uiState.telemetry.measuredHz} Hz | ERR: $errText",
      style = MaterialTheme.typography.labelSmall.copy(
        fontSize = 10.sp,
        letterSpacing = 0.sp,
      ),
      color = if (uiState.telemetry.lastError != null) {
        colors.error
      } else {
        colors.onSurfaceVariant.copy(alpha = 0.85f)
      },
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 2.dp)
        .testTag("diagnostic_footer_text"),
    )
  }
}

private enum class PromptMode {
  IDLE,
  RUNNING,
  DRS,
}

@Composable
private fun AutoConnectTopBar(
  connection: ConnectionState,
  hz: Int,
  rttMs: Int?,
  onOpenSettings: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val isConnected = connection is ConnectionState.Connected

  val infinite = rememberInfiniteTransition(label = "searchingPulse")
  val pulseAlpha by infinite.animateFloat(
    initialValue = 0.35f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(700, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "dotAlpha",
  )

  val dotColor = if (isConnected) colors.primary else colors.secondary
  val pillBorder = if (isConnected) colors.primary.copy(alpha = 0.45f) else colors.secondary.copy(alpha = 0.4f)
  val rttLabel = rttMs?.let { "${it}ms" } ?: "--ms"
  val pillText = when (connection) {
    is ConnectionState.Searching -> stringResource(R.string.status_searching)
    is ConnectionState.Connected ->
      "${stringResource(R.string.status_connected_prefix)} • ${connection.ip} • $hz Hz • $rttLabel"
  }

  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Surface(
      shape = RoundedCornerShape(999.dp),
      color = colors.surface,
      border = BorderStroke(1.dp, pillBorder),
      modifier = Modifier
        .weight(1f)
        .testTag("connection_status_pill"),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(
          modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .alpha(if (isConnected) 1f else pulseAlpha)
            .background(dotColor)
            .semantics { contentDescription = if (isConnected) "Connected" else "Searching for PC" },
        )
        Text(
          text = pillText,
          style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.sp),
          color = if (isConnected) colors.primary else colors.secondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }

    Surface(
      shape = RoundedCornerShape(999.dp),
      color = colors.primaryContainer.copy(alpha = 0.72f),
      border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
      modifier = Modifier.testTag("fusion_badge"),
    ) {
      Text(
        text = stringResource(R.string.fusion_badge),
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
        color = colors.primary,
        maxLines = 1,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
      )
    }

    IconButton(
      onClick = onOpenSettings,
      modifier = Modifier.testTag("controller_settings_button"),
    ) {
      Icon(
        imageVector = Icons.Rounded.Settings,
        contentDescription = stringResource(R.string.action_settings),
        tint = colors.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

@Composable
private fun MotionStatusBar(
  linearAccelMag: Float,
  gyroDegPerSec: Float,
  peakAccelMs2: Float,
  peakGyroDegPerSec: Float,
  swingPhase: SwingPhase,
  usingProjectedGravity: Boolean,
  stance: BattingStance,
  onToggleStance: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val normalizedMotion by animateFloatAsState(
    targetValue = (linearAccelMag / 22f).coerceIn(0f, 1f),
    animationSpec = spring(stiffness = 500f),
    label = "motionBarFill",
  )
  val formattedAccel = remember(linearAccelMag) {
    String.format(Locale.US, "%.1f", linearAccelMag)
  }
  val formattedGyro = remember(gyroDegPerSec) {
    String.format(Locale.US, "%.0f", gyroDegPerSec)
  }
  val formattedPeakAcc = remember(peakAccelMs2) {
    String.format(Locale.US, "%.1f", peakAccelMs2)
  }
  val formattedPeakGyro = remember(peakGyroDegPerSec) {
    String.format(Locale.US, "%.0f", peakGyroDegPerSec)
  }

  val phaseColor = when (swingPhase) {
    SwingPhase.SWINGING -> colors.primary
    SwingPhase.ARMED -> colors.secondary
    SwingPhase.IDLE -> colors.onSurfaceVariant
  }
  val phaseLabel = when (swingPhase) {
    SwingPhase.SWINGING -> stringResource(R.string.status_swinging)
    SwingPhase.ARMED -> stringResource(R.string.status_armed)
    SwingPhase.IDLE -> stringResource(R.string.status_idle)
  }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = colors.surface,
    border = BorderStroke(
      1.dp,
      if (swingPhase == SwingPhase.IDLE) colors.outline else phaseColor.copy(alpha = 0.65f),
    ),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.weight(1f),
        ) {
          Box(
            modifier = Modifier
              .size(8.dp)
              .clip(CircleShape)
              .background(phaseColor),
          )
          Text(
            text = "$phaseLabel  $formattedAccel m/s²",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = if (swingPhase == SwingPhase.IDLE) colors.onSurface else phaseColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        Surface(
          shape = RoundedCornerShape(8.dp),
          color = colors.surfaceVariant,
          border = BorderStroke(1.dp, colors.outlineVariant),
          modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggleStance)
            .testTag("stance_toggle_chip"),
        ) {
          Text(
            text = stance.code,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = colors.primary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          )
        }
      }

      LinearProgressIndicator(
        progress = { normalizedMotion },
        color = if (swingPhase == SwingPhase.IDLE) colors.outlineVariant else phaseColor,
        trackColor = colors.background,
        modifier = Modifier
          .fillMaxWidth()
          .height(6.dp)
          .clip(RoundedCornerShape(999.dp)),
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "GYRO: $formattedGyro °/s" + if (usingProjectedGravity) " · PROJ-G" else "",
          style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
          color = colors.onSurfaceVariant,
        )
        Text(
          text = "PEAK: $formattedPeakAcc m/s² · $formattedPeakGyro °/s",
          style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
          color = if (peakAccelMs2 > 6.5f) colors.primary else colors.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun RunningDecisionPanel(
  onPushRun: () -> Unit,
  onStayRun: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Row(
    modifier = Modifier.fillMaxSize(),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Button(
      onClick = onPushRun,
      colors = ButtonDefaults.buttonColors(
        containerColor = colors.primary,
        contentColor = colors.onPrimary,
      ),
      shape = MaterialTheme.shapes.large,
      modifier = Modifier
        .weight(1.25f)
        .fillMaxHeight()
        .testTag("push_run_button"),
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.DirectionsRun,
          contentDescription = null,
          modifier = Modifier.size(34.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
          text = stringResource(R.string.action_push_run),
          style = MaterialTheme.typography.titleLarge,
          textAlign = TextAlign.Center,
        )
      }
    }

    Button(
      onClick = onStayRun,
      colors = ButtonDefaults.buttonColors(
        containerColor = colors.secondary,
        contentColor = colors.onSecondary,
      ),
      shape = MaterialTheme.shapes.large,
      modifier = Modifier
        .weight(0.95f)
        .fillMaxHeight()
        .testTag("stay_run_button"),
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.PanTool,
          contentDescription = null,
          modifier = Modifier.size(30.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
          text = stringResource(R.string.action_stay),
          style = MaterialTheme.typography.titleLarge,
          textAlign = TextAlign.Center,
        )
      }
    }
  }
}

@Composable
private fun DrsReviewPanel(
  remainingFraction: Float,
  onDrsReview: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val infinite = rememberInfiniteTransition(label = "drsPulse")
  val borderAlpha by infinite.animateFloat(
    initialValue = 0.45f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(420, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "drsBorderAlpha",
  )

  Surface(
    shape = MaterialTheme.shapes.large,
    color = colors.tertiaryContainer,
    border = BorderStroke(2.dp, colors.tertiary.copy(alpha = borderAlpha)),
    modifier = Modifier
      .fillMaxSize()
      .clip(MaterialTheme.shapes.large)
      .clickable(onClick = onDrsReview)
      .testTag("drs_review_button"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 20.dp, vertical = 14.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.SpaceBetween,
    ) {
      Spacer(Modifier.height(2.dp))
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
          imageVector = Icons.Rounded.Replay,
          contentDescription = null,
          tint = colors.tertiary,
          modifier = Modifier.size(36.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
          text = stringResource(R.string.action_review_drs),
          style = MaterialTheme.typography.headlineMedium,
          color = colors.onTertiaryContainer,
        )
      }
      LinearProgressIndicator(
        progress = { remainingFraction.coerceIn(0f, 1f) },
        color = colors.tertiary,
        trackColor = colors.background,
        modifier = Modifier
          .fillMaxWidth()
          .height(6.dp)
          .clip(RoundedCornerShape(999.dp)),
      )
    }
  }
}

@Composable
private fun ReadyContextPanel(
  isConnected: Boolean,
  lastEventLabel: String?,
  isWicket: Boolean,
  udpPort: Int,
  volumeDownZero: Boolean,
  rateCapHz: Int,
  onPauseToggle: () -> Unit,
  onTestHaptics: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val headline = when {
    !isConnected -> stringResource(R.string.hint_waiting_pc)
    lastEventLabel != null -> lastEventLabel
    else -> stringResource(R.string.hint_ready_for_ball)
  }

  Surface(
    shape = MaterialTheme.shapes.large,
    color = colors.surface,
    border = BorderStroke(1.dp, colors.outline),
    modifier = Modifier.fillMaxSize(),
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        Text(
          text = headline.uppercase(),
          style = MaterialTheme.typography.titleLarge,
          color = if (isWicket && isConnected) colors.error else colors.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
          text = "UDP :$udpPort · Cap $rateCapHz Hz" +
            if (volumeDownZero) " · ${stringResource(R.string.hint_volume_zero)}" else "",
          style = MaterialTheme.typography.labelSmall,
          color = colors.onSurfaceVariant,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = colors.surfaceVariant,
          border = BorderStroke(1.dp, colors.outlineVariant),
          modifier = Modifier
            .weight(1f)
            .height(50.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onPauseToggle)
            .testTag("pause_button"),
        ) {
          Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.Pause,
              contentDescription = null,
              tint = colors.onSurface,
              modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
              text = stringResource(R.string.action_pause).uppercase(),
              style = MaterialTheme.typography.labelLarge,
              color = colors.onSurface,
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = colors.surfaceVariant,
          border = BorderStroke(1.dp, colors.outlineVariant),
          modifier = Modifier
            .weight(1f)
            .height(50.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onTestHaptics)
            .testTag("test_haptics_button"),
        ) {
          Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.Vibration,
              contentDescription = stringResource(R.string.cd_haptic_test),
              tint = colors.primary,
              modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
              text = "HAPTIC",
              style = MaterialTheme.typography.labelLarge,
              color = colors.onSurface,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun BlindTapZeroPad(
  rippleProgress: Float,
  hitFlashProgress: Float,
  isWicketFlash: Boolean,
  lastEventLabel: String?,
  volumeDownZero: Boolean,
  onZeroStance: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val interactionSource = remember { MutableInteractionSource() }
  val padCd = stringResource(R.string.cd_zero_pad)

  val borderColor: Color = when {
    hitFlashProgress > 0.05f && isWicketFlash -> colors.error.copy(alpha = 0.35f + 0.65f * hitFlashProgress)
    rippleProgress > 0.05f -> colors.primary.copy(alpha = 0.3f + 0.7f * rippleProgress)
    hitFlashProgress > 0.05f -> colors.primary.copy(alpha = 0.3f + 0.7f * hitFlashProgress)
    else -> colors.outline
  }

  val baseColor = colors.surface.copy(alpha = 0.65f)
  val emeraldColor = colors.primary
  val errorColor = colors.error
  val ringColor = colors.outlineVariant.copy(alpha = 0.35f)

  Box(
    modifier = modifier
      .clip(RoundedCornerShape(28.dp))
      .background(baseColor)
      .drawBehind {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = minOf(size.width, size.height) * 0.46f

        drawCircle(
          brush = Brush.radialGradient(
            colors = listOf(
              emeraldColor.copy(alpha = 0.06f + 0.14f * rippleProgress),
              Color.Transparent,
            ),
            center = center,
            radius = maxRadius * 1.15f,
          ),
          center = center,
          radius = maxRadius * 1.15f,
        )

        drawCircle(
          color = ringColor,
          radius = maxRadius * 0.45f,
          center = center,
          style = Stroke(width = 1.dp.toPx()),
        )
        drawCircle(
          color = ringColor.copy(alpha = 0.22f),
          radius = maxRadius * 0.78f,
          center = center,
          style = Stroke(width = 1.dp.toPx()),
        )

        val tick = 10.dp.toPx()
        drawLine(ringColor, Offset(center.x - maxRadius * 0.56f, center.y), Offset(center.x - maxRadius * 0.56f + tick, center.y), 1.dp.toPx())
        drawLine(ringColor, Offset(center.x + maxRadius * 0.56f - tick, center.y), Offset(center.x + maxRadius * 0.56f, center.y), 1.dp.toPx())
        drawLine(ringColor, Offset(center.x, center.y - maxRadius * 0.56f), Offset(center.x, center.y - maxRadius * 0.56f + tick), 1.dp.toPx())
        drawLine(ringColor, Offset(center.x, center.y + maxRadius * 0.56f - tick), Offset(center.x, center.y + maxRadius * 0.56f), 1.dp.toPx())

        if (rippleProgress > 0.01f) {
          val expand = 1f - rippleProgress
          drawCircle(
            color = emeraldColor.copy(alpha = rippleProgress * 0.75f),
            radius = maxRadius * (0.28f + 0.95f * expand),
            center = center,
            style = Stroke(width = 3.dp.toPx()),
          )
        }

        if (hitFlashProgress > 0.01f) {
          val flashColor = if (isWicketFlash) errorColor else emeraldColor
          drawRect(color = flashColor.copy(alpha = hitFlashProgress * 0.14f))
        }
      }
      .clickable(
        interactionSource = interactionSource,
        indication = ripple(color = colors.primary),
        role = Role.Button,
        onClick = onZeroStance,
      )
      .semantics { contentDescription = padCd }
      .testTag("zero_stance_pad"),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(28.dp),
      color = Color.Transparent,
      border = BorderStroke(if (rippleProgress > 0.05f) 2.dp else 1.dp, borderColor),
      modifier = Modifier.fillMaxSize(),
    ) {}

    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
      modifier = Modifier.padding(horizontal = 24.dp),
    ) {
      Surface(
        shape = CircleShape,
        color = if (rippleProgress > 0.05f) colors.primaryContainer else colors.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, if (rippleProgress > 0.05f) colors.primary else colors.outlineVariant),
        modifier = Modifier.size(64.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.GpsFixed,
            contentDescription = null,
            tint = if (rippleProgress > 0.05f) colors.primary else colors.onSurface,
            modifier = Modifier.size(30.dp),
          )
        }
      }
      Spacer(Modifier.height(18.dp))
      Text(
        text = stringResource(R.string.zero_pad_title),
        style = MaterialTheme.typography.displayMedium.copy(
          letterSpacing = 1.6.sp,
          fontSize = 30.sp,
        ),
        color = colors.onSurface,
        textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = if (volumeDownZero) {
          stringResource(R.string.zero_pad_subtitle)
        } else {
          "Tap anywhere on lower pad"
        },
        style = MaterialTheme.typography.labelMedium,
        color = colors.primary,
        textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(6.dp))
      Text(
        text = if (lastEventLabel == "STANCE ZEROED" && rippleProgress > 0.05f) {
          stringResource(R.string.status_zeroed)
        } else {
          stringResource(R.string.zero_pad_hint)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
    }
  }
}
