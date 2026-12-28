package com.drivermonitor.mvp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.drivermonitor.core.model.SourceHealth
import com.drivermonitor.mvp.session.MonitoringSessionController
import com.drivermonitor.mvp.session.SessionUiState

class MainActivity : ComponentActivity() {
    private lateinit var controller: MonitoringSessionController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = MonitoringSessionController(applicationContext)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val uiState by controller.state.collectAsState()
                if (uiState.running) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                DriverMonitorApp(controller = controller, state = uiState)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Visible-only MVP: release camera, IMU, and GNSS immediately when leaving foreground
        controller.stopSession(reason = "app_backgrounded")
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.release()
    }
}

@Composable
private fun DriverMonitorApp(
    controller: MonitoringSessionController,
    state: SessionUiState
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var pendingExportSessionId by remember { mutableStateOf<String?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        controller.startSession(lifecycleOwner, previewViewRef, hasCam)
        selectedTab = 1
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val sid = pendingExportSessionId
        if (uri != null && sid != null) {
            val res = controller.exportSessionZip(sid, uri)
            val msg = if (res.isSuccess) "Exportado: $sid.zip" else "Error: ${res.exceptionOrNull()?.message}"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        pendingExportSessionId = null
    }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Inicio") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Sesión") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Resumen") })
            }

            when (selectedTab) {
                0 -> SetupScreen(
                    state = state,
                    onToggleRecording = controller::setRecordingEnabled,
                    onToggleGpu = controller::setUseGpuDelegate,
                    onToggleImuHz = { controller.setTargetImuHz(if (state.targetImuHz == 50) 100 else 50) },
                    onToggleDebugSound = controller::setDebugSoundAllEvents,
                    onTestAlert = controller::playTestAlert,
                    onStart = {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.CAMERA,
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                )

                1 -> MonitoringScreen(
                    state = state,
                    onPreviewReady = {
                        previewViewRef = it
                        controller.attachPreview(it)
                    },
                    onPreviewReleased = {
                        previewViewRef = null
                        controller.attachPreview(null)
                    },
                    onMark = { label -> controller.addReferenceMark(label) },
                    onRecalibrate = controller::requestRecalibration,
                    onStop = {
                        controller.stopSession("manual_stop")
                        selectedTab = 2
                    }
                )

                2 -> SummaryScreen(
                    state = state,
                    onExport = { sid ->
                        pendingExportSessionId = sid
                        exportLauncher.launch("sesion_$sid.zip")
                    },
                    onDelete = controller::deleteSession
                )
            }
        }
    }
}

@Composable
private fun SetupScreen(
    state: SessionUiState,
    onToggleRecording: (Boolean) -> Unit,
    onToggleGpu: (Boolean) -> Unit,
    onToggleImuHz: () -> Unit,
    onToggleDebugSound: (Boolean) -> Unit,
    onTestAlert: () -> Unit,
    onStart: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Piloto MVP · Android 15 (sin GMS)", style = MaterialTheme.typography.titleLarge)
            Text(
                "Solo opera con la app visible, luz suficiente y teléfono fijo en soporte rígido.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        item {
            val inv = state.imuInventory
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Inventario de hardware", style = MaterialTheme.typography.titleMedium)
                    Text("Acelerómetro: ${if (inv?.hasAccelerometer == true) "Sí (rango ±${"%.1f".format(inv.accelMaxRangeMps2)} m/s²)" else "No"}")
                    Text("Giroscopio: ${if (inv?.hasGyroscope == true) "Sí (volantazo habilitado)" else "No (se abstiene de volantazo)"}")
                    Text("Estado térmico: ${state.thermalStatus} · Batería: ${state.batteryPercent}%")
                }
            }
        }
        item {
            SettingRow("Grabar sesión local (CSV/JSON)", state.recordingEnabled, onToggleRecording)
            SettingRow("Usar delegado GPU (MediaPipe)", state.useGpuDelegate, onToggleGpu)
            SettingRow("Sonido debug en todos los eventos", state.debugSoundAllEvents, onToggleDebugSound)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Frecuencia IMU objetivo: ${state.targetImuHz} Hz")
                OutlinedButton(onClick = onToggleImuHz) {
                    Text("Cambiar a ${if (state.targetImuHz == 50) 100 else 50} Hz")
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onTestAlert, modifier = Modifier.weight(1f)) {
                    Text("Probar alerta")
                }
                Button(onClick = onStart, modifier = Modifier.weight(1f)) {
                    Text("Iniciar sesión")
                }
            }
        }
    }
}

@Composable
private fun MonitoringScreen(
    state: SessionUiState,
    onPreviewReady: (PreviewView) -> Unit,
    onPreviewReleased: () -> Unit,
    onMark: (String) -> Unit,
    onRecalibrate: () -> Unit,
    onStop: () -> Unit
) {
    DisposableEffect(Unit) {
        onDispose { onPreviewReleased() }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Non-blocking alert banner
        state.activeBannerEvent?.let { ev ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF7F1D1D)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "${ev.type.name}${if (ev.experimental) " (EXPERIMENTAL)" else ""}",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    Text(ev.details.toString(), style = MaterialTheme.typography.bodySmall, color = Color.White)
                }
            }
        }

        state.recorderError?.let { err ->
            Text("Aviso de almacenamiento: $err (detección sigue activa)", color = Color(0xFFFBBF24))
        }

        // Source health chips
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HealthBadge("Cámara", state.cameraHealth, state.cameraReason, Modifier.weight(1f))
            HealthBadge("IMU", state.imuHealth, state.imuReason, Modifier.weight(1f))
            HealthBadge("GNSS", state.gnssHealth, state.gnssReason, Modifier.weight(1f))
        }

        Text(
            "Rostro útil: ${"%.1f".format(state.usefulFaceFps)}/s · IMU: ${"%.1f".format(state.observedImuHz)} Hz · " +
                "Cal: ${state.calibrationStatus.name} · Vel: ${state.lastSpeedMps?.let { "%.1f m/s".format(it) } ?: "N/D"} · " +
                "Térmico: ${state.thermalStatus} · Bat: ${state.batteryPercent}%",
            style = MaterialTheme.typography.bodySmall
        )

        // Camera preview with live eye-closure & face-quality HUD overlay
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(290.dp)
                .clip(MaterialTheme.shapes.medium)
        ) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }.also { onPreviewReady(it) }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Top status pill
            val pillColor = when {
                !state.running -> Color(0xAA374151)
                state.eyesClosedNow -> Color(0xCC991B1B)
                state.observableNow -> Color(0xCC14532D)
                else -> Color(0xCC78350F)
            }
            val pillText = when {
                !state.running -> "Cámara detenida"
                state.eyesClosedNow -> "OJOS CERRADOS · ${state.continuousClosureMs} / 1500 ms"
                state.observableNow -> "Rostro observable"
                state.faceDetected -> "Rostro fuera de zona / tamaño insuficiente"
                else -> "Sin rostro detectado"
            }
            Text(
                text = pillText,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(pillColor, shape = MaterialTheme.shapes.small)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )

            // Bottom live factors strip
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0x99000000))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (state.continuousClosureMs > 0L) {
                    LinearProgressIndicator(
                        progress = { (state.continuousClosureMs / 1500f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = Color(0xFFEF4444),
                        trackColor = Color(0x55FFFFFF)
                    )
                }
                val blinkL = state.leftBlinkScore?.let { "%.2f".format(it) } ?: "--"
                val blinkR = state.rightBlinkScore?.let { "%.2f".format(it) } ?: "--"
                val earL = state.leftEar?.let { "%.2f".format(it) } ?: "--"
                val earR = state.rightEar?.let { "%.2f".format(it) } ?: "--"
                val facePct = state.faceSizeRatio?.let { "${(it * 100f).toInt()}%" } ?: "--"
                val zoneText = if (state.faceDetected) (if (state.inDriverZone) "OK" else "Fuera") else "--"
                Text(
                    text = "Blink I/D: $blinkL / $blinkR (≥0.55) · EAR I/D: $earL / $earR (≤0.21)",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White
                )
                Text(
                    text = "Tamaño rostro: $facePct (≥8%) · Zona: $zoneText · Cierre: ${state.continuousClosureMs} ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFE5E7EB)
                )
                val jaw = state.jawOpenScore?.let { "%.2f".format(it) } ?: "--"
                val mar = state.mouthAspectRatio?.let { "%.2f".format(it) } ?: "--"
                val pitch = state.headPitchDeg?.let { "%.1f".format(it) } ?: "--"
                Text(
                    text = "Bostezo jaw/MAR: $jaw / $mar (≥0.50) · ${state.continuousYawnMs}/1500 ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White
                )
                Text(
                    text = "Cabeceo pitch: $pitch° · caída ${"%.1f".format(state.pitchDropDeg)}° (≥18°) · ${state.continuousNodMs}/900 ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFE5E7EB)
                )
            }
        }

        // Reference marks for parked/co-pilot drills
        val compactPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { onMark("ojos_cerrados") }, modifier = Modifier.weight(1f), contentPadding = compactPadding) {
                Text("Marca ojos", maxLines = 1)
            }
            OutlinedButton(onClick = { onMark("frenon") }, modifier = Modifier.weight(1f), contentPadding = compactPadding) {
                Text("Marca frenón", maxLines = 1)
            }
            OutlinedButton(onClick = { onMark("volantazo") }, modifier = Modifier.weight(1f), contentPadding = compactPadding) {
                Text("Marca giro", maxLines = 1)
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { onMark("bostezo") }, modifier = Modifier.weight(1f), contentPadding = compactPadding) {
                Text("Marca bostezo", maxLines = 1)
            }
            OutlinedButton(onClick = { onMark("cabeceo") }, modifier = Modifier.weight(1f), contentPadding = compactPadding) {
                Text("Marca cabeceo", maxLines = 1)
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRecalibrate, modifier = Modifier.weight(1f)) {
                Text("Recalibrar IMU")
            }
            Button(onClick = onStop, modifier = Modifier.weight(1f)) {
                Text("Detener sesión")
            }
        }

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(state.recentEvents) { ev ->
                Text(
                    "${ev.id} · ${ev.type.name} (${ev.durationMs} ms) ${ev.details}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun SummaryScreen(
    state: SessionUiState,
    onExport: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        state.lastSummary?.let { s ->
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Última sesión: ${s.sessionId}", style = MaterialTheme.typography.titleMedium)
                        Text("Duración: ${s.durationMs / 1000} s")
                        Text("Cobertura ocular observable: ${"%.1f".format(s.observableEyeCoverageRatio * 100f)}%")
                        Text("Rostro útil: ${"%.1f".format(s.usefulFaceResultsPerSec)}/s · Hueco máx: ${s.maxFaceGapMs} ms")
                        Text("IMU: ${"%.1f".format(s.observedImuHz)} Hz · Hueco máx: ${s.maxImuGapMs} ms")
                        Text("Eventos: ${s.eventCounts}")
                    }
                }
            }
        }
        item {
            Text("Sesiones guardadas localmente", style = MaterialTheme.typography.titleMedium)
        }
        items(state.savedSessions) { sid ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(sid, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onExport(sid) }) { Text("Exportar ZIP") }
                    OutlinedButton(onClick = { onDelete(sid) }) { Text("Borrar") }
                }
            }
        }
    }
}

@Composable
private fun SettingRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun HealthBadge(title: String, health: SourceHealth, reason: String, modifier: Modifier) {
    val bg = when (health) {
        SourceHealth.ACTIVE -> Color(0xFF14532D)
        SourceHealth.DEGRADED -> Color(0xFF78350F)
        SourceHealth.UNAVAILABLE -> Color(0xFF7F1D1D)
        SourceHealth.STOPPED -> Color(0xFF374151)
    }
    Column(
        modifier = modifier
            .background(bg, shape = MaterialTheme.shapes.small)
            .padding(6.dp)
    ) {
        Text("$title: ${health.name}", style = MaterialTheme.typography.labelMedium, color = Color.White)
        Text(reason, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
    }
}
