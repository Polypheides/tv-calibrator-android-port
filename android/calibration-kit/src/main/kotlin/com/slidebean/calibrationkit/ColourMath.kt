package com.slidebean.calibrationkit

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.DoubleArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object Vec3Serializer : KSerializer<Vec3> {
    private val delegate = DoubleArraySerializer()
    override val descriptor: SerialDescriptor = delegate.descriptor
    override fun serialize(encoder: Encoder, value: Vec3) {
        delegate.serialize(encoder, doubleArrayOf(value.x, value.y, value.z))
    }

    override fun deserialize(decoder: Decoder): Vec3 {
        val arr = delegate.deserialize(decoder)
        require(arr.size == 3) { "Expected 3 elements for Vec3, got ${arr.size}" }
        return Vec3(arr[0], arr[1], arr[2])
    }
}

/** X, Y, Z (or R, G, B): three numbers. Encodes as a JSON array [a, b, c]. */
@Serializable(with = Vec3Serializer::class)
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun get(index: Int): Double = when (index) {
        0 -> x
        1 -> y
        2 -> z
        else -> throw IndexOutOfBoundsException("Vec3 index $index")
    }

    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scalar: Double): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)
    operator fun div(scalar: Double): Vec3 = Vec3(x / scalar, y / scalar, z / scalar)

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
    }
}

/** A 3x3 matrix, row-major: m[row][column]. */
typealias Mat3 = List<List<Double>>

/** A point on a 2D chart: CIE xy or u'v'. */
@Serializable
data class Point2(val x: Double, val y: Double)

/** Python's round(): halves go to the even neighbour. */
fun pyRound(x: Double): Double = java.lang.Math.rint(x)

/** Python's round(x, digits). */
fun pyRound(x: Double, digits: Int): Double {
    if (!x.isFinite()) return x
    return String.format(Locale.US, "%.${digits}f", x).toDoubleOrNull() ?: x
}

fun <T : Comparable<T>> clamp(x: T, lo: T, hi: T): T = minOf(maxOf(x, lo), hi)

object ColourMath {
    val d65 = Point2(0.3127, 0.3290)

    fun xyzToXY(v: Vec3): Point2 {
        val s = v.x + v.y + v.z
        return if (s > 0.0) Point2(v.x / s, v.y / s) else Point2(0.0, 0.0)
    }

    fun xyYToXYZ(xy: Point2, Y: Double): Vec3 =
        Vec3(xy.x * Y / xy.y, Y, (1.0 - xy.x - xy.y) * Y / xy.y)

    /** Solves M v' = v for a 3x3 matrix (Cramer's rule, like the Python engine). */
    fun solve3(m: Mat3, v: Vec3): Vec3 {
        val a = m[0][0]; val b = m[0][1]; val c = m[0][2]
        val d = m[1][0]; val e = m[1][1]; val f = m[1][2]
        val g = m[2][0]; val h = m[2][1]; val i = m[2][2]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        val inv = listOf(
            listOf(e * i - f * h, c * h - b * i, b * f - c * e),
            listOf(f * g - d * i, a * i - c * g, c * d - a * f),
            listOf(d * h - e * g, b * g - a * h, a * e - b * d)
        )
        return Vec3(
            (inv[0][0] * v[0] + inv[0][1] * v[1] + inv[0][2] * v[2]) / det,
            (inv[1][0] * v[0] + inv[1][1] * v[1] + inv[1][2] * v[2]) / det,
            (inv[2][0] * v[0] + inv[2][1] * v[1] + inv[2][2] * v[2]) / det
        )
    }

    fun matvec(m: Mat3, v: Vec3): Vec3 = Vec3(
        m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
        m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
        m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2]
    )

    /** Columns = the XYZ of each primary, scaled so R+G+B = the white point at Y = 1. */
    fun rgbToXYZMatrix(prim: List<Point2>, white: Point2 = d65): Mat3 {
        val cols = prim.map { Vec3(it.x / it.y, 1.0, (1.0 - it.x - it.y) / it.y) }
        val p = List(3) { r -> List(3) { c -> cols[c][r] } }
        val s = solve3(p, Vec3(white.x / white.y, 1.0, (1.0 - white.x - white.y) / white.y))
        return List(3) { r -> List(3) { c -> p[r][c] * s[c] } }
    }

    fun inverse(m: Mat3): Mat3 {
        val cols = listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0)).map { solve3(m, it) }
        return List(3) { r -> List(3) { c -> cols[c][r] } }
    }

    @Serializable
    enum class Gamut {
        rec709, p3, rec2020;

        val primaries: List<Point2>
            get() = when (this) {
                rec709 -> listOf(Point2(0.640, 0.330), Point2(0.300, 0.600), Point2(0.150, 0.060))
                p3 -> listOf(Point2(0.680, 0.320), Point2(0.265, 0.690), Point2(0.150, 0.060))
                rec2020 -> listOf(Point2(0.708, 0.292), Point2(0.170, 0.797), Point2(0.131, 0.046))
            }
    }

    val m709: Mat3 = rgbToXYZMatrix(Gamut.rec709.primaries)
    val m709Inverse: Mat3 = inverse(m709)

    fun xyzToRGB709(v: Vec3): Vec3 = matvec(m709Inverse, v)

    fun xyzToLab(v: Vec3, white: Vec3): Vec3 {
        val threshold = (6.0 / 29.0).pow(3)
        val denom = 3.0 * (6.0 / 29.0).pow(2)
        fun f(t: Double): Double = if (t > threshold) t.pow(1.0 / 3.0) else t / denom + 4.0 / 29.0
        val fx = f(v.x / white.x)
        val fy = f(v.y / white.y)
        val fz = f(v.z / white.z)
        return Vec3(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
    }

    private const val RAD_TO_DEG = 180.0 / PI
    private const val DEG_TO_RAD = PI / 180.0
    private fun deg(r: Double): Double = r * RAD_TO_DEG
    private fun rad(d: Double): Double = d * DEG_TO_RAD

    /** Python's % for floats: the result has the sign of the divisor. */
    fun pmod(a: Double, n: Double): Double {
        val r = a % n
        return if (r < 0.0) r + n else r
    }

    /** CIEDE2000. */
    fun de2000(lab1: Vec3, lab2: Vec3): Double {
        val l1 = lab1.x; val a1 = lab1.y; val b1 = lab1.z
        val l2 = lab2.x; val a2 = lab2.y; val b2 = lab2.z
        val c1 = hypot(a1, b1)
        val c2 = hypot(a2, b2)
        val cb = (c1 + c2) / 2.0
        val cb7 = cb.pow(7)
        val p25_7 = 25.0.pow(7)
        val g = 0.5 * (1.0 - sqrt(cb7 / (cb7 + p25_7)))
        val a1p = (1.0 + g) * a1
        val a2p = (1.0 + g) * a2
        val c1p = hypot(a1p, b1)
        val c2p = hypot(a2p, b2)
        val h1p = pmod(deg(atan2(b1, a1p)), 360.0)
        val h2p = pmod(deg(atan2(b2, a2p)), 360.0)
        val dLp = l2 - l1
        val dCp = c2p - c1p
        val dhp = when {
            c1p * c2p == 0.0 -> 0.0
            abs(h2p - h1p) <= 180.0 -> h2p - h1p
            h2p - h1p > 180.0 -> h2p - h1p - 360.0
            else -> h2p - h1p + 360.0
        }
        val dHp = 2.0 * sqrt(c1p * c2p) * sin(rad(dhp / 2.0))
        val lbp = (l1 + l2) / 2.0
        val cbp = (c1p + c2p) / 2.0
        val hbp = when {
            c1p * c2p == 0.0 -> h1p + h2p
            abs(h1p - h2p) <= 180.0 -> (h1p + h2p) / 2.0
            h1p + h2p < 360.0 -> (h1p + h2p + 360.0) / 2.0
            else -> (h1p + h2p - 360.0) / 2.0
        }
        val t = 1.0 - 0.17 * cos(rad(hbp - 30.0)) + 0.24 * cos(rad(2.0 * hbp)) +
            0.32 * cos(rad(3.0 * hbp + 6.0)) - 0.20 * cos(rad(4.0 * hbp - 63.0))
        val dth = 30.0 * exp(-((hbp - 275.0) / 25.0).pow(2))
        val cbp7 = cbp.pow(7)
        val rc = 2.0 * sqrt(cbp7 / (cbp7 + p25_7))
        val lbp50 = (lbp - 50.0).pow(2)
        val sl = 1.0 + 0.015 * lbp50 / sqrt(20.0 + lbp50)
        val sc = 1.0 + 0.045 * cbp
        val sh = 1.0 + 0.015 * cbp * t
        val rt = -sin(rad(2.0 * dth)) * rc
        val tl = dLp / sl
        val tc = dCp / sc
        val th = dHp / sh
        return sqrt(tl * tl + tc * tc + th * th + rt * tc * th)
    }

    /** White-point error only (brightness normalised away). */
    fun whiteDE(v: Vec3): Double {
        val y = v.y
        if (y <= 0.0) return Double.NaN
        val n = Vec3(v.x * 100.0 / y, v.y * 100.0 / y, v.z * 100.0 / y)
        val w = xyYToXYZ(d65, 100.0)
        return de2000(xyzToLab(n, white = w), Vec3(100.0, 0.0, 0.0))
    }

    fun upvp(xy: Point2): Point2 {
        val d = -2.0 * xy.x + 12.0 * xy.y + 3.0
        return Point2(4.0 * xy.x / d, 9.0 * xy.y / d)
    }

    data class Polar(val r: Double, val angle: Double)

    /** Distance and angle (degrees) from D65 in u'v'. */
    fun polar(xy: Point2): Polar {
        val p = upvp(xy)
        val w = upvp(d65)
        return Polar(hypot(p.x - w.x, p.y - w.y), deg(atan2(p.y - w.y, p.x - w.x)))
    }

    /** Angle into -180..<180. */
    fun wrap(a: Double): Double = pmod(a + 180.0, 360.0) - 180.0

    private const val M1 = 2610.0 / 16384.0
    private const val M2 = 2523.0 / 4096.0 * 128.0
    private const val C1 = 3424.0 / 4096.0
    private const val C2 = 2413.0 / 4096.0 * 32.0
    private const val C3 = 2392.0 / 4096.0 * 32.0

    fun pqEncode(nits: Double): Double {
        val y = clamp(nits / 10000.0, 0.0, 1.0).pow(M1)
        return ((C1 + C2 * y) / (1.0 + C3 * y)).pow(M2)
    }

    fun pqDecode(e: Double): Double {
        val p = e.pow(1.0 / M2)
        return 10000.0 * (max(p - C1, 0.0) / (C2 - C3 * p)).pow(1.0 / M1)
    }
}
