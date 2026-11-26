package com.slidebean.calibrationkit

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

@Serializable
data class GreyResult(
    val id: String,
    val level: Double,
    val name: String,
    val xyz: Vec3,
    val Y: Double,
    val targetY: Double,
    val bal: Vec3,
    val rgb: Vec3,
    val de: Double,
    val clipped: Boolean
) {
    val redVsGreen: Double get() = if (bal.y > 0.0) bal.x / bal.y - 1.0 else 0.0
    val blueVsGreen: Double get() = if (bal.y > 0.0) bal.z / bal.y - 1.0 else 0.0
}

@Serializable
data class ColourResult(
    val name: String,
    val xyz: Vec3,
    val target: Vec3,
    val xy: Point2,
    val txy: Point2,
    val sat: Double,
    val hue: Double,
    val lum: Double,
    val de: Double
) {
    val id: String get() = name
    fun value(axis: HSLAxis): Double = when (axis) {
        HSLAxis.hue -> hue
        HSLAxis.sat -> sat
        HSLAxis.lum -> lum
    }
}

@Serializable
enum class HSLAxis { hue, sat, lum }

@Serializable
data class Report(
    val greys: MutableList<GreyResult> = mutableListOf(),
    val colours: MutableList<ColourResult> = mutableListOf(),
    var white: Vec3? = null,
    val warnings: MutableList<String> = mutableListOf(),
    var drift: Double? = null,
    var peak: Double? = null
)

object Analysis {
    fun colourLevel(hdr: Boolean): Double = if (hdr) 1.0 else 0.75.pow(2.4)

    fun analyse(meas: Measurements, hdr: Boolean): Report {
        val seq = Patterns.sequence(hdr)
        val rep = Report()
        val W = meas["W0"] ?: run {
            rep.warnings.add("No 100% white reading - can't analyse this round.")
            return rep
        }
        rep.white = W
        val yw = W.y
        meas["W1"]?.let { w1 ->
            val drift = (w1.y / yw - 1.0) * 100.0
            rep.drift = drift
            if (abs(drift) > 3.0) {
                rep.warnings.add(
                    "Brightness drifted ${String.format(Locale.US, "%+.1f", drift)}% during the run " +
                        "(TV not warmed up, or auto-brightness/energy saving still on)."
                )
            }
        }
        for (p in seq.patches) {
            val m = meas.missed[p.id] ?: continue
            val took = m.readings.maxOrNull() ?: 0.0
            val holdStr = if (m.hold == m.hold.toLong().toDouble()) m.hold.toLong().toString() else m.hold.toString()
            rep.warnings.add(
                "${m.name}: no reading. " + if (took != 0.0) {
                    "The camera's readings took up to ${String.format(Locale.US, "%.1f", took)}s on it, against ${holdStr}s on screen."
                } else {
                    "The camera didn't return anything while it was on screen."
                }
            )
        }
        var prevY = 0.0
        for (p in seq.patches) {
            if (p.kind != PatchKind.grey) continue
            val xyz = meas[p.id] ?: continue
            val level = p.level ?: continue
            val rgb = ColourMath.xyzToRGB709(xyz)
            val y = xyz.y
            if (y < prevY * 0.95 && !hdr) {
                rep.warnings.add(
                    "${p.name} is darker than the step before it - timing may be off, " +
                        "or the TV is clipping/tone-mapping."
                )
            }
            prevY = y
            val tgt = if (hdr) ColourMath.pqDecode(level) else yw * level.pow(2.4)
            val clipped = hdr && tgt > 200.0 && y < 0.85 * tgt
            rep.greys.add(
                GreyResult(
                    id = p.id,
                    level = level,
                    name = p.name,
                    xyz = xyz,
                    Y = y,
                    targetY = tgt,
                    bal = rgb / y,
                    rgb = rgb,
                    de = ColourMath.whiteDE(xyz),
                    clipped = clipped
                )
            )
        }
        val clip = rep.greys.filter { it.clipped }
        if (clip.isNotEmpty()) {
            val peak = rep.greys.maxOfOrNull { it.Y } ?: 0.0
            rep.peak = peak
            val names = clip.joinToString(", ") { it.name.substringBefore(" (") }
            rep.warnings.add(
                "The TV tops out around ${String.format(Locale.US, "%.0f", peak)} cd/m² - steps above that ($names) are left out of the corrections."
            )
        }
        val tg = Patterns.colourTargets(hdr)
        val whiteY = if (hdr) (if (yw > 0.0) yw else 100.0) else yw
        val lvl = colourLevel(hdr)
        val wn = ColourMath.xyYToXYZ(ColourMath.d65, whiteY)
        for ((n, _) in Patterns.colours) {
            val xyz = meas[n] ?: continue
            val t = tg[n] ?: continue
            val expY = whiteY * t.yRel * lvl
            val targetXYZ = ColourMath.xyYToXYZ(t.xy, expY)
            val xy = ColourMath.xyzToXY(xyz)
            val m = ColourMath.polar(xy)
            val tp = ColourMath.polar(t.xy)
            rep.colours.add(
                ColourResult(
                    name = n,
                    xyz = xyz,
                    target = targetXYZ,
                    xy = xy,
                    txy = t.xy,
                    sat = (m.r / tp.r - 1.0) * 100.0,
                    hue = ColourMath.wrap(m.angle - tp.angle),
                    lum = (xyz.y / expY - 1.0) * 100.0,
                    de = ColourMath.de2000(ColourMath.xyzToLab(xyz, white = wn), ColourMath.xyzToLab(targetXYZ, white = wn))
                )
            )
        }
        return rep
    }

    private fun usableGreys(rep: Report, hdr: Boolean): List<GreyResult> =
        rep.greys.filter { (hdr || it.level >= 0.099) && !it.clipped }

    fun greyAverage(rep: Report, hdr: Boolean): Double {
        val g = usableGreys(rep, hdr).map { it.de }
        return if (g.isEmpty()) Double.NaN else g.sum() / g.size
    }

    fun greyMax(rep: Report, hdr: Boolean): Double =
        usableGreys(rep, hdr).maxOfOrNull { it.de } ?: Double.NaN

    fun colourAverage(rep: Report): Double {
        val c = rep.colours.map { it.de }
        return if (c.isEmpty()) 0.0 else c.sum() / c.size
    }

    fun gamma(rep: Report): Double? {
        val w = rep.white ?: return null
        val gs = rep.greys.filter { it.level >= 0.1 && it.level <= 0.9 && it.Y > 0.0 }
            .map { ln(it.Y / w.y) / ln(it.level) }
        return if (gs.isEmpty()) null else gs.sum() / gs.size
    }

    fun pqTracking(rep: Report): Double? {
        val trk = rep.greys.filter { it.targetY < 300.0 && it.targetY > 0.0 }.map { it.Y / it.targetY - 1.0 }
        return if (trk.isEmpty()) null else 100.0 * trk.sum() / trk.size
    }

    fun scoreWord(de: Double?): String {
        if (de == null || de.isNaN()) return ""
        return when {
            de < 1.0 -> "Excellent"
            de < 2.0 -> "Very good"
            de < 3.0 -> "Good"
            de < 5.0 -> "Noticeably off"
            else -> "Clearly off"
        }
    }

    fun hueToward(name: String, hue: Double, hdr: Boolean): String? {
        if (abs(hue) < 1.0) return null
        val i = Patterns.hueOrder.indexOf(name)
        if (i < 0) return null
        val tg = Patterns.colourTargets(hdr)
        val me = tg[name] ?: return null
        val at = ColourMath.polar(me.xy).angle
        var toward: String? = null
        for (cand in listOf(Patterns.hueOrder[(i + 1) % 6], Patterns.hueOrder[(i + 5) % 6])) {
            val c = tg[cand] ?: continue
            if ((ColourMath.wrap(ColourMath.polar(c.xy).angle - at) > 0.0) == (hue > 0.0)) {
                toward = cand
            }
        }
        return toward
    }
}
