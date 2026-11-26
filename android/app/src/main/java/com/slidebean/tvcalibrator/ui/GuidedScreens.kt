package com.slidebean.tvcalibrator.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.slidebean.calibrationkit.Analysis
import com.slidebean.calibrationkit.LiveReading
import com.slidebean.calibrationkit.Patterns
import com.slidebean.calibrationkit.Report
import com.slidebean.calibrationkit.SignalMode
import com.slidebean.calibrationkit.Vec3
import com.slidebean.tvcalibrator.camera.CameraMeter
import com.slidebean.tvcalibrator.model.Brand
import com.slidebean.tvcalibrator.model.ColourMenu
import com.slidebean.tvcalibrator.model.GamutCheck
import com.slidebean.tvcalibrator.model.GuideStep
import com.slidebean.tvcalibrator.model.PanelType
import com.slidebean.tvcalibrator.model.PatternLinks
import com.slidebean.tvcalibrator.model.TVRecord
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

private val BgDark = Color(0xFF101315)
private val CardDark = Color(0xFF1A1F22)
private val AccentYellow = Color(0xFFFFD60A)
private val MutedText = Color(0xFF9BA4A8)
private val GreenOk = Color(0xFF81C784)
private val RedWarn = Color(0xFFE57373)

enum class AppScreen { home, guide, camera }

@Composable
fun TVCalibratorApp(controller: GuidedController) {
    var screen by remember { mutableStateOf(AppScreen.home) }
    var showAddTv by remember { mutableStateOf(false) }

    val tvs by controller.tvs.collectAsState()
    val selectedId by controller.selectedTvId.collectAsState()
    val mode by controller.mode.collectAsState()
    val guide by controller.guide.collectAsState()
    val camRunning by controller.camera.running.collectAsState()
    val camDark by controller.camera.dark.collectAsState()

    val tv = tvs.firstOrNull { it.id == selectedId }

    Scaffold(containerColor = BgDark) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            when (screen) {
                AppScreen.home -> HomeScreen(
                    tvs = tvs,
                    selected = tv,
                    mode = mode,
                    cameraReady = camRunning && camDark != null,
                    doneCount = guide.progress.done.size,
                    onSelectTv = controller::selectTV,
                    onSelectMode = controller::selectMode,
                    onAddTv = { showAddTv = true },
                    onOpenCamera = { screen = AppScreen.camera },
                    onStartCalibration = { screen = AppScreen.guide }
                )
                AppScreen.camera -> {
                    BackHandler { screen = AppScreen.home }
                    CameraSetupScreen(
                        camera = controller.camera,
                        onBack = { screen = AppScreen.home }
                    )
                }
                AppScreen.guide -> if (tv != null) {
                    GuidedFlowScreen(
                        tv = tv,
                        mode = mode,
                        controller = controller,
                        onOpenCamera = { screen = AppScreen.camera },
                        onBack = {
                            controller.stopLive()
                            screen = AppScreen.home
                        }
                    )
                }
            }
        }
    }

    if (showAddTv) {
        AddTvDialog(
            onDismiss = { showAddTv = false },
            onAdd = { name, brand, panel ->
                controller.addTV(name, brand, panel)
                showAddTv = false
            }
        )
    }
}

@Composable
private fun HomeScreen(
    tvs: List<TVRecord>,
    selected: TVRecord?,
    mode: SignalMode,
    cameraReady: Boolean,
    doneCount: Int,
    onSelectTv: (String) -> Unit,
    onSelectMode: (SignalMode) -> Unit,
    onAddTv: () -> Unit,
    onOpenCamera: () -> Unit,
    onStartCalibration: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("TV Calibrator", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
        Text(
            "${Build.MANUFACTURER} ${Build.MODEL} • S22 Ultra RAW Meter",
            style = MaterialTheme.typography.bodySmall,
            color = MutedText
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onOpenCamera, modifier = Modifier.weight(1f)) {
                Text(if (cameraReady) "Camera Ready ✓" else "Camera Setup")
            }
            OutlinedButton(onClick = onAddTv, modifier = Modifier.weight(1f)) {
                Text("+ Add TV")
            }
        }

        Text("Your TVs", style = MaterialTheme.typography.titleSmall, color = MutedText)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            for (item in tvs) {
                FilterChip(
                    selected = item.id == selected?.id,
                    onClick = { onSelectTv(item.id) },
                    label = { Text(item.name) }
                )
            }
        }

        if (selected != null) {
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(selected.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(
                        "${selected.brand.label} • ${selected.panel.label} • ${selected.multipoint.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                    Text("Signal Format", style = MaterialTheme.typography.labelMedium, color = MutedText)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        for (m in SignalMode.entries) {
                            FilterChip(
                                selected = m == mode,
                                onClick = { onSelectMode(m) },
                                label = { Text(m.label) }
                            )
                        }
                    }
                    Text(
                        "Progress: $doneCount / ${GuideStep.stepper.size} steps complete",
                        style = MaterialTheme.typography.bodySmall,
                        color = AccentYellow
                    )
                    Button(onClick = onStartCalibration, modifier = Modifier.fillMaxWidth()) {
                        Text(if (doneCount == 0) "Start ${mode.label} Calibration" else "Continue ${mode.label} Calibration")
                    }
                }
            }
        }
    }
}

@Composable
private fun GuidedFlowScreen(
    tv: TVRecord,
    mode: SignalMode,
    controller: GuidedController,
    onOpenCamera: () -> Unit,
    onBack: () -> Unit
) {
    val guide by controller.guide.collectAsState()
    val live by controller.live.collectAsState()
    val sweepRunning by controller.sweepRunning.collectAsState()
    val sweepStatus by controller.sweepStatus.collectAsState()
    val error by controller.error.collectAsState()
    val step = guide.progress.step

    BackHandler {
        when {
            sweepRunning -> controller.cancelSweep()
            step == GuideStep.fine -> controller.goToStep(GuideStep.check)
            step.previous != null -> controller.goToStep(step.previous!!)
            else -> onBack()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("${tv.name} · ${mode.label}", color = Color.White, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = controller::resetProgress) { Text("Reset") }
        }

        // 7-step horizontal bar
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            for (s in GuideStep.stepper) {
                val isDone = s in guide.progress.done
                FilterChip(
                    selected = s == step,
                    onClick = { controller.goToStep(s) },
                    label = { Text(if (isDone) "${s.label} ✓" else s.label) }
                )
            }
        }

        error?.let { err ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF331B1B)), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(err, color = RedWarn, style = MaterialTheme.typography.bodySmall)
                    if (!tv.isDemo && !controller.camera.ready) {
                        OutlinedButton(onClick = onOpenCamera) { Text("Open Camera Setup") }
                    }
                }
            }
        }

        when (step) {
            GuideStep.setup -> SetupStepView(tv, mode, controller.camera.ready, onOpenCamera) {
                controller.markStepDone(GuideStep.setup, advance = true)
            }
            GuideStep.before -> QuickStepView(
                title = "Before Check",
                mode = mode,
                brand = tv.brand,
                report = controller.latestReport(QuickKind.before),
                running = sweepRunning,
                status = sweepStatus,
                onMeasure = { controller.runQuick(QuickKind.before) },
                onPlayPauseCast = controller::sendMediaPlayPause,
                onRestartCast = controller::sendMediaRestart,
                onCancel = controller::cancelSweep,
                onNext = { controller.markStepDone(GuideStep.before, advance = true) }
            )
            GuideStep.bright -> WhiteBalanceStepView(
                tv = tv,
                title = "Bright End (${tv.brand.gainName})",
                patchId = controller.plan.gain,
                live = live,
                isGain = true,
                controller = controller,
                onNext = { controller.markStepDone(GuideStep.bright, advance = true) }
            )
            GuideStep.dark -> WhiteBalanceStepView(
                tv = tv,
                title = "Dark End (${tv.brand.offsetName})",
                patchId = controller.plan.offset,
                live = live,
                isGain = false,
                controller = controller,
                onNext = { controller.markStepDone(GuideStep.dark, advance = true) }
            )
            GuideStep.check -> CheckStepView(
                mode = mode,
                brand = tv.brand,
                report = controller.latestReport(QuickKind.check),
                running = sweepRunning,
                status = sweepStatus,
                onMeasure = { controller.runQuick(QuickKind.check) },
                onPlayPauseCast = controller::sendMediaPlayPause,
                onRestartCast = controller::sendMediaRestart,
                onCancel = controller::cancelSweep,
                onFineTune = { controller.goToStep(GuideStep.fine) },
                onNext = { controller.markStepDone(GuideStep.check, advance = true) }
            )
            GuideStep.colours -> ColoursStepView(
                tv = tv,
                mode = mode,
                doneColours = guide.progress.colours,
                selectedColour = guide.progress.colour ?: "RED",
                live = live,
                controller = controller,
                onNext = { controller.markStepDone(GuideStep.colours, advance = true) }
            )
            GuideStep.after -> QuickStepView(
                title = "After Check",
                mode = mode,
                brand = tv.brand,
                report = controller.latestReport(QuickKind.after),
                running = sweepRunning,
                status = sweepStatus,
                onMeasure = { controller.runQuick(QuickKind.after) },
                onPlayPauseCast = controller::sendMediaPlayPause,
                onRestartCast = controller::sendMediaRestart,
                onCancel = controller::cancelSweep,
                onNext = { controller.markStepDone(GuideStep.after, advance = false) }
            )
            GuideStep.fine -> FineTuneStepView(
                tv = tv,
                finePids = controller.plan.fine,
                selectedPid = guide.progress.finePid ?: controller.plan.fine.first(),
                live = live,
                controller = controller,
                onBackToCheck = { controller.goToStep(GuideStep.check) }
            )
        }
    }
}

@Composable
private fun SetupStepView(
    tv: TVRecord,
    mode: SignalMode,
    cameraReady: Boolean,
    onOpenCamera: () -> Unit,
    onDone: () -> Unit
) {
    val context = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("1. Set up your ${tv.brand.label} TV (${mode.label})", fontWeight = FontWeight.SemiBold, color = Color.White)
            for (line in tv.brand.setup(mode)) {
                Text("• $line", color = Color(0xFFD0D7DA), style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(color = Color(0xFF2B3135))
            Text("2. Pattern Videos", fontWeight = FontWeight.SemiBold, color = Color.White)
            Text(
                if (mode.isHDR && mode != SignalMode.hdr10) "Play the ${mode.packFolder} pattern files from a USB stick."
                else "Play the TV Calibrator ${mode.label} videos on your TV's YouTube app or USB.",
                color = MutedText,
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PatternLinks.PLAYLIST_URL)))
                }) {
                    Text("Open Pattern Playlist")
                }
                OutlinedButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PatternLinks.CHANNEL_URL)))
                }) {
                    Text("Slidebean Channel")
                }
            }
            if (!tv.isDemo && !cameraReady) {
                OutlinedButton(onClick = onOpenCamera, modifier = Modifier.fillMaxWidth()) {
                    Text("Set up S22 Ultra Camera First")
                }
            }
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
                Text("TV is Set Up — Next: Before Check")
            }
        }
    }
}

@Composable
private fun PatternPlayBar(
    mode: SignalMode,
    patchId: String,
    onPlayPauseCast: () -> Unit,
    onRestartCast: () -> Unit
) {
    val context = LocalContext.current
    val file = Patterns.packFile(mode, patchId) ?: patchId
    val url = PatternLinks.urlOrPlaylist(mode, patchId)
    Text("Play: $file", color = AccentYellow, style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) {
            Text(if (PatternLinks.videoUrl(mode, patchId) != null) "Open Video" else "Open Playlist")
        }
        OutlinedButton(onClick = onRestartCast) {
            Text("⏮ 0:00")
        }
        OutlinedButton(onClick = onPlayPauseCast) {
            Text("⏯ Play/Pause")
        }
    }
}

@Composable
private fun QuickStepView(
    title: String,
    mode: SignalMode,
    brand: Brand,
    report: Report?,
    running: Boolean,
    status: String?,
    onMeasure: () -> Unit,
    onPlayPauseCast: () -> Unit,
    onRestartCast: () -> Unit,
    onCancel: () -> Unit,
    onNext: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = Color.White)
            PatternPlayBar(mode = mode, patchId = "QUICK", onPlayPauseCast = onPlayPauseCast, onRestartCast = onRestartCast)
            status?.let {
                Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall)
                if (running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (running) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
            } else {
                Button(onClick = onMeasure, modifier = Modifier.fillMaxWidth()) {
                    Text(if (report == null) "Measure Quick Check" else "Re-measure")
                }
            }
        }
    }

    report?.let { ReportSummaryCard(it, mode, brand) }
    if (report != null && !running) {
        Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
    }
}

@Composable
private fun CheckStepView(
    mode: SignalMode,
    brand: Brand,
    report: Report?,
    running: Boolean,
    status: String?,
    onMeasure: () -> Unit,
    onPlayPauseCast: () -> Unit,
    onRestartCast: () -> Unit,
    onCancel: () -> Unit,
    onFineTune: () -> Unit,
    onNext: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Check & Fine-tune", fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("Checks bright, middle, and dark grey balance after 2-point adjustments.", color = MutedText, style = MaterialTheme.typography.bodySmall)
            PatternPlayBar(mode = mode, patchId = "QUICK", onPlayPauseCast = onPlayPauseCast, onRestartCast = onRestartCast)
            status?.let {
                Text(it, color = MutedText, style = MaterialTheme.typography.bodySmall)
                if (running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (running) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
                } else {
                    Button(onClick = onMeasure, modifier = Modifier.weight(1f)) { Text("Measure Check") }
                    OutlinedButton(onClick = onFineTune, modifier = Modifier.weight(1f)) { Text("20-pt Fine-tune") }
                }
            }
        }
    }
    report?.let { ReportSummaryCard(it, mode, brand) }
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Next: Colours") }
}

@Composable
private fun WhiteBalanceStepView(
    tv: TVRecord,
    title: String,
    patchId: String,
    live: LiveReading?,
    isGain: Boolean,
    controller: GuidedController,
    onNext: () -> Unit
) {
    LaunchedEffect(patchId) { controller.startLive(patchId) }
    DisposableEffect(patchId) { onDispose { controller.stopLive() } }

    val mode by controller.mode.collectAsState()
    Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = Color.White)
            PatternPlayBar(
                mode = mode,
                patchId = patchId,
                onPlayPauseCast = controller::sendMediaPlayPause,
                onRestartCast = controller::sendMediaRestart
            )
            Text("Menu: ${tv.brand.whiteBalancePath}", color = MutedText, style = MaterialTheme.typography.bodySmall)
            LiveGreyCard(live)
            if (tv.isDemo) {
                DemoWhiteBalanceControls(isGain = isGain, onNudge = controller::applyDemoNudge)
            }
            Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Done — Next Step") }
        }
    }
}

@Composable
private fun ColoursStepView(
    tv: TVRecord,
    mode: SignalMode,
    doneColours: List<String>,
    selectedColour: String,
    live: LiveReading?,
    controller: GuidedController,
    onNext: () -> Unit
) {
    LaunchedEffect(selectedColour) { controller.startLive(selectedColour) }
    DisposableEffect(Unit) { onDispose { controller.stopLive() } }

    Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Colours (${tv.colourMenu.label})", fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("Menu: ${tv.brand.colourMenuPath}", color = MutedText, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                for (c in Patterns.menuOrder) {
                    val done = c in doneColours
                    FilterChip(
                        selected = c == selectedColour,
                        onClick = { controller.selectColour(c) },
                        label = { Text(if (done) "$c ✓" else c) }
                    )
                }
            }
            PatternPlayBar(
                mode = mode,
                patchId = selectedColour,
                onPlayPauseCast = controller::sendMediaPlayPause,
                onRestartCast = controller::sendMediaRestart
            )
            LiveColourCard(live, tv.brand, tv.colourMenu)
            OutlinedButton(onClick = { controller.markColourDone(selectedColour) }, modifier = Modifier.fillMaxWidth()) {
                Text("Mark $selectedColour Done")
            }
            Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Next: After Check") }
        }
    }
}

@Composable
private fun FineTuneStepView(
    tv: TVRecord,
    finePids: List<String>,
    selectedPid: String,
    live: LiveReading?,
    controller: GuidedController,
    onBackToCheck: () -> Unit
) {
    LaunchedEffect(selectedPid) { controller.startLive(selectedPid) }
    DisposableEffect(Unit) { onDispose { controller.stopLive() } }

    val mode by controller.mode.collectAsState()
    Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Multipoint Fine-tune", fontWeight = FontWeight.SemiBold, color = Color.White)
            PatternPlayBar(
                mode = mode,
                patchId = selectedPid,
                onPlayPauseCast = controller::sendMediaPlayPause,
                onRestartCast = controller::sendMediaRestart
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                for (pid in finePids) {
                    FilterChip(selected = pid == selectedPid, onClick = { controller.selectFinePid(pid) }, label = { Text(pid) })
                }
            }
            LiveGreyCard(live)
            OutlinedButton(onClick = onBackToCheck, modifier = Modifier.fillMaxWidth()) { Text("Back to Check") }
        }
    }
}

@Composable
private fun LiveGreyCard(live: LiveReading?) {
    if (live == null) {
        Text("Waiting for readings…", color = MutedText, style = MaterialTheme.typography.bodySmall)
        return
    }
    live.mismatch?.let {
        Text(it, color = RedWarn, style = MaterialTheme.typography.bodySmall)
    }
    val qr = (live.qR ?: 0.0) * 100.0
    val qb = (live.qB ?: 0.0) * 100.0
    val de = live.de ?: 0.0
    Text(
        String.format(Locale.US, "dE %.2f • R %+.1f%% • B %+.1f%% • %d/%d", de, qr, qb, live.averaged, live.need),
        color = if (live.ok) GreenOk else AccentYellow,
        fontFamily = FontFamily.Monospace,
        fontSize = 13.sp
    )
    val hint = buildString {
        if (abs(qr) > 1.2) append(if (qr > 0) "Lower Red. " else "Raise Red. ")
        if (abs(qb) > 1.2) append(if (qb > 0) "Lower Blue." else "Raise Blue.")
        if (isEmpty()) append("On target!")
    }
    Text(hint, color = Color.White, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun LiveColourCard(live: LiveReading?, brand: Brand, menu: ColourMenu) {
    if (live == null) {
        Text("Waiting for readings…", color = MutedText, style = MaterialTheme.typography.bodySmall)
        return
    }
    live.mismatch?.let {
        Text(it, color = RedWarn, style = MaterialTheme.typography.bodySmall)
    }
    val deStr = live.de?.let { String.format(Locale.US, "dE %.2f", it) } ?: "dE --"
    val hueStr = live.hue?.let { String.format(Locale.US, "Hue %+.1f°", it) } ?: ""
    val satStr = live.sat?.let { String.format(Locale.US, "Sat %+.1f%%", it) } ?: ""
    val lumStr = live.lum?.let { String.format(Locale.US, "Lum %+.1f%%", it) } ?: ""
    Text("$deStr • $hueStr • $satStr • $lumStr", color = if (live.ok) GreenOk else AccentYellow, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    if (menu == ColourMenu.rgbSliders) {
        live.rgbHint?.let { h ->
            Text(
                String.format(Locale.US, "Sliders: R %+.0f%%  G %+.0f%%  B %+.0f%%", h.x * 100, h.y * 100, h.z * 100),
                color = Color.White,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
        }
    } else {
        val names = brand.cmsNames
        Text("Adjust ${names.hue}, ${names.saturation}, ${names.brightness} toward 0.", color = MutedText, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DemoWhiteBalanceControls(isGain: Boolean, onNudge: (String, Int) -> Unit) {
    val prefix = if (isGain) "gain" else "offset"
    Text("Demo TV Remote", color = MutedText, style = MaterialTheme.typography.labelSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (ch in listOf("R", "B")) {
            OutlinedButton(onClick = { onNudge("$prefix:$ch", -2) }) { Text("$ch -2") }
            OutlinedButton(onClick = { onNudge("$prefix:$ch", +2) }) { Text("$ch +2") }
        }
    }
}

@Composable
private fun ReportSummaryCard(report: Report, mode: SignalMode, brand: Brand) {
    val gAvg = Analysis.greyAverage(report, mode.isHDR)
    val cAvg = Analysis.colourAverage(report)
    Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Results (${mode.label})", fontWeight = FontWeight.SemiBold, color = Color.White)
            Text(
                String.format(Locale.US, "Greyscale avg dE: %.2f (%s)", gAvg, Analysis.scoreWord(gAvg)),
                color = AccentYellow,
                fontFamily = FontFamily.Monospace
            )
            Text(
                String.format(Locale.US, "Colours avg dE: %.2f (%s)", cAvg, Analysis.scoreWord(cAvg)),
                color = Color.White,
                fontFamily = FontFamily.Monospace
            )
            if (!mode.isHDR) {
                Analysis.gamma(report)?.let {
                    Text(String.format(Locale.US, "Average Gamma: %.2f (target 2.40)", it), color = MutedText, fontSize = 12.sp)
                }
            } else {
                Analysis.pqTracking(report)?.let {
                    Text(String.format(Locale.US, "PQ Tracking (<300 nits): %+.1f%%", it), color = MutedText, fontSize = 12.sp)
                }
            }
            GamutCheck.note(report, mode, brand)?.let {
                Text(it, color = RedWarn, style = MaterialTheme.typography.bodySmall)
            }
            for (w in report.warnings) {
                Text("⚠ $w", color = RedWarn, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun CameraSetupScreen(camera: CameraMeter, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by camera.running.collectAsState()
    val busy by camera.busy.collectAsState()
    val message by camera.message.collectAsState()
    val dark by camera.dark.collectAsState()
    val lastReading by camera.lastReading.collectAsState()
    val logLines by camera.logLines.collectAsState()

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var previewSurface by remember { mutableStateOf<android.view.Surface?>(null) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    LaunchedEffect(Unit) { if (!hasPermission) launcher.launch(Manifest.permission.CAMERA) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("S22 Ultra Camera Setup", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF30383A)),
            contentAlignment = Alignment.Center
        ) {
            if (hasPermission) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    previewSurface = holder.surface
                                    camera.onPreviewSurfaceAvailable(holder.surface)
                                }
                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                    previewSurface = holder.surface
                                }
                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    previewSurface = null
                                    camera.onPreviewSurfaceDestroyed()
                                }
                            })
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.10f)
                    .aspectRatio(3f / 4f)
                    .border(BorderStroke(1.5.dp, AccentYellow))
            )
        }
        Text(message, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        lastReading?.let { r ->
            Text(
                String.format(Locale.US, "RAW/s: R=%.1f G=%.1f B=%.1f | 1/%.0fs | peak=%.0f%%", r.rgb[0], r.rgb[1], r.rgb[2], 1.0 / r.duration, r.peak * 100),
                color = AccentYellow,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    if (!hasPermission) launcher.launch(Manifest.permission.CAMERA)
                    else if (running) camera.stop()
                    else scope.launch { camera.start(previewSurface) }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) { Text(if (running) "Stop Camera" else "Start Camera") }
            OutlinedButton(
                onClick = { scope.launch { camera.measureDark() } },
                enabled = running && !busy,
                modifier = Modifier.weight(1f)
            ) { Text(if (dark == null) "Measure Dark" else "Re-measure Dark") }
        }
        Button(
            onClick = { scope.launch { camera.measure() } },
            enabled = running && dark != null && !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Test Single RAW Reading") }

        if (logLines.isNotEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    for (line in logLines.takeLast(8)) {
                        Text(line, color = MutedText, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddTvDialog(onDismiss: () -> Unit, onAdd: (String, Brand, PanelType) -> Unit) {
    var name by remember { mutableStateOf("") }
    var brand by remember { mutableStateOf(Brand.lg) }
    var panel by remember { mutableStateOf(PanelType.woled) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add TV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("TV Name (e.g. Living Room)") })
                Text("Brand", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    for (b in Brand.entries) {
                        FilterChip(selected = b == brand, onClick = { brand = b }, label = { Text(b.label) })
                    }
                }
                Text("Panel Type", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    for (p in PanelType.entries) {
                        FilterChip(selected = p == panel, onClick = { panel = p }, label = { Text(p.label) })
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onAdd(name, brand, panel) }) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
