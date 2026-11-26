package com.slidebean.tvcalibrator.ui

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import com.slidebean.calibrationkit.Analysis
import com.slidebean.calibrationkit.GuidePlan
import com.slidebean.calibrationkit.Guided
import com.slidebean.calibrationkit.LiveReading
import com.slidebean.calibrationkit.Measurements
import com.slidebean.calibrationkit.Meter
import com.slidebean.calibrationkit.Patch
import com.slidebean.calibrationkit.Patterns
import com.slidebean.calibrationkit.Report
import com.slidebean.calibrationkit.ShownPatch
import com.slidebean.calibrationkit.SignalMode
import com.slidebean.calibrationkit.SimLiveMeter
import com.slidebean.calibrationkit.SimMeter
import com.slidebean.calibrationkit.SimTV
import com.slidebean.calibrationkit.Sweep
import com.slidebean.calibrationkit.SweepEvent
import com.slidebean.calibrationkit.Vec3
import com.slidebean.tvcalibrator.camera.CameraMeter
import com.slidebean.tvcalibrator.camera.CameraXYZMeter
import com.slidebean.tvcalibrator.model.Brand
import com.slidebean.tvcalibrator.model.GuideState
import com.slidebean.tvcalibrator.model.GuideStep
import com.slidebean.tvcalibrator.model.GuidedSession
import com.slidebean.tvcalibrator.model.PanelType
import com.slidebean.tvcalibrator.model.TVRecord
import com.slidebean.tvcalibrator.model.TVStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

enum class QuickKind { before, after, check }

class GuidedController(
    context: Context,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val store = TVStore(context)
    val camera = CameraMeter(context.applicationContext)

    private val _tvs = MutableStateFlow(store.loadTVs())
    val tvs: StateFlow<List<TVRecord>> = _tvs.asStateFlow()

    private val _selectedTvId = MutableStateFlow(_tvs.value.firstOrNull()?.id)
    val selectedTvId: StateFlow<String?> = _selectedTvId.asStateFlow()

    private val _mode = MutableStateFlow(SignalMode.sdr)
    val mode: StateFlow<SignalMode> = _mode.asStateFlow()

    private val _guide = MutableStateFlow(GuideState())
    val guide: StateFlow<GuideState> = _guide.asStateFlow()

    private val _live = MutableStateFlow<LiveReading?>(null)
    val live: StateFlow<LiveReading?> = _live.asStateFlow()

    private val _sweepStatus = MutableStateFlow<String?>(null)
    val sweepStatus: StateFlow<String?> = _sweepStatus.asStateFlow()

    private val _sweepRunning = MutableStateFlow(false)
    val sweepRunning: StateFlow<Boolean> = _sweepRunning.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val demoTvs = mutableMapOf<String, SimTV>()
    private val shownPatch = ShownPatch()
    private var liveJob: Job? = null
    private var sweepJob: Job? = null

    init {
        reloadGuide()
    }

    val selectedTV: TVRecord?
        get() = _tvs.value.firstOrNull { it.id == _selectedTvId.value }

    val plan: GuidePlan
        get() = GuidePlan.forHDR(_mode.value.isHDR)

    private fun demoTV(tv: TVRecord, hdr: Boolean): SimTV {
        val key = "${tv.id}:$hdr"
        return demoTvs.getOrPut(key) { SimTV(hdr = hdr, seed = 11L) }
    }

    fun selectTV(id: String) {
        stopLive()
        _selectedTvId.value = id
        reloadGuide()
    }

    fun selectMode(mode: SignalMode) {
        stopLive()
        _mode.value = mode
        reloadGuide()
    }

    fun addTV(name: String, brand: Brand, panel: PanelType) {
        val tv = TVRecord(
            name = name.trim().ifEmpty { "${brand.label} TV" },
            brand = brand,
            multipoint = brand.multipoint,
            colourMenu = brand.colourMenu,
            panel = panel,
            isDemo = false
        )
        val next = _tvs.value + tv
        _tvs.value = next
        store.saveTVs(next)
        selectTV(tv.id)
    }

    fun deleteTV(id: String) {
        val next = _tvs.value.filterNot { it.id == id }
        _tvs.value = next
        store.saveTVs(next)
        if (_selectedTvId.value == id) {
            _selectedTvId.value = next.firstOrNull()?.id
            reloadGuide()
        }
    }

    private fun reloadGuide() {
        val tv = selectedTV ?: return
        _guide.value = store.loadGuide(tv.id, _mode.value)
        _error.value = null
        _sweepStatus.value = null
    }

    private fun saveGuide(mutate: (GuideState) -> Unit) {
        val tv = selectedTV ?: return
        val st = _guide.value.deepCopy()
        mutate(st)
        _guide.value = st
        store.saveGuide(tv.id, _mode.value, st)
    }

    fun goToStep(step: GuideStep) {
        stopLive()
        _error.value = null
        saveGuide { it.progress.step = step }
    }

    fun markStepDone(step: GuideStep, advance: Boolean = true) {
        saveGuide { st ->
            if (step !in st.progress.done) st.progress.done.add(step)
            if (advance) {
                step.next?.let { st.progress.step = it }
            }
        }
    }

    fun selectColour(id: String) {
        saveGuide { it.progress.colour = id }
        startLive(id)
    }

    fun markColourDone(id: String) {
        saveGuide { st ->
            if (id !in st.progress.colours) st.progress.colours.add(id)
        }
    }

    fun selectFinePid(pid: String) {
        saveGuide { it.progress.finePid = pid }
        startLive(pid)
    }

    fun resetProgress() {
        stopLive()
        val tv = selectedTV ?: return
        val fresh = GuideState()
        _guide.value = fresh
        store.saveGuide(tv.id, _mode.value, fresh)
    }

    private fun makeMeter(tv: TVRecord, live: Boolean, seqIds: List<String>? = null): Meter? {
        val hdr = _mode.value.isHDR
        if (tv.isDemo) {
            val dtv = demoTV(tv, hdr)
            return if (live) {
                SimLiveMeter(dtv, shownPatch)
            } else {
                val seq = Patterns.quickSequence(hdr, seqIds)
                SimMeter(dtv, seq, playAt = 1.0, realTime = 0.08, seed = 1L)
            }
        }
        if (!camera.ready) {
            _error.value = "Set up the camera and measure the darkness first."
            return null
        }
        val profile = camera.buildApproximateProfile() ?: run {
            _error.value = "Couldn't read Camera2 color transform."
            return null
        }
        return CameraXYZMeter(
            camera = camera,
            profile = profile,
            checkSettings = false,
            panel = tv.panel.profileKey
        )
    }

    fun startLive(patchId: String) {
        stopLive()
        val tv = selectedTV ?: return
        val hdr = _mode.value.isHDR
        val patch: Patch = Patterns.patch(hdr, patchId) ?: return
        shownPatch.patch = patch
        val meter = makeMeter(tv, live = true) ?: return
        _error.value = null

        liveJob = scope.launch {
            val readings = mutableListOf<Vec3>()
            while (isActive) {
                try {
                    val r = meter.read()
                    val xyz = r.xyz
                    if (xyz != null) {
                        readings.add(xyz)
                        if (readings.size > 20) readings.removeAt(0)
                        val st = _guide.value
                        _live.value = Guided.evaluate(
                            patch = patch,
                            readings = readings,
                            hdr = hdr,
                            whiteY = st.referenceWhiteY,
                            basis = st.referenceBasis
                        )
                    }
                } catch (e: Exception) {
                    _error.value = e.message ?: "Camera error"
                    delay(500L)
                }
            }
        }
    }

    fun stopLive() {
        liveJob?.cancel()
        liveJob = null
        _live.value = null
    }

    fun runQuick(kind: QuickKind) {
        if (_sweepRunning.value) return
        val tv = selectedTV ?: return
        val hdr = _mode.value.isHDR
        val ids = when (kind) {
            QuickKind.before, QuickKind.after -> plan.quickWithColours
            QuickKind.check -> plan.check
        }
        val seq = Patterns.quickSequence(hdr, ids)
        val meter = makeMeter(tv, live = false, seqIds = ids) ?: return

        stopLive()
        _error.value = null
        _sweepRunning.value = true
        _sweepStatus.value = "Waiting for sync flashes…"

        sweepJob = scope.launch {
            try {
                val meas = Sweep.sweep(meter, seq) { ev ->
                    _sweepStatus.value = when (ev) {
                        SweepEvent.Waiting -> "Waiting for sync flashes (play Quick check from start)…"
                        is SweepEvent.Reading -> ev.y?.let {
                            String.format(Locale.US, "Reading… (%.1f cd/m²)", it)
                        } ?: "Reading…"
                        SweepEvent.Synced -> "Synced! Measuring patches…"
                        is SweepEvent.PatchStart -> "Measuring ${ev.name} (${ev.index + 1}/${seq.patches.size})…"
                        is SweepEvent.PatchDone -> "Measured ${ev.name}"
                    }
                }
                saveGuide { st ->
                    when (kind) {
                        QuickKind.before -> {
                            val sess = st.sessions.lastOrNull()?.takeIf { it.finishedMs == null }
                                ?: GuidedSession().also { st.sessions.add(it) }
                            sess.before = meas
                            if (GuideStep.before !in st.progress.done) st.progress.done.add(GuideStep.before)
                        }
                        QuickKind.after -> {
                            val sess = st.sessions.lastOrNull()
                                ?: GuidedSession().also { st.sessions.add(it) }
                            sess.after = meas
                            sess.finishedMs = System.currentTimeMillis()
                            if (GuideStep.after !in st.progress.done) st.progress.done.add(GuideStep.after)
                        }
                        QuickKind.check -> {
                            st.check = meas
                            if (GuideStep.check !in st.progress.done) st.progress.done.add(GuideStep.check)
                        }
                    }
                }
                _sweepStatus.value = "Measurement complete."
            } catch (e: Exception) {
                _error.value = e.message ?: "Sweep cancelled or failed."
                _sweepStatus.value = null
            } finally {
                _sweepRunning.value = false
            }
        }
    }

    fun cancelSweep() {
        sweepJob?.cancel()
        sweepJob = null
        _sweepRunning.value = false
        _sweepStatus.value = null
    }

    fun sendMediaPlayPause() {
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }

    fun sendMediaRestart() {
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    fun applyDemoNudge(key: String, delta: Int) {
        val tv = selectedTV ?: return
        if (!tv.isDemo) return
        demoTV(tv, _mode.value.isHDR).apply(mapOf(key to delta))
    }

    fun latestReport(kind: QuickKind): Report? {
        val st = _guide.value
        val meas: Measurements = when (kind) {
            QuickKind.before -> st.sessions.lastOrNull()?.before
            QuickKind.after -> st.sessions.lastOrNull()?.after
            QuickKind.check -> st.check
        } ?: return null
        return Analysis.analyse(meas, _mode.value.isHDR)
    }
}
