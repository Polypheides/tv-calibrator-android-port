package com.slidebean.calibrationkit

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

@Serializable
data class FinderPoint(
    val point: Int,
    val channel: String,
    val level: Double,
    val size: Double
)

object PointFinder {
    const val NUDGE = 10
    val nudges: List<Pair<String, Int>> = listOf("R" to 20, "B" to 40, "R" to 60, "B" to 80)

    fun grid(points: Int): Int = if (points == 20 || points == 0) 5 else 10

    private data class QRow(val level: Double, val r: Double, val b: Double, val Y: Double)

    private fun q(meas: Measurements, hdr: Boolean): List<QRow> =
        Patterns.finderSequence(hdr).patches.mapNotNull { p ->
            if (p.kind != PatchKind.grey) return@mapNotNull null
            val xyz = meas[p.id] ?: return@mapNotNull null
            if (xyz.y <= 0.0) return@mapNotNull null
            val level = p.level ?: return@mapNotNull null
            val rgb = ColourMath.xyzToRGB709(xyz)
            if (rgb.y <= 0.0) return@mapNotNull null
            QRow(level = level * 100.0, r = rgb.x / rgb.y, b = rgb.z / rgb.y, Y = xyz.y)
        }

    fun map(base: Measurements, nudged: Measurements, hdr: Boolean): List<FinderPoint> {
        val a = q(base, hdr)
        val b = q(nudged, hdr)
        val bl = HashMap<Double, QRow>()
        for (r in a) bl[pyRound(r.level, 2)] = r
        data class Row(val level: Double, val dR: Double, val dB: Double, val Y: Double, val baseY: Double)
        var rows = b.mapNotNull { r ->
            val o = bl[pyRound(r.level, 2)] ?: return@mapNotNull null
            Row(r.level, r.r / o.r - 1.0, r.b / o.b - 1.0, r.Y, o.Y)
        }
        val top = rows.maxOfOrNull { it.baseY } ?: 0.0
        rows = rows.filter { it.baseY < 0.97 * top }
        if (rows.size < 6) return emptyList()
        val lv = rows.map { it.level }
        val dd = List(2) { ch ->
            val d = rows.map { if (ch == 0) it.dR else it.dB }
            val med = d.sorted()[d.size / 2]
            d.map { it - med }
        }
        val d = dd[0].zip(dd[1]) { r, bb -> max(0.0, r) + max(0.0, bb) }
        var mad = 2.0 * 1.48 * dd[0].zip(dd[1]) { r, bb -> min(abs(r), abs(bb)) }.sorted()[d.size / 2]
        if (mad == 0.0) mad = 1e-4
        val need = rows.map { max(0.012, 4.0 * mad * sqrt(1.0 + 4.0 / max(it.baseY, 0.5))) }

        data class Peak(val level: Double, val size: Double, val score: Double, val ch: String, val lean: Double)
        val peaks = mutableListOf<Peak>()
        if (d.size >= 3) {
            for (i in 1 until d.size - 1) {
                if (d[i] >= need[i] && d[i] >= d[i - 1] && d[i] >= d[i + 1]) {
                    var L = lv[i]
                    val den = d[i - 1] - 2.0 * d[i] + d[i + 1]
                    if (den < 0.0) {
                        L += clamp(0.5 * (d[i - 1] - d[i + 1]) / den, -0.5, 0.5) * (lv[i + 1] - lv[i])
                    }
                    val r = max(0.0, dd[0][i])
                    val bb = max(0.0, dd[1][i])
                    val sum = r + bb
                    peaks.add(
                        Peak(
                            level = pyRound(L, 1),
                            size = pyRound(d[i] * 100.0, 1),
                            score = min(d[i] / need[i], 4.0),
                            ch = if (r >= bb) "R" else "B",
                            lean = (r - bb) / (if (sum != 0.0) sum else 1.0)
                        )
                    )
                }
            }
        }
        val ctrls = nudges.sortedBy { it.second }
        var bestScore = -1e9
        var bestPairs = emptyList<FinderPoint>()
        val acc = mutableListOf<FinderPoint>()
        fun walk(k: Int, pi: Int, score: Double) {
            if (k == ctrls.size) {
                if (score > bestScore) {
                    bestScore = score
                    bestPairs = acc.toList()
                }
                return
            }
            val (c, p) = ctrls[k]
            walk(k + 1, pi, score)
            if (pi < peaks.size) {
                for (qi in pi until peaks.size) {
                    val pk = peaks[qi]
                    acc.add(FinderPoint(point = p, channel = pk.ch, level = pk.level, size = pk.size))
                    val match = pk.lean * (if (c == "R") 1.0 else -1.0)
                    walk(k + 1, qi + 1, score + 10.0 + pk.score - abs(pk.level - p.toDouble()) / 10.0 + 3.0 * match)
                    acc.removeAt(acc.lastIndex)
                }
            }
        }
        walk(0, 0, 0.0)
        return bestPairs
    }

    fun pointForLevel(pairs: List<FinderPoint>, level: Double, grid: Int): Int? {
        val pts = pairs.map { Pair(it.level, it.point.toDouble()) }.sortedWith(compareBy({ it.first }, { it.second }))
        val first = pts.firstOrNull() ?: return null
        var p: Double
        if (pts.size == 1) {
            p = first.second + (level - first.first)
        } else {
            p = first.second
            for (j in 0 until pts.size - 1) {
                val (l0, p0) = pts[j]
                val (l1, p1) = pts[j + 1]
                if (level <= l1 || j + 1 == pts.size - 1) {
                    p = p0 + (p1 - p0) * (level - l0) / (if (l1 - l0 != 0.0) l1 - l0 else 1.0)
                    break
                }
            }
            if (level < first.first) {
                val (l0, p0) = pts[0]
                val (l1, p1) = pts[1]
                p = p0 + (p1 - p0) * (level - l0) / (if (l1 - l0 != 0.0) l1 - l0 else 1.0)
            }
        }
        if (!p.isFinite()) return null
        val g = grid.toDouble()
        return clamp(g * pyRound(p / g), g, 100.0).toInt()
    }

    fun suggestions(map: List<FinderPoint>, overrides: Map<String, Int>, hdr: Boolean, grid: Int): Map<String, Int> {
        val levels = linkedMapOf<String, Double>()
        for (p in Patterns.sequence(hdr).patches) {
            if (p.kind == PatchKind.grey || p.kind == PatchKind.white) {
                levels.putIfAbsent(p.id, p.percent)
            }
        }
        if (map.isEmpty()) return overrides
        val mine = overrides.keys.sorted().mapNotNull { pid ->
            val l = levels[pid] ?: return@mapNotNull null
            val p = overrides[pid] ?: return@mapNotNull null
            FinderPoint(point = p, channel = "?", level = l, size = 0.0)
        }
        fun agrees(q: FinderPoint): Boolean = mine.all { m ->
            q.point != m.point && abs(q.level - m.level) > 4.0 && (q.point - m.point).toDouble() * (q.level - m.level) > 0.0
        }
        val pairs = (map.filter(::agrees) + mine).sortedBy { it.level }
        val out = linkedMapOf<String, Int>()
        for ((pid, l) in levels) {
            pointForLevel(pairs, l, grid)?.let { out[pid] = it }
        }
        for ((pid, p) in overrides) {
            if (pid in levels) out[pid] = p
        }
        return out
    }
}
