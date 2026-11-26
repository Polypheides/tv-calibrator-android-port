package com.slidebean.tvcalibrator.model

import android.content.Context
import com.slidebean.calibrationkit.Measurements
import com.slidebean.calibrationkit.SignalMode
import com.slidebean.calibrationkit.Vec3
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class TVRecord(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var brand: Brand = Brand.other,
    var multipoint: Multipoint = Multipoint.twenty,
    var colourMenu: ColourMenu = ColourMenu.hsl,
    var multipointKnown: Boolean = true,
    var colourMenuKnown: Boolean = true,
    var panel: PanelType = PanelType.unknown,
    var isDemo: Boolean = false,
    var createdMs: Long = System.currentTimeMillis()
)

@Serializable
enum class GuideStep(val label: String) {
    setup("Set up"),
    before("Before"),
    bright("Bright end"),
    dark("Dark end"),
    check("Check"),
    colours("Colours"),
    after("After"),
    fine("Fine-tune");

    val next: GuideStep?
        get() {
            val i = stepper.indexOf(this)
            return if (i >= 0 && i + 1 < stepper.size) stepper[i + 1] else null
        }

    val previous: GuideStep?
        get() {
            val i = stepper.indexOf(this)
            return if (i > 0) stepper[i - 1] else null
        }

    companion object {
        val stepper = listOf(setup, before, bright, dark, check, colours, after)
    }
}

@Serializable
data class GuideProgress(
    var step: GuideStep = GuideStep.setup,
    var done: MutableList<GuideStep> = mutableListOf(),
    var colours: MutableList<String> = mutableListOf(),
    var limits: MutableList<String> = mutableListOf(),
    var colour: String? = null,
    var finePid: String? = null
) {
    fun deepCopy(): GuideProgress = copy(
        done = done.toMutableList(),
        colours = colours.toMutableList(),
        limits = limits.toMutableList()
    )
}

@Serializable
data class GuidedSession(
    var startedMs: Long = System.currentTimeMillis(),
    var before: Measurements? = null,
    var after: Measurements? = null,
    var finishedMs: Long? = null
)

@Serializable
data class FinderData(
    var base: Measurements? = null,
    var nudged: Measurements? = null,
    var overrides: MutableMap<String, Int> = mutableMapOf()
)

@Serializable
data class GuideState(
    var sessions: MutableList<GuidedSession> = mutableListOf(),
    var check: Measurements? = null,
    var finder: FinderData = FinderData(),
    var progress: GuideProgress = GuideProgress()
) {
    fun deepCopy(): GuideState = copy(
        sessions = sessions.map { it.copy() }.toMutableList(),
        finder = finder.copy(overrides = finder.overrides.toMutableMap()),
        progress = progress.deepCopy()
    )
    val referenceWhiteY: Double?
        get() = sessions.asReversed()
            .flatMap { listOfNotNull(it.after, it.before) }
            .firstNotNullOfOrNull { it["W0"]?.y }

    val referenceBasis: List<Vec3>?
        get() = sessions.asReversed()
            .flatMap { listOfNotNull(it.after, it.before) }
            .map { m -> listOfNotNull(m["RED"], m["GREEN"], m["BLUE"]) }
            .firstOrNull { it.size == 3 }
}

class TVStore(context: Context) {
    private val root = File(context.filesDir, "TVs").apply { mkdirs() }
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private fun tvsFile(): File = File(root, "tvs.json")
    private fun guideFile(tvId: String, mode: SignalMode): File =
        File(File(root, tvId).apply { mkdirs() }, "guide_${mode.name}.json")

    fun loadTVs(): List<TVRecord> {
        val f = tvsFile()
        if (!f.exists()) {
            val demo = TVRecord(
                id = "demo-tv",
                name = "Demo TV (Simulated)",
                brand = Brand.lg,
                multipoint = Multipoint.twenty,
                colourMenu = ColourMenu.hsl,
                panel = PanelType.woled,
                isDemo = true
            )
            saveTVs(listOf(demo))
            return listOf(demo)
        }
        return try {
            json.decodeFromString<List<TVRecord>>(f.readText())
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveTVs(tvs: List<TVRecord>) {
        tvsFile().writeText(json.encodeToString(tvs))
    }

    fun loadGuide(tvId: String, mode: SignalMode): GuideState {
        val f = guideFile(tvId, mode)
        if (!f.exists()) return GuideState()
        return try {
            json.decodeFromString<GuideState>(f.readText())
        } catch (_: Exception) {
            GuideState()
        }
    }

    fun saveGuide(tvId: String, mode: SignalMode, state: GuideState) {
        guideFile(tvId, mode).writeText(json.encodeToString(state))
    }
}
