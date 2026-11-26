package com.slidebean.calibrationkit

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

data class GuidePlan(
    val gain: String,
    val offset: String,
    val check: List<String>,
    val quick: List<String>,
    val fine: List<String>
) {
    val quickWithColours: List<String> get() = quick + Patterns.colourIDs

    companion object {
        fun forHDR(hdr: Boolean): GuidePlan =
            if (hdr) {
                GuidePlan(
                    gain = "G65",
                    offset = "G35",
                    check = listOf("G65", "G50", "G35"),
                    quick = Patterns.quickIDs(true).take(6),
                    fine = listOf("G40", "G50", "G60", "G70")
                )
            } else {
                GuidePlan(
                    gain = "W0",
                    offset = "G30",
                    check = listOf("W0", "G50", "G30"),
                    quick = Patterns.quickIDs(false).take(6),
                    fine = listOf("G20", "G40", "G60", "G80")
                )
            }
    }
}

data class OutOfReach(
    val channels: List<String>,
    val bestDE: Double
)

data class LiveReading(
    val id: String,
    val name: String,
    val kind: PatchKind,
    val Y: Double,
    val xy: Point2,
    val uv: Point2,
    val d65uv: Point2,
    var qR: Double? = null,
    var qB: Double? = null,
    var de: Double? = null,
    var ok: Boolean = false,
    var tuv: Point2? = null,
    var hue: Double? = null,
    var sat: Double? = null,
    var lum: Double? = null,
    var toward: String? = null,
    var rgbHint: Vec3? = null,
    var rgbApprox: Boolean = false,
    var outOfReach: OutOfReach? = null,
    var steady: Boolean = false,
    var averaged: Int = 0,
    var need: Int = 3,
    var jitter: Double = 0.0,
    var latestY: Double = 0.0,
    var mismatch: String? = null
)

data class SettledResult(val xyz: Vec3, val count: Int, val wobble: Double)

object Guided {
    fun liveReading(patch: Patch, xyz: Vec3, hdr: Boolean, whiteY: Double?, basis: List<Vec3>?): LiveReading {
        val xy = ColourMath.xyzToXY(xyz)
        val out = LiveReading(
            id = patch.id,
            name = patch.name,
            kind = patch.kind,
            Y = xyz.y,
            xy = xy,
            uv = ColourMath.upvp(xy),
            d65uv = ColourMath.upvp(ColourMath.d65)
        )
        if (patch.kind == PatchKind.white || patch.kind == PatchKind.grey) {
            val rgb = ColourMath.xyzToRGB709(xyz)
            val g = if (rgb.y > 0.0) rgb.y else 1e-9
            val qR = rgb.x / g - 1.0
            val qB = rgb.z / g - 1.0
            out.qR = qR
            out.qB = qB
            out.de = ColourMath.whiteDE(xyz)
            out.ok = abs(qR) <= 0.012 && abs(qB) <= 0.012
            return out
        }
        val targets = Patterns.colourTargets(hdr)
        val tg = targets[patch.id] ?: return out
        val lvl = Analysis.colourLevel(hdr)
        val wY: Double? = if (whiteY != null && whiteY != 0.0) whiteY else if (hdr) 100.0 else null
        val m = ColourMath.polar(xy)
        val t = ColourMath.polar(tg.xy)
        val hue = ColourMath.wrap(m.angle - t.angle)
        val sat = (m.r / t.r - 1.0) * 100.0
        out.tuv = ColourMath.upvp(tg.xy)
        out.hue = hue
        out.sat = sat
        if (wY != null) {
            val expY = wY * tg.yRel * lvl
            val wn = ColourMath.xyYToXYZ(ColourMath.d65, wY)
            out.lum = (xyz.y / expY - 1.0) * 100.0
            out.de = ColourMath.de2000(
                ColourMath.xyzToLab(xyz, white = wn),
                ColourMath.xyzToLab(ColourMath.xyYToXYZ(tg.xy, expY), white = wn)
            )
        }
        val i = Patterns.hueOrder.indexOf(patch.id)
        if (i >= 0) {
            for (cand in listOf(Patterns.hueOrder[(i + 1) % 6], Patterns.hueOrder[(i + 5) % 6])) {
                val c = targets[cand] ?: continue
                if ((ColourMath.wrap(ColourMath.polar(c.xy).angle - t.angle) > 0.0) == (hue > 0.0)) {
                    out.toward = cand
                }
            }
        }
        out.ok = out.de?.let { it <= 2.0 } ?: (abs(hue) < 2.0 && abs(sat) < 3.0)

        var resolvedBasis = basis
        if (wY != null && (resolvedBasis == null || resolvedBasis.isEmpty())) {
            resolvedBasis = listOf("RED", "GREEN", "BLUE").map { name ->
                val ct = targets[name]!!
                ColourMath.xyYToXYZ(ct.xy, wY * ct.yRel * lvl)
            }
            out.rgbApprox = true
        }
        if (resolvedBasis != null && resolvedBasis.size == 3 && wY != null) {
            val mat: Mat3 = List(3) { r -> List(3) { c -> resolvedBasis[c][r] } }
            val targetXYZ = ColourMath.xyYToXYZ(tg.xy, wY * tg.yRel * lvl)
            val cur = ColourMath.solve3(mat, xyz)
            val tgt = ColourMath.solve3(mat, targetXYZ)
            val peak = maxOf(tgt.x, tgt.y, tgt.z)
            val hint = (tgt - cur) / max(peak, 1e-6)
            if (hint.x.isFinite() && hint.y.isFinite() && hint.z.isFinite()) {
                out.rgbHint = hint
                val short = (0 until 3).filter { tgt[it] < -0.02 * peak }
                if (short.isNotEmpty()) {
                    val reach = Vec3(max(0.0, tgt.x), max(0.0, tgt.y), max(0.0, tgt.z))
                    val xyzR = ColourMath.matvec(mat, reach)
                    val wn = ColourMath.xyYToXYZ(ColourMath.d65, wY)
                    val best = ColourMath.de2000(
                        ColourMath.xyzToLab(xyzR, white = wn),
                        ColourMath.xyzToLab(targetXYZ, white = wn)
                    )
                    val chNames = listOf("R", "G", "B")
                    out.outOfReach = OutOfReach(channels = short.map { chNames[it] }, bestDE = pyRound(best, 1))
                }
            }
        }
        return out
    }

    fun settledAverage(rs: List<Vec3>): SettledResult {
        val n = rs.size
        if (n == 0) return SettledResult(Vec3.ZERO, 0, 0.0)
        val cs = rs.map { Pair(it.x / max(it.y, 1e-6), it.z / max(it.y, 1e-6)) }
        fun comp(c: Pair<Double, Double>, k: Int): Double = if (k == 0) c.first else c.second
        val sig = mutableListOf<Double>()
        for (k in 0 until 2) {
            val d = (0 until n - 1).map { abs(comp(cs[it], k) - comp(cs[it + 1], k)) }.sorted()
            var scale = cs.maxOfOrNull { abs(comp(it, k)) } ?: 0.0
            if (scale == 0.0) scale = 1.0
            val med = if (d.isEmpty()) 0.0 else d[d.size / 2] / 0.954
            sig.add(maxOf(med, 0.0015 * scale, 1e-6))
        }
        var start = 0
        var best = 0.0
        for (m in 2 until (n - 1)) {
            val old = cs.subList(0, n - m)
            val nw = cs.subList(n - m, n)
            var t = Double.NEGATIVE_INFINITY
            for (k in 0 until 2) {
                val meanNew = nw.sumOf { comp(it, k) } / m.toDouble()
                val meanOld = old.sumOf { comp(it, k) } / old.size.toDouble()
                t = max(t, abs(meanNew - meanOld) / (sig[k] * sqrt(1.0 / m + 1.0 / old.size)))
            }
            if (t > 4.0 && t > best) {
                best = t
                start = n - m
            }
        }
        if (n - start == 1) {
            start = n - 1
        } else if (n >= 2 && start == 0) {
            val jump = (0 until 2).maxOf { k ->
                abs(comp(cs[n - 1], k) - comp(cs[n - 2], k)) / (sig[k] * 1.414)
            }
            if (jump > 6.0) start = n - 1
        }
        val tailStart = max(start, n - 10)
        val tailCount = n - tailStart
        val m = tailCount.toDouble()
        val cx = (tailStart until n).sumOf { cs[it].first } / m
        val cz = (tailStart until n).sumOf { cs[it].second } / m
        val y = (tailStart until n).sumOf { rs[it].y } / m
        val wobble = (0 until 2).maxOf { k -> sig[k] / max(abs(comp(cs[n - 1], k)), 0.05) }
        return SettledResult(Vec3(cx * y, y, cz * y), tailCount, pyRound(wobble, 4))
    }

    fun readingsNeeded(jitter: Double): Int = when {
        jitter < 0.004 -> 3
        jitter < 0.01 -> 5
        else -> 8
    }

    fun mismatch(patch: Patch, xyz: Vec3, hdr: Boolean, whiteY: Double?): String? {
        if (xyz.y <= 0.0) return "The camera sees black."
        val r = ColourMath.polar(ColourMath.xyzToXY(xyz)).r
        val neutral = patch.kind == PatchKind.white || patch.kind == PatchKind.grey
        if (neutral && r > 0.05) return "The camera is seeing a colour, not a grey."
        if (patch.kind == PatchKind.colour && r < 0.03) return "The camera is seeing a grey, not a colour."
        if (whiteY != null && whiteY != 0.0 && neutral && patch.level != null) {
            val exp = if (hdr) ColourMath.pqDecode(patch.level) * whiteY / 100.0 else whiteY * patch.level.pow(2.4)
            if (exp > 0.0 && !(0.4 < xyz.y / exp && xyz.y / exp < 2.5)) {
                return "The brightness doesn't match this pattern."
            }
        }
        return null
    }

    fun evaluate(patch: Patch, readings: List<Vec3>, hdr: Boolean, whiteY: Double?, basis: List<Vec3>?): LiveReading? {
        val latest = readings.lastOrNull() ?: return null
        val avg = settledAverage(readings)
        val out = liveReading(patch, avg.xyz, hdr, whiteY, basis)
        out.averaged = avg.count
        out.jitter = avg.wobble
        out.need = readingsNeeded(avg.wobble)
        out.steady = out.ok && avg.count >= out.need
        out.latestY = latest.y
        out.mismatch = mismatch(patch, avg.xyz, hdr, whiteY)
        if (out.mismatch != null) {
            out.ok = false
            out.steady = false
        }
        return out
    }
}

data class LiveAnalysis(
    val kind: Kind,
    val Y: Double,
    val xy: Point2,
    val uv: Point2,
    val d65uv: Point2,
    val bal: Vec3? = null,
    val de: Double? = null,
    val advice: String? = null,
    val name: String? = null,
    val sat: Double? = null,
    val hue: Double? = null,
    val tuv: Point2? = null
) {
    enum class Kind { white, colour }

    companion object {
        fun of(xyz: Vec3, hdr: Boolean): LiveAnalysis {
            val xy = ColourMath.xyzToXY(xyz)
            val pol = ColourMath.polar(xy)
            val uv = ColourMath.upvp(xy)
            val d65uv = ColourMath.upvp(ColourMath.d65)
            if (pol.r < 0.03) {
                val rgb = ColourMath.xyzToRGB709(xyz)
                val bal = if (xyz.y > 0.0) rgb / xyz.y else Vec3(1.0, 1.0, 1.0)
                val de = ColourMath.whiteDE(xyz)
                val vals = listOf(bal.x, bal.y, bal.z)
                val mx = vals.indices.maxByOrNull { vals[it] } ?: 0
                val mn = vals.indices.minByOrNull { vals[it] } ?: 0
                val names = listOf("Red", "Green", "Blue")
                val advice = if (vals[mx] - vals[mn] <= 0.01) {
                    "White is on target."
                } else {
                    "${names[mx]} is high and ${names[mn]} is low: lower ${names[mx]} or raise ${names[mn]}."
                }
                return LiveAnalysis(Kind.white, xyz.y, xy, uv, d65uv, bal = bal, de = de, advice = advice)
            }
            val tg = Patterns.colourTargets(hdr)
            val name = Patterns.colourIDs.minByOrNull { id ->
                val u = ColourMath.upvp(tg[id]!!.xy)
                hypot(uv.x - u.x, uv.y - u.y)
            } ?: "RED"
            val t = ColourMath.polar(tg[name]!!.xy)
            return LiveAnalysis(
                kind = Kind.colour,
                Y = xyz.y,
                xy = xy,
                uv = uv,
                d65uv = d65uv,
                name = name,
                sat = (pol.r / t.r - 1.0) * 100.0,
                hue = ColourMath.wrap(pol.angle - t.angle),
                tuv = ColourMath.upvp(tg[name]!!.xy)
            )
        }
    }
}
