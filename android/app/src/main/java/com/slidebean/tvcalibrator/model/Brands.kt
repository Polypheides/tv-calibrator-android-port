package com.slidebean.tvcalibrator.model

import com.slidebean.calibrationkit.Patterns
import com.slidebean.calibrationkit.Report
import com.slidebean.calibrationkit.SignalMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ColourMenu(val label: String) {
    @SerialName("samsung")
    rgbSliders("Red / Green / Blue sliders"),
    hsl("Hue / Saturation / Luminance"),
    off("None")
}

@Serializable
enum class Multipoint(val count: Int, val label: String) {
    twenty(20, "20 points (5%, 10% … 100%)"),
    ten(11, "10 points (10%, 20% … 100%)"),
    none(0, "None (2-point only)")
}

@Serializable
enum class PanelType(val label: String, val detail: String?) {
    woled("OLED", "LG OLED, Panasonic, Philips, most Sony OLEDs"),
    qdoled("QD-OLED", "Samsung S90 and S95, Sony A95"),
    qdlcd("Quantum dot LED or mini-LED", "QLED, Neo QLED, QNED, Bravia 7 and 9, TCL and Hisense mini-LED"),
    lcd("LED (LCD)", "Other LED TVs and most monitors"),
    rgbled("Micro RGB or RGB mini-LED", "Hisense, Samsung and Sony RGB backlights"),
    plasma("Plasma", "Panasonic, Pioneer, Samsung, LG plasma"),
    unknown("Not sure", "Readings will be approximate");

    val profileKey: String? get() = if (this == unknown) null else name
}

@Serializable
enum class Brand(val label: String) {
    lg("LG"),
    samsung("Samsung"),
    sony("Sony"),
    tcl("TCL"),
    hisense("Hisense"),
    panasonic("Panasonic"),
    philips("Philips"),
    vizio("Vizio"),
    toshiba("Toshiba"),
    sharp("Sharp"),
    roku("Roku TV"),
    other("Other");

    val gainName: String get() = "Gain"

    val offsetName: String
        get() = when (this) {
            sony -> "Bias"
            panasonic -> "Cutoff"
            else -> "Offset"
        }

    val whiteBalancePath: String
        get() = when (this) {
            lg -> "Picture › Advanced Settings › Colour › White Balance (set it to 2 Point)"
            samsung -> "Picture › Expert Settings › White Balance (2 Point)"
            sony -> "Picture › Advanced settings › Colour › White balance"
            tcl -> "Picture › Advanced (or Expert) settings › White balance"
            hisense -> "Picture › Picture Mode Settings › White Balance"
            panasonic -> "Picture › Advanced Settings › White Balance (2p)"
            philips -> "Picture › Advanced › Colour › Colour temperature › Custom"
            vizio -> "Picture › Picture Mode Edit › Color Calibration › Color Temperature"
            toshiba -> "Picture › Advanced settings › White balance"
            sharp -> "Picture › Expert settings › White balance"
            roku -> "★ button › Advanced picture settings › Expert settings › White balance"
            other -> "the White Balance menu (often under Picture › Advanced or Expert settings)"
        }

    val colourMenuPath: String
        get() = when (this) {
            lg -> "Picture › Advanced Settings › Colour › Colour Management System"
            samsung -> "Picture › Expert Settings › Color Space Settings › Custom"
            sony -> "Picture › Advanced settings › Colour › Advanced colour adjustment"
            tcl -> "Picture › Advanced settings › Colour tuner"
            hisense -> "Picture › Picture Mode Settings › Color Tuner"
            panasonic -> "Picture › Advanced Settings › Colour Management"
            philips -> "Picture › Advanced › Colour › Colour control"
            vizio -> "Picture › Picture Mode Edit › Color Calibration › Color Tuner"
            toshiba -> "Picture › Advanced settings › Colour tuner"
            sharp -> "Picture › Expert settings › Colour tuner"
            roku -> "★ button › Advanced picture settings › Expert settings › Color tuning"
            other -> "the colour management menu (often called Colour Tuner, CMS or Colour Space)"
        }

    val colourMenu: ColourMenu get() = if (this == samsung) ColourMenu.rgbSliders else ColourMenu.hsl

    val multipoint: Multipoint
        get() = when (this) {
            lg, samsung, hisense -> Multipoint.twenty
            sony, panasonic, vizio, tcl -> Multipoint.ten
            philips, toshiba, sharp, roku, other -> Multipoint.none
        }

    val gamutSetting: String
        get() = when (this) {
            lg -> "Picture › Advanced Settings › Colour › Colour Gamut is Auto Detect"
            samsung -> "Picture › Expert Settings › Color Space is Auto"
            sony -> "Live Colour is Off"
            else -> "the Colour Gamut (or Colour Space) setting is Auto"
        }

    data class CmsNames(val hue: String, val saturation: String, val brightness: String)

    val cmsNames: CmsNames
        get() = when (this) {
            lg -> CmsNames("Tint", "Saturation", "Luminance")
            sony -> CmsNames("Hue", "Saturation", "Lightness")
            else -> CmsNames("Hue", "Saturation", "Luminance")
        }

    fun pictureMode(mode: SignalMode): String = when {
        this == samsung && mode == SignalMode.dv -> "Samsung TVs don't support Dolby Vision: calibrate HDR10 or HDR10+ instead"
        this == lg && mode == SignalMode.dv -> "Dolby Vision Filmmaker Mode (or Cinema Home)"
        this == sony && mode != SignalMode.dv -> "Professional (or Custom)"
        this == vizio && mode == SignalMode.dv -> "Dolby Vision Dark"
        this == vizio -> "Calibrated Dark"
        this == roku -> if (mode == SignalMode.dv) "Dolby Vision Dark" else "Movie"
        this == panasonic && mode == SignalMode.dv -> "Dolby Vision Dark (or Dolby Vision Cinema)"
        this == hisense && mode == SignalMode.sdr -> "Filmmaker Mode (or Theater Night)"
        this == sharp && mode == SignalMode.sdr -> "Movie (or Filmmaker Mode)"
        mode == SignalMode.dv -> "Dolby Vision Dark (or Dolby Vision Cinema)"
        else -> "Filmmaker Mode (or Movie / Cinema)"
    }

    fun extras(mode: SignalMode): List<String> {
        val items = mutableListOf<String>()
        when (this) {
            lg -> {
                items.add("Energy Saving and AI Brightness: Off")
                if (mode == SignalMode.sdr) items.add("Gamma: BT.1886, Colour Temperature: Warm 50")
                if (mode.isHDR) items.add("Dynamic Tone Mapping: Off")
            }
            samsung -> {
                items.add("Energy saving, Adaptive Brightness and Contrast Enhancer: Off")
                if (mode == SignalMode.sdr) items.add("Colour Tone: Warm2, Gamma: BT.1886")
                if (mode.isHDR) items.add("HDR Tone Mapping: Static, ST.2084: 0")
                items.add("Readings jumping around? Turn off Brightness Optimisation and set Local Dimming to Low")
            }
            sony -> {
                items.add("Light sensor, Live colour and Advanced contrast enhancer: Off")
                if (mode == SignalMode.sdr) items.add("Colour temperature: Expert 1")
                if (mode.isHDR) items.add("HDR tone mapping: Off")
            }
            tcl, hisense, toshiba, sharp -> {
                items.add("Dynamic contrast, Eco / energy saving and the light sensor: Off")
                if (mode == SignalMode.sdr) items.add("Colour temperature: Warm (or Low)")
                if (mode.isHDR) items.add("Any dynamic tone mapping: Off")
                if (this == hisense || this == tcl) items.add("Local dimming: Low or Medium")
            }
            panasonic -> {
                items.add("Ambient sensor and Dynamic Contrast: Off")
                if (mode == SignalMode.sdr) items.add("Colour Temperature: Warm2")
                if (mode.isHDR) items.add("HDR Brightness Enhancer / Dynamic HDR Effect: Off")
            }
            philips -> {
                items.add("Ambilight, the light sensor and Dynamic contrast: Off")
                if (mode == SignalMode.sdr) items.add("Colour temperature: Warm")
                if (mode.isHDR) items.add("HDR Plus / tone mapping: Off or Standard")
            }
            vizio -> {
                items.add("Auto Brightness Control: Off, Contrast Control: Off")
                if (mode == SignalMode.sdr) items.add("Color Temperature: Normal (Vizio's is the film standard)")
            }
            roku -> {
                items.add("Dynamic contrast and Action smoothing: Off")
                if (mode == SignalMode.sdr) items.add("Color temperature: Warm")
            }
            other -> {
                items.add("Energy saving, light sensors and contrast boosters: Off")
                if (mode == SignalMode.sdr) items.add("Colour temperature: Warm")
                if (mode.isHDR) items.add("Dynamic tone mapping: Off")
            }
        }
        if (mode == SignalMode.hdr10p) items.add("HDR10+ mode: the plain setting, not Adaptive / Dynamic")
        return items
    }

    fun setup(mode: SignalMode): List<String> = listOf("Picture mode: ${pictureMode(mode)}") + extras(mode)
}

object GamutCheck {
    fun note(report: Report, mode: SignalMode, brand: Brand): String? {
        val primaries = report.colours.filter { it.name.uppercase() in listOf("RED", "GREEN", "BLUE") }
        val over = primaries.count { it.sat > 10.0 || it.lum > 40.0 }
        val under = primaries.count { it.sat < -12.0 }
        if (over < 2 && under < 2) return null
        val how = if (over >= 2) "stronger" else "weaker"
        return "Your TV is showing $how colours than ${mode.label} uses. That's usually a setting, not something " +
            "the colour sliders can fix. Check that the picture mode is Filmmaker or Cinema and ${brand.gamutSetting}."
    }
}

object PatternLinks {
    const val CHANNEL_URL = "https://www.youtube.com/@Slidebean"
    const val PLAYLIST_URL = "https://www.youtube.com/playlist?list=PLImwyUdmQDUg"
    const val EXPLAINER_URL = "https://www.youtube.com/playlist?list=PLO2NVxlvLsEM"

    private val knownVideos = mapOf(
        "SDR 00 - Quick check (play from the start)" to "https://youtu.be/jGk6o8bytjY",
        "SDR 01 - White (bright end)" to "https://youtu.be/IzpX0mtDfZ0",
        "SDR 02 - Grey 30 (dark end)" to "https://youtu.be/4adLVzsJOe4",
        "SDR 03 - Grey 50 (middle)" to "https://youtu.be/9QLES8wKLi4",
        "SDR 04 - Grey 20" to "https://youtu.be/o5nt6jpYcTQ",
        "SDR 05 - Grey 40" to "https://youtu.be/vp1M-lJHtY0",
        "SDR 06 - Grey 60" to "https://youtu.be/SMWv-4tChNQ",
        "SDR 07 - Grey 80" to "https://youtu.be/BkbeAMlepAY",
        "SDR 08 - Red" to "https://youtu.be/hBkkGUehxT8",
        "SDR 09 - Green" to "https://youtu.be/A5mHPYIVT7o",
        "SDR 10 - Blue" to "https://youtu.be/UvqEfSvAlPU",
        "SDR 11 - Cyan" to "https://youtu.be/cWq9yWlJIiw",
        "SDR 12 - Magenta" to "https://youtu.be/2wT_c8ni8Os",
        "SDR 13 - Yellow" to "https://youtu.be/MLesKhErPCU",
        "SDR 00b - Point finder (play from the start)" to "https://youtu.be/vTJ7QgGdrP8"
    )

    fun videoUrl(mode: SignalMode, id: String): String? {
        val file = Patterns.packFile(mode, id) ?: return null
        return knownVideos[file]?.takeIf { it.isNotBlank() }
    }

    fun urlOrPlaylist(mode: SignalMode, id: String): String =
        videoUrl(mode, id) ?: PLAYLIST_URL
}
