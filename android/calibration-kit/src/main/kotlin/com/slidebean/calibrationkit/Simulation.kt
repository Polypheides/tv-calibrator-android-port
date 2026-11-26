package com.slidebean.calibrationkit

import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

class SeededRandom(seed: Long) {
    private var state: ULong = seed.toULong() + 0x9E37_79B9_7F4A_7C15uL

    fun next(): ULong {
        state += 0x9E37_79B9_7F4A_7C15uL
        var z = state
        z = (z xor (z shr 30)) * 0xBF58_476D_1CE4_E5B9uL
        z = (z xor (z shr 27)) * 0x94D0_49BB_1331_11EBuL
        return z xor (z shr 31)
    }

    fun unit(): Double = (next() shr 11).toDouble() / (1L shl 53).toDouble()
    fun uniform(a: Double, b: Double): Double = a + (b - a) * unit()
    fun gauss(mu: Double, sigma: Double): Double {
        val u1 = max(unit(), 1e-12)
        val u2 = unit()
        return mu + sigma * sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }
}

class SimTV(
    val hdr: Boolean,
    state: State? = null,
    seed: Long = 7L
) {
    @Serializable
    data class State(
        var peak: Double,
        var gainErr: List<Double>,
        var offErr: List<Double>,
        var gamma: List<Double>,
        var colErr: Map<String, List<Double>>,
        val ctrl: MutableMap<String, Double> = mutableMapOf(),
        var p20Shift: Double = 0.0
    )

    val s: State
    private val kTrue = 0.0075
    private val gainStep = listOf(0.0045, 0.0040, 0.0055)
    private val offStep = listOf(0.0030, 0.0035, 0.0110)
    private val p20Step = listOf(0.0070, 0.0050, 0.0040)
    private val hslStep = mapOf("hue" to 1.2, "sat" to 0.9, "lum" to 1.1)

    init {
        if (state != null) {
            s = state
        } else {
            val rnd = SeededRandom(seed)
            val col = linkedMapOf<String, List<Double>>()
            for ((n, _) in Patterns.colours) {
                col[n] = listOf(rnd.uniform(-0.06, 0.06), rnd.uniform(-0.06, 0.06), rnd.uniform(-0.06, 0.06))
            }
            s = State(
                peak = if (hdr) 700.0 else 160.0,
                gainErr = listOf(rnd.uniform(-0.06, 0.0), rnd.uniform(-0.02, 0.0), rnd.uniform(-0.06, 0.0)),
                offErr = listOf(rnd.uniform(-0.03, 0.03), rnd.uniform(-0.03, 0.03), rnd.uniform(-0.03, 0.03)),
                gamma = listOf(2.4 + rnd.uniform(-0.12, 0.12), 2.4 + rnd.uniform(-0.12, 0.12), 2.4 + rnd.uniform(-0.12, 0.12)),
                colErr = col
            )
        }
    }

    fun apply(changes: Map<String, Int>) {
        for ((k, v) in changes) {
            s.ctrl[k] = clamp((s.ctrl[k] ?: 0.0) + v.toDouble(), -50.0, 50.0)
        }
    }

    private fun limit(): Double {
        val m = (0 until 3).maxOf { chanRaw(it, 1.0, null) }
        return if (m > 1.0) 1.0 / m else 1.0
    }

    private fun chan(c: Int, level: Double, keyLevel: Double? = null): Double =
        chanRaw(c, level, keyLevel) * limit()

    private fun chanRaw(c: Int, level: Double, keyLevel: Double?): Double {
        val ch = listOf("R", "G", "B")[c]
        val kl = keyLevel ?: level
        val g = s.ctrl["gain:$ch"] ?: 0.0
        val o = s.ctrl["offset:$ch"] ?: 0.0
        var p = 0.0
        val prefix = "p20:$ch:"
        for ((key, v) in s.ctrl) {
            if (!key.startsWith(prefix)) continue
            val lvInt = key.removePrefix(prefix).toDoubleOrNull() ?: continue
            val lv = lvInt / 100.0
            p += v * max(0.0, 1.0 - kotlin.math.abs(kl - (lv + s.p20Shift)) / 0.09)
        }
        val base = level.pow(s.gamma[c])
        var value = base * (1.0 + s.gainErr[c] + g * gainStep[c]) * (1.0 + p * p20Step[c])
        value += (s.offErr[c] + o * offStep[c]) * 0.02 * (1.0 - level).pow(2) * (1.0 - kotlin.math.exp(-30.0 * level))
        return max(value, 0.0)
    }

    fun render(patch: Patch): Vec3 {
        val peak = s.peak
        if (patch.kind == PatchKind.white || patch.kind == PatchKind.grey) {
            val rgb = DoubleArray(3)
            val nits = patch.nits?.x
            if (hdr && nits != null) {
                val lvl = if (nits < peak) (nits / peak).pow(1.0 / 2.4) else 1.0
                for (c in 0 until 3) rgb[c] = kotlin.math.min(chan(c, kotlin.math.min(lvl, 1.0), patch.level), 1.02) * peak
            } else {
                for (c in 0 until 3) rgb[c] = chan(c, patch.level ?: 0.0) * peak
            }
            return ColourMath.matvec(ColourMath.m709, Vec3(rgb[0], rgb[1], rgb[2]))
        }
        val name = patch.id
        val target = patch.rgb ?: Vec3.ZERO
        val lvl = if (hdr) (100.0 / peak).pow(1.0 / 2.4) else 0.75
        val mix = DoubleArray(3)
        val chs = listOf("R", "G", "B")
        for (j in 0 until 3) {
            val cms = (s.ctrl["cms:$name:${chs[j]}"] ?: 0.0) * kTrue
            mix[j] = max(0.0, target[j] + (s.colErr[name]?.get(j) ?: 0.0) + cms) * chan(j, lvl) * peak
        }
        val native = if (hdr) {
            ColourMath.Gamut.p3.primaries
        } else {
            listOf(Point2(0.655, 0.325), Point2(0.290, 0.615), Point2(0.150, 0.058))
        }
        var xyz = ColourMath.matvec(ColourMath.rgbToXYZMatrix(native), Vec3(mix[0], mix[1], mix[2]))
        val h = s.ctrl["hsl:$name:hue"] ?: 0.0
        val sa = s.ctrl["hsl:$name:sat"] ?: 0.0
        val lu = s.ctrl["hsl:$name:lum"] ?: 0.0
        if (h != 0.0 || sa != 0.0 || lu != 0.0) {
            val xy = ColourMath.xyzToXY(xyz)
            val w = ColourMath.d65
            val ang = h * (hslStep["hue"] ?: 1.0) * PI / 180.0
            val scale = 1.0 + sa * (hslStep["sat"] ?: 1.0) / 100.0
            val dx = (xy.x - w.x) * scale
            val dy = (xy.y - w.y) * scale
            val nx = w.x + dx * cos(ang) - dy * kotlin.math.sin(ang)
            val ny = w.y + dx * kotlin.math.sin(ang) + dy * cos(ang)
            xyz = ColourMath.xyYToXYZ(Point2(nx, ny), xyz.y * (1.0 + lu * (hslStep["lum"] ?: 1.0) / 100.0))
        }
        return xyz
    }

    fun renderSync(value: Double): Vec3 {
        val lvl = if (hdr) (value / s.peak).pow(1.0 / 2.4) else value
        val rgb = Vec3(chan(0, lvl) * s.peak, chan(1, lvl) * s.peak, chan(2, lvl) * s.peak)
        return ColourMath.matvec(ColourMath.m709, rgb)
    }
}

class SimMeter(
    private val tv: SimTV,
    private val seq: PatternSequence,
    private val playAt: Double = 3.0,
    private val realTime: Double = 0.0,
    seed: Long = 1L
) : Meter {
    private var t = 0.0
    private val rnd = SeededRandom(seed)

    override val integration: Double = 0.25
    override fun now(): Double = t

    override suspend fun sleep(seconds: Double) {
        if (seconds > 0.0) {
            t += seconds
            if (realTime > 0.0) MeterClock.sleep(seconds * realTime) else yield()
        }
    }

    private sealed interface Showing {
        data object Nothing : Showing
        data class Sync(val level: Double) : Showing
        data class PatchItem(val patch: Patch) : Showing
    }

    private fun showing(time: Double): Showing {
        var v = time - playAt
        if (v < Patterns.LEAD) return Showing.Nothing
        v -= Patterns.LEAD
        if (v < 3.0 * Patterns.SYNC_HOLD) {
            val which = (v / Patterns.SYNC_HOLD).toInt()
            return Showing.Sync(if (which == 1) seq.syncHigh else seq.syncLow)
        }
        v -= 3.0 * Patterns.SYNC_HOLD
        for ((p, off) in seq.patches.zip(seq.offsets)) {
            if (off <= v && v < off + p.hold) return Showing.PatchItem(p)
        }
        return Showing.Nothing
    }

    private fun render(s: Showing): Vec3 = when (s) {
        Showing.Nothing -> Vec3(0.03, 0.03, 0.035)
        is Showing.Sync -> tv.renderSync(s.level)
        is Showing.PatchItem -> tv.render(s.patch)
    }

    override suspend fun read(): MeterReading {
        val t0 = t
        val y = render(showing(t0 + 0.3)).y
        val dur = 0.9 + 0.25 * rnd.unit() + (if (y < 5.0) 1.6 / max(y, 0.05).pow(0.5) else 0.0)
        t += dur
        if (realTime > 0.0) MeterClock.sleep(dur * realTime) else yield()
        val win = 0.5
        var sum = Vec3.ZERO
        for (k in 0 until 5) {
            sum += render(showing(t - win + win * (k + 0.5) / 5.0))
        }
        val common = 1.0 + rnd.gauss(0.0, 0.003)
        val xyz = (sum / 5.0) * common * (1.0 + rnd.gauss(0.0, 0.0006))
        return MeterReading(start = t0, end = t, xyz = xyz)
    }
}

class ShownPatch {
    @Volatile
    var patch: Patch? = null
}

class SimLiveMeter(
    private val tv: SimTV,
    private val shown: ShownPatch
) : Meter {
    private val rnd = SeededRandom(99L)
    override val integration: Double = 0.1
    override fun now(): Double = MeterClock.now()
    override suspend fun sleep(seconds: Double) = MeterClock.sleep(seconds)

    override suspend fun read(): MeterReading {
        val t0 = now()
        val p = shown.patch
        var xyz = p?.let { tv.render(it) } ?: Vec3(0.03, 0.03, 0.035)
        xyz *= 1.0 + rnd.gauss(0.0, 0.002)
        xyz = Vec3(
            xyz.x * (1.0 + rnd.gauss(0.0, 0.0015)),
            xyz.y,
            xyz.z * (1.0 + rnd.gauss(0.0, 0.0015))
        )
        delay(if (xyz.y > 5.0) 350L else 800L)
        return MeterReading(start = t0, end = now(), xyz = xyz)
    }
}
