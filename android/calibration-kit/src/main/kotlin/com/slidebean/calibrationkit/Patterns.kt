package com.slidebean.calibrationkit

import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
enum class SignalMode {
    sdr, hdr10, hdr10p, dv;

    val id: String get() = name
    val isHDR: Boolean get() = this != sdr

    val label: String
        get() = when (this) {
            sdr -> "SDR"
            hdr10 -> "HDR10"
            hdr10p -> "HDR10+"
            dv -> "Dolby Vision"
        }

    val badge: String
        get() = when (this) {
            sdr -> "SDR"
            hdr10 -> "HDR"
            hdr10p -> "HDR10+"
            dv -> "Dolby Vision"
        }

    val packPrefix: String
        get() = when (this) {
            sdr -> "SDR"
            hdr10 -> "HDR10"
            hdr10p -> "HDR10+"
            dv -> "DV"
        }

    val packFolder: String
        get() = when (this) {
            sdr -> "SDR"
            hdr10 -> "HDR10"
            hdr10p -> "HDR10+"
            dv -> "Dolby Vision"
        }
}

@Serializable
enum class PatchKind {
    white, grey, colour
}

@Serializable
data class Patch(
    val id: String,
    val kind: PatchKind,
    val level: Double?,
    val name: String,
    val signal: Vec3? = null,
    val nits: Vec3? = null,
    val rgb: Vec3? = null,
    val hold: Double = Patterns.HOLD
) {
    val percent: Double get() = (level ?: 0.0) * 100.0
}

data class PatternSequence(
    val hdr: Boolean,
    val syncLow: Double,
    val syncHigh: Double,
    val patches: List<Patch>
) {
    val offsets: List<Double>
        get() {
            val out = ArrayList<Double>(patches.size)
            var t = 0.0
            for (p in patches) {
                out.add(t)
                t += p.hold
            }
            return out
        }

    fun keeping(ids: List<String>): PatternSequence =
        copy(patches = patches.filter { it.id in ids })
}

data class ColourTarget(val xy: Point2, val yRel: Double)

object Patterns {
    const val LEAD = 10.0
    const val SYNC_HOLD = 6.0
    const val HOLD = 7.0
    const val HDR_COLOUR_HOLD = 12.0
    const val FINDER_HOLD = 5.0

    val colours: List<Pair<String, Vec3>> = listOf(
        "RED" to Vec3(1.0, 0.0, 0.0),
        "GREEN" to Vec3(0.0, 1.0, 0.0),
        "BLUE" to Vec3(0.0, 0.0, 1.0),
        "CYAN" to Vec3(0.0, 1.0, 1.0),
        "MAGENTA" to Vec3(1.0, 0.0, 1.0),
        "YELLOW" to Vec3(1.0, 1.0, 0.0)
    )
    val colourIDs = listOf("RED", "GREEN", "BLUE", "CYAN", "MAGENTA", "YELLOW")
    val hueOrder = listOf("RED", "YELLOW", "GREEN", "CYAN", "BLUE", "MAGENTA")
    val menuOrder = listOf("RED", "GREEN", "BLUE", "YELLOW", "CYAN", "MAGENTA")

    private fun f0(x: Double): String = String.format(Locale.US, "%.0f", x)

    private fun fmtCompact(x: Double): String =
        if (x == x.toLong().toDouble()) x.toLong().toString() else x.toString()

    fun sequence(hdr: Boolean): PatternSequence {
        val pats = mutableListOf<Patch>()
        if (!hdr) {
            pats.add(Patch(id = "W0", kind = PatchKind.white, level = 1.0, name = "100% WHITE", signal = Vec3(1.0, 1.0, 1.0)))
            for (p in 5..100 step 5) {
                val l = p / 100.0
                pats.add(Patch(id = "G$p", kind = PatchKind.grey, level = l, name = "$p% GREY", signal = Vec3(l, l, l)))
            }
            for ((n, c) in colours) {
                pats.add(Patch(id = n, kind = PatchKind.colour, level = 0.75, name = "$n 75%", signal = c * 0.75, rgb = c))
            }
            pats.add(Patch(id = "W1", kind = PatchKind.white, level = 1.0, name = "100% WHITE (drift check)", signal = Vec3(1.0, 1.0, 1.0)))
            return PatternSequence(hdr = false, syncLow = 0.30, syncHigh = 1.0, patches = pats)
        }
        pats.add(Patch(id = "W0", kind = PatchKind.white, level = ColourMath.pqEncode(100.0), name = "100 nit WHITE", nits = Vec3(100.0, 100.0, 100.0)))
        for (p in 25..75 step 5) {
            val n = ColourMath.pqDecode(p / 100.0)
            pats.add(Patch(id = "G$p", kind = PatchKind.grey, level = p / 100.0, name = "PQ $p% GREY (${f0(n)} nits)", nits = Vec3(n, n, n)))
        }
        for ((n, c) in colours) {
            pats.add(Patch(id = n, kind = PatchKind.colour, level = null, name = "P3 $n", nits = c * 100.0, rgb = c, hold = HDR_COLOUR_HOLD))
        }
        pats.add(Patch(id = "W1", kind = PatchKind.white, level = ColourMath.pqEncode(100.0), name = "100 nit WHITE (drift check)", nits = Vec3(100.0, 100.0, 100.0)))
        return PatternSequence(hdr = true, syncLow = 25.0, syncHigh = 200.0, patches = pats)
    }

    fun patch(hdr: Boolean, id: String): Patch? = sequence(hdr).patches.firstOrNull { it.id == id }

    fun videoLength(hdr: Boolean): Int =
        (LEAD + 3 * SYNC_HOLD).toInt() + sequence(hdr).patches.sumOf { it.hold }.toInt()

    fun finderSequence(hdr: Boolean): PatternSequence {
        val base = sequence(hdr)
        val pats = mutableListOf(
            if (hdr) {
                Patch(id = "FW", kind = PatchKind.white, level = ColourMath.pqEncode(100.0), name = "WHITE", nits = Vec3(100.0, 100.0, 100.0), hold = FINDER_HOLD)
            } else {
                Patch(id = "FW", kind = PatchKind.white, level = 1.0, name = "WHITE", signal = Vec3(1.0, 1.0, 1.0), hold = FINDER_HOLD)
            }
        )
        if (!hdr) {
            for (p in 10..100 step 5) {
                val l = p / 100.0
                pats.add(Patch(id = "F$p", kind = PatchKind.grey, level = l, name = "$p% GREY", signal = Vec3(l, l, l), hold = FINDER_HOLD))
            }
        } else {
            for (i in 0 until 25) {
                val pq = 20.0 + 2.5 * i
                val n = ColourMath.pqDecode(pq / 100.0)
                pats.add(
                    Patch(
                        id = "F${(pq * 10).toInt()}",
                        kind = PatchKind.grey,
                        level = pq / 100.0,
                        name = "PQ ${fmtCompact(pq)}% GREY (${f0(n)} nits)",
                        nits = Vec3(n, n, n),
                        hold = FINDER_HOLD
                    )
                )
            }
        }
        return base.copy(patches = pats)
    }

    fun quickIDs(hdr: Boolean): List<String> =
        if (hdr) {
            listOf("W0", "G30", "G40", "G50", "G60", "G70", "RED", "GREEN", "BLUE", "CYAN", "MAGENTA", "YELLOW")
        } else {
            listOf("W0", "G20", "G40", "G60", "G80", "G100", "RED", "GREEN", "BLUE", "CYAN", "MAGENTA", "YELLOW")
        }

    fun quickSequence(hdr: Boolean, ids: List<String>? = null): PatternSequence =
        sequence(hdr).keeping(ids ?: quickIDs(hdr))

    fun packFiles(hdr: Boolean): List<Pair<String, String>> =
        if (!hdr) {
            listOf(
                "QUICK" to "00 - Quick check (play from the start)",
                "W0" to "01 - White (bright end)",
                "G30" to "02 - Grey 30 (dark end)",
                "G50" to "03 - Grey 50 (middle)",
                "G20" to "04 - Grey 20",
                "G40" to "05 - Grey 40",
                "G60" to "06 - Grey 60",
                "G80" to "07 - Grey 80",
                "RED" to "08 - Red",
                "GREEN" to "09 - Green",
                "BLUE" to "10 - Blue",
                "CYAN" to "11 - Cyan",
                "MAGENTA" to "12 - Magenta",
                "YELLOW" to "13 - Yellow"
            )
        } else {
            listOf(
                "QUICK" to "00 - Quick check (play from the start)",
                "G65" to "01 - Grey 65 (bright end)",
                "G35" to "02 - Grey 35 (dark end)",
                "G50" to "03 - Grey 50 (middle)",
                "G40" to "04 - Grey 40",
                "G60" to "05 - Grey 60",
                "G70" to "06 - Grey 70",
                "RED" to "07 - Red",
                "GREEN" to "08 - Green",
                "BLUE" to "09 - Blue",
                "CYAN" to "10 - Cyan",
                "MAGENTA" to "11 - Magenta",
                "YELLOW" to "12 - Yellow"
            )
        }

    fun packFile(mode: SignalMode, id: String): String? =
        packFiles(mode.isHDR).firstOrNull { it.first == id }?.let { "${mode.packPrefix} ${it.second}" }

    fun finderFile(mode: SignalMode): String = "${mode.packPrefix} 00b - Point finder (play from the start)"

    fun autoFile(hdr: Boolean): String = if (hdr) "tvcal_auto_HDR" else "tvcal_auto_SDR"

    fun colourTargets(hdr: Boolean): Map<String, ColourTarget> {
        val m = ColourMath.rgbToXYZMatrix((if (hdr) ColourMath.Gamut.p3 else ColourMath.Gamut.rec709).primaries)
        val out = LinkedHashMap<String, ColourTarget>()
        for ((n, c) in colours) {
            val v = ColourMath.matvec(m, c)
            out[n] = ColourTarget(ColourMath.xyzToXY(v), v.y)
        }
        return out
    }
}
