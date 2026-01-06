package com.yourname.screenrecordx

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.yourname.screenrecordx.data.PreferencesManager
import com.yourname.screenrecordx.ui.screens.MainScreen
import com.yourname.screenrecordx.ui.screens.RecordingsScreen
import com.yourname.screenrecordx.ui.screens.SettingsScreen
import com.yourname.screenrecordx.ui.theme.ScreenrecordXTheme
import com.yourname.screenrecordx.ui.viewmodel.RecordingBroadcastReceiver
import com.yourname.screenrecordx.ui.viewmodel.RecordingViewModel
import com.yourname.screenrecordx.ui.viewmodel.RecordingViewModelFactory
import com.yourname.screenrecordx.ui.viewmodel.RecordingsViewModel
import com.yourname.screenrecordx.ui.viewmodel.RecordingsViewModelFactory

class MainActivity : ComponentActivity() {
    private lateinit var preferencesManager: PreferencesManager
    private var recordingCallback: ((Int, Intent) -> Unit)? = null
    private var broadcastReceiver: RecordingBroadcastReceiver? = null

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.let { data ->
                recordingCallback?.invoke(result.resultCode, data)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        preferencesManager = PreferencesManager(applicationContext)
        
        enableEdgeToEdge()
        setContent {
            val viewModel: RecordingViewModel = viewModel(
                factory = RecordingViewModelFactory(preferencesManager)
            )
            
            // Register broadcast receiver
            DisposableEffect(Unit) {
                broadcastReceiver = RecordingBroadcastReceiver(
                    onError = { error ->
                        viewModel.handleRecordingError(error)
                    },
                    onClipSaved = { filePath ->
                        viewModel.handleClipSaved(filePath)
                    }
                )
                val filter = IntentFilter().apply {
                    addAction("com.yourname.screenrecordx.RECORDING_ERROR")
                    addAction("com.yourname.screenrecordx.CLIP_SAVED")
                }
                
                // Register with appropriate flag for Android 13+
                val receiver = broadcastReceiver
                if (receiver != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                    } else {
                        @SuppressLint("UnspecifiedRegisterReceiverFlag")
                        @Suppress("DEPRECATION")
                        registerReceiver(receiver, filter)
                    }
                }
                
                onDispose {
                    broadcastReceiver?.let { unregisterReceiver(it) }
                }
            }
            
            recordingCallback = { resultCode, data ->
                viewModel.startRecording(this@MainActivity, resultCode, data)
            }
            
            // Auto-start recording on app launch
            LaunchedEffect(Unit) {
                // Small delay to ensure everything is initialized
                kotlinx.coroutines.delay(500)
                val projectionManager = getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                val captureIntent = projectionManager.createScreenCaptureIntent()
                screenCaptureLauncher.launch(captureIntent)
            }
            
            val recordingsViewModel: RecordingsViewModel = viewModel(
                factory = RecordingsViewModelFactory(applicationContext)
            )
            
            // Refresh recordings when clip is saved
            DisposableEffect(Unit) {
                val filter = IntentFilter("com.yourname.screenrecordx.CLIP_SAVED")
                val refreshReceiver = object : android.content.BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        recordingsViewModel.loadRecordings()
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(refreshReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @SuppressLint("UnspecifiedRegisterReceiverFlag")
                    @Suppress("DEPRECATION")
                    registerReceiver(refreshReceiver, filter)
                }
                
                onDispose {
                    unregisterReceiver(refreshReceiver)
                }
            }
            
            ScreenrecordXTheme {
                ReplayXApp(
                    viewModel = viewModel,
                    recordingsViewModel = recordingsViewModel,
                    onRequestScreenCapture = {
                        val projectionManager = getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                        val captureIntent = projectionManager.createScreenCaptureIntent()
                        screenCaptureLauncher.launch(captureIntent)
                    }
                )
            }
        }
    }
}

@Composable
fun ReplayXApp(
    viewModel: RecordingViewModel,
    recordingsViewModel: RecordingsViewModel,
    onRequestScreenCapture: () -> Unit
) {
    val navController = rememberNavController()
    
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "main",
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            composable("main") {
                MainScreen(
                    viewModel = viewModel,
                    onRequestPermission = onRequestScreenCapture,
                    onNavigateToSettings = {
                        navController.navigate("settings")
                    },
                    onNavigateToRecordings = {
                        navController.navigate("recordings")
                    }
                )
            }
            composable("settings") {
                SettingsScreen(
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable("recordings") {
                RecordingsScreen(
                    viewModel = recordingsViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}