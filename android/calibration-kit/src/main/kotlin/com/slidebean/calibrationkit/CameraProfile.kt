package com.slidebean.calibrationkit

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

@Serializable
data class CameraSettings(
    val iso: Double? = null,
    val format: String? = null,
    val lens: String? = null,
    val aperture: Double? = null
) {
    fun mismatches(got: CameraSettings): List<String> {
        val diffs = mutableListOf<String>()
        if (iso != null && got.iso != null && abs(iso - got.iso) > 0.5) {
            diffs.add("ISO: profile ${fmt(iso)}, now ${fmt(got.iso)}")
        }
        if (format != null && got.format != null && format != got.format) {
            diffs.add("RAW format: profile $format, now ${got.format}")
        }
        if (lens != null && got.lens != null && lens != got.lens) {
            diffs.add("lens: profile $lens, now ${got.lens}")
        }
        if (aperture != null && got.aperture != null && abs(aperture - got.aperture) > 0.05) {
            diffs.add("aperture: profile f/${fmt(aperture, 2)}, now f/${fmt(got.aperture, 2)}")
        }
        return diffs
    }

    private fun fmt(v: Double, d: Int = 0): String = String.format(Locale.US, "%.${d}f", v)
}

@Serializable
data class ProfileStats(
    val deAvg: Double? = null,
    val unseen: Double? = null,
    val tvs: List<String> = emptyList()
)

@Serializable
data class PanelMatrix(
    val matrix: Mat3,
    val neutral: Mat3? = null,
    val deAvg: Double? = null,
    val derived: Boolean? = null
)

@Serializable
data class CameraProfile(
    val format: Int = 1,
    val model: String,
    val name: String,
    val version: Int,
    val matrix: Mat3,
    val camera: CameraSettings,
    val stats: ProfileStats,
    val trained: String? = null,
    val panels: Map<String, PanelMatrix>? = null
) {
    fun panel(key: String?): PanelMatrix? {
        if (key == null) return null
        val p = panels?.get(key) ?: return null
        if (p.matrix.size != 3 || !p.matrix.all { it.size == 3 }) return null
        return p
    }

    fun xyz(cameraRGB: Vec3, panelKey: String? = null): Vec3 {
        val p = panel(panelKey) ?: return ColourMath.matvec(matrix, cameraRGB)
        val colour = ColourMath.matvec(p.matrix, cameraRGB)
        val n = p.neutral ?: return colour
        if (n.size != 3 || !n.all { it.size == 3 }) return colour
        val s = colour.x + colour.y + colour.z
        if (colour.y <= 0.0 || s <= 0.0) return colour
        val dx = colour.x / s - 0.3127
        val dy = colour.y / s - 0.3290
        val d = sqrt(dx * dx + dy * dy)
        val w = min(1.0, max(0.0, (d - 0.02) / 0.02))
        val neutral = ColourMath.matvec(n, cameraRGB)
        return neutral * (1.0 - w) + colour * w
    }

    val isValid: Boolean
        get() = matrix.size == 3 && matrix.all { row -> row.size == 3 && row.all { it.isFinite() } }

    val accuracyWord: String
        get() {
            val de = stats.unseen ?: stats.deAvg ?: return "Not rated"
            return when {
                de < 1.0 -> "Excellent"
                de < 2.0 -> "Very good"
                de < 3.0 -> "Good"
                else -> "Approximate"
            }
        }
}

@Serializable
data class ProfileCatalog(
    val format: Int = 1,
    val updated: String? = null,
    val standard: String? = null,
    val models: List<Entry> = emptyList()
) {
    @Serializable
    data class Entry(
        val model: String,
        val name: String,
        val version: Int,
        val path: String,
        val sha256: String,
        val unseen: Double? = null,
        val deAvg: Double? = null
    )
}

@Serializable
data class BuiltinProfiles(
    val format: Int = 1,
    val standard: String? = null,
    val profiles: List<CameraProfile> = emptyList()
)
