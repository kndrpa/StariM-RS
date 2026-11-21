package io.stari.monitor.next

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.stari.monitor.next.ui.MonitorViewModel
import io.stari.monitor.next.ui.NextApp
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.diagnostics.DiagnosticLog

class MainActivity : ComponentActivity() {
    private val model: MonitorViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticLog.event("app", "activity created build=${BuildConfig.VERSION_CODE}")
        enableEdgeToEdge()
        setContent { NextApp(model) }
    }
    override fun onStart() { super.onStart(); model.start() }
    override fun onStop() { model.stop(); super.onStop() }
}
