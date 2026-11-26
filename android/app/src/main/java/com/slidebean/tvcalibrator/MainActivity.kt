package com.slidebean.tvcalibrator

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import com.slidebean.tvcalibrator.ui.GuidedController
import com.slidebean.tvcalibrator.ui.TVCalibratorApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scope = rememberCoroutineScope()
            val controller = remember { GuidedController(applicationContext, scope) }
            val running by controller.camera.running.collectAsState()
            val sweeping by controller.sweepRunning.collectAsState()

            DisposableEffect(running, sweeping) {
                if (running || sweeping) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            DisposableEffect(Unit) {
                onDispose { controller.camera.stop() }
            }

            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFFD60A),
                    onPrimary = Color.Black,
                    background = Color(0xFF101315),
                    surface = Color(0xFF1A1F22)
                )
            ) {
                TVCalibratorApp(controller)
            }
        }
    }
}
