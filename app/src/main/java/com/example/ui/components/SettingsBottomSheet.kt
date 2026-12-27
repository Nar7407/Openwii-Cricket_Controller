package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.BattingStance
import com.example.data.ControllerSettings
import com.example.data.SettingsRepository
import com.example.protocol.CricketProtocol
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
  settings: ControllerSettings,
  onDismiss: () -> Unit,
  onSelectStance: (BattingStance) -> Unit,
  onToggleInvertX: (Boolean) -> Unit,
  onChangeSensitivity: (Float) -> Unit,
  onChangeHaptics: (Float) -> Unit,
  onTestHaptics: () -> Unit,
  onToggleVolumeDownZero: (Boolean) -> Unit,
  onSelectRateCap: (Int) -> Unit,
  onSaveManualOverride: (ip: String, udpPort: Int, feedbackPort: Int) -> Unit,
  onClearManualOverride: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

  var ipText by remember(settings.manualIpOverride) { mutableStateOf(settings.manualIpOverride) }
  var udpPortText by remember(settings.udpPort) { mutableStateOf(settings.udpPort.toString()) }
  var fbPortText by remember(settings.feedbackPort) { mutableStateOf(settings.feedbackPort.toString()) }
  var endpointError by remember { mutableStateOf<String?>(null) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = colors.surface,
    contentColor = colors.onSurface,
    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .navigationBarsPadding()
        .padding(horizontal = 20.dp)
        .padding(bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
      Text(
        text = stringResource(R.string.settings_title),
        style = MaterialTheme.typography.headlineSmall,
        color = colors.onSurface,
      )

      // Batting stance RHB / LHB
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.settings_stance_label),
          style = MaterialTheme.typography.titleMedium,
          color = colors.onSurface,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          SegmentedOption(
            label = "RHB (Right)",
            selected = settings.stance == BattingStance.RHB,
            onClick = { onSelectStance(BattingStance.RHB) },
            modifier = Modifier
              .weight(1f)
              .testTag("setting_stance_rhb"),
          )
          SegmentedOption(
            label = "LHB (Left)",
            selected = settings.stance == BattingStance.LHB,
            onClick = { onSelectStance(BattingStance.LHB) },
            modifier = Modifier
              .weight(1f)
              .testTag("setting_stance_lhb"),
          )
        }
      }

      // Sensor Rate Cap (120 / 200 / 250 Hz)
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.settings_rate_cap),
          style = MaterialTheme.typography.titleMedium,
          color = colors.onSurface,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          SettingsRepository.SUPPORTED_RATE_CAPS.forEach { rateHz ->
            SegmentedOption(
              label = "$rateHz Hz",
              selected = settings.rateCapHz == rateHz,
              onClick = { onSelectRateCap(rateHz) },
              modifier = Modifier
                .weight(1f)
                .testTag("setting_rate_$rateHz"),
            )
          }
        }
      }

      // Sensitivity / Swing Feel Slider
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.settings_sensitivity),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
          )
          Text(
            text = "${(settings.sensitivity * 100f).roundToInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = colors.primary,
          )
        }
        Slider(
          value = settings.sensitivity,
          onValueChange = onChangeSensitivity,
          valueRange = 0.5f..1.5f,
          colors = SliderDefaults.colors(
            thumbColor = colors.primary,
            activeTrackColor = colors.primary,
            inactiveTrackColor = colors.outline,
          ),
          modifier = Modifier.testTag("setting_sensitivity_slider"),
        )
      }

      // Haptics Intensity Slider
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.settings_haptics),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
          )
          Text(
            text = "${(settings.hapticsIntensity * 100f).roundToInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = colors.primary,
          )
        }
        Slider(
          value = settings.hapticsIntensity,
          onValueChange = onChangeHaptics,
          onValueChangeFinished = onTestHaptics,
          valueRange = 0f..1f,
          colors = SliderDefaults.colors(
            thumbColor = colors.primary,
            activeTrackColor = colors.primary,
            inactiveTrackColor = colors.outline,
          ),
          modifier = Modifier.testTag("setting_haptics_slider"),
        )
      }

      HorizontalDivider(color = colors.outline)

      ToggleRow(
        title = stringResource(R.string.settings_invert_x),
        subtitle = stringResource(R.string.settings_invert_x_desc),
        checked = settings.invertX,
        onCheckedChange = onToggleInvertX,
        testTag = "setting_invert_x_switch",
      )

      ToggleRow(
        title = stringResource(R.string.settings_volume_zero),
        subtitle = stringResource(R.string.settings_volume_zero_desc),
        checked = settings.volumeDownZero,
        onCheckedChange = onToggleVolumeDownZero,
        testTag = "setting_volume_zero_switch",
      )

      HorizontalDivider(color = colors.outline)

      // Hidden fallback: Optional Manual IP Override
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = stringResource(R.string.settings_manual_override),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
          )
          Text(
            text = stringResource(R.string.settings_manual_override_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
          )
        }
        OutlinedTextField(
          value = ipText,
          onValueChange = {
            ipText = it
            endpointError = null
          },
          label = { Text(stringResource(R.string.label_pc_ip)) },
          placeholder = { Text(settings.lastIp.ifEmpty { "192.168.1.12" }) },
          singleLine = true,
          textStyle = MaterialTheme.typography.labelMedium.copy(color = colors.onSurface),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outline,
            focusedContainerColor = colors.surfaceVariant,
            unfocusedContainerColor = colors.surfaceVariant,
          ),
          shape = MaterialTheme.shapes.small,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("setting_manual_override_ip"),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          OutlinedTextField(
            value = udpPortText,
            onValueChange = {
              udpPortText = it.filter { ch -> ch.isDigit() }
              endpointError = null
            },
            label = { Text(stringResource(R.string.label_udp_port)) },
            singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = colors.onSurface),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = colors.primary,
              unfocusedBorderColor = colors.outline,
              focusedContainerColor = colors.surfaceVariant,
              unfocusedContainerColor = colors.surfaceVariant,
            ),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.weight(1f),
          )
          OutlinedTextField(
            value = fbPortText,
            onValueChange = {
              fbPortText = it.filter { ch -> ch.isDigit() }
              endpointError = null
            },
            label = { Text(stringResource(R.string.label_feedback_port)) },
            singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = colors.onSurface),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = colors.primary,
              unfocusedBorderColor = colors.outline,
              focusedContainerColor = colors.surfaceVariant,
              unfocusedContainerColor = colors.surfaceVariant,
            ),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.weight(1f),
          )
        }
        endpointError?.let {
          Text(
            text = it,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.error,
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Button(
            onClick = {
              val cleanIp = CricketProtocol.normalizeIp(ipText)
              val udp = udpPortText.toIntOrNull()
              val fb = fbPortText.toIntOrNull()
              when {
                cleanIp.isNotEmpty() && !CricketProtocol.isValidIpv4(cleanIp) ->
                  endpointError = "Enter a valid IPv4 address or leave blank"
                udp == null || udp !in 1..65535 ->
                  endpointError = "Sensor port must be 1–65535"
                fb == null || fb !in 1..65535 ->
                  endpointError = "Feedback port must be 1–65535"
                else -> onSaveManualOverride(cleanIp, udp, fb)
              }
            },
            colors = ButtonDefaults.buttonColors(
              containerColor = colors.primary,
              contentColor = colors.onPrimary,
            ),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
              .weight(1f)
              .height(48.dp)
              .testTag("setting_save_override_button"),
          ) {
            Text(
              text = stringResource(R.string.settings_save_override),
              style = MaterialTheme.typography.labelLarge,
            )
          }

          if (settings.manualIpOverride.isNotEmpty()) {
            OutlinedButton(
              onClick = {
                ipText = ""
                udpPortText = CricketProtocol.DEFAULT_SENSOR_PORT.toString()
                fbPortText = CricketProtocol.DEFAULT_FEEDBACK_PORT.toString()
                endpointError = null
                onClearManualOverride()
              },
              border = BorderStroke(1.dp, colors.outlineVariant),
              shape = MaterialTheme.shapes.medium,
              modifier = Modifier
                .height(48.dp)
                .testTag("setting_clear_override_button"),
            ) {
              Text(
                text = stringResource(R.string.settings_clear_override),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SegmentedOption(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = if (selected) colors.primaryContainer else colors.surfaceVariant,
    border = BorderStroke(1.dp, if (selected) colors.primary else colors.outline),
    modifier = modifier
      .height(48.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable(onClick = onClick),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium.copy(
          fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        ),
        color = if (selected) colors.primary else colors.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun ToggleRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  testTag: String,
) {
  val colors = MaterialTheme.colorScheme
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Column(
      modifier = Modifier
        .weight(1f)
        .padding(end = 16.dp),
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = colors.onSurface,
      )
      Spacer(Modifier.height(2.dp))
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      colors = SwitchDefaults.colors(
        checkedThumbColor = colors.onPrimary,
        checkedTrackColor = colors.primary,
        uncheckedThumbColor = colors.onSurfaceVariant,
        uncheckedTrackColor = colors.surfaceVariant,
        uncheckedBorderColor = colors.outlineVariant,
      ),
      modifier = Modifier.testTag(testTag),
    )
  }
}
