package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.BattingStance
import com.example.ui.ControllerViewModel
import com.example.ui.components.SettingsBottomSheet
import com.example.ui.screens.ControllerScreen
import com.example.ui.theme.OpenWiiCricketTheme

class MainActivity : ComponentActivity() {

  private val viewModel: ControllerViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    // Keep screen awake on the live batting controller
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

    setContent {
      OpenWiiCricketTheme {
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val context = LocalContext.current

        val notificationPermissionLauncher =
          rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Auto-connect proceeds regardless of notification permission
          }

        LaunchedEffect(Unit) {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
              context,
              Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
              notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
          }
          viewModel.ensureAutoConnectRunning()
        }

        ControllerScreen(
          uiState = uiState,
          onZeroStance = viewModel::sendZeroStance,
          onPushRun = viewModel::sendPushRun,
          onStayRun = viewModel::sendStayRun,
          onDrsReview = viewModel::sendDrsReview,
          onPauseToggle = viewModel::sendPauseToggle,
          onToggleStance = {
            val next =
              if (uiState.settings.stance == BattingStance.RHB) BattingStance.LHB else BattingStance.RHB
            viewModel.setStance(next)
          },
          onTestHaptics = viewModel::testHaptics,
          onOpenSettings = viewModel::openSettings,
        )

        if (uiState.isSettingsSheetOpen) {
          SettingsBottomSheet(
            settings = uiState.settings,
            onDismiss = viewModel::closeSettings,
            onSelectStance = viewModel::setStance,
            onToggleInvertX = viewModel::setInvertX,
            onChangeSensitivity = viewModel::setSensitivity,
            onChangeHaptics = viewModel::setHapticsIntensity,
            onTestHaptics = viewModel::testHaptics,
            onToggleVolumeDownZero = viewModel::setVolumeDownZero,
            onSelectRateCap = viewModel::setRateCapHz,
            onSaveManualOverride = viewModel::saveManualOverride,
            onClearManualOverride = viewModel::clearManualOverride,
          )
        }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    viewModel.ensureAutoConnectRunning()
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
    if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event?.repeatCount == 0) {
      if (viewModel.onVolumeDownPressed()) {
        return true
      }
    }
    return super.onKeyDown(keyCode, event)
  }
}
