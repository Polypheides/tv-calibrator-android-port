package com.slidebean.calibrationkit

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class CalibrationKitTests {
    private val json = Json { ignoreUnknownKeys = true }

    private fun loadFixture(name: String): JsonElement {
        val candidates = listOf(
            File("../CalibrationKit/Tests/CalibrationKitTests/Fixtures/$name.json"),
            File("../../CalibrationKit/Tests/CalibrationKitTests/Fixtures/$name.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Fixture $name.json not found from ${File(".").absolutePath}")
        return json.parseToJsonElement(file.readText())
    }

    private fun vec3(el: JsonElement): Vec3 {
        val a = el.jsonArray
        return Vec3(a[0].jsonPrimitive.double, a[1].jsonPrimitive.double, a[2].jsonPrimitive.double)
    }

    private fun point(el: JsonElement): Point2 {
        val a = el.jsonArray
        return Point2(a[0].jsonPrimitive.double, a[1].jsonPrimitive.double)
    }

    private fun assertClose(actual: Double?, expected: Double?, tol: Double, msg: String) {
        if (expected == null || expected.isNaN()) {
            assertTrue("$msg expected null/NaN, got $actual", actual == null || actual.isNaN())
            return
        }
        assertNotNull("$msg actual was null", actual)
        assertEquals(msg, expected, actual!!, tol)
    }

    private fun assertClose(actual: Vec3, expected: Vec3, tol: Double, msg: String) {
        assertClose(actual.x, expected.x, tol, "$msg.x")
        assertClose(actual.y, expected.y, tol, "$msg.y")
        assertClose(actual.z, expected.z, tol, "$msg.z")
    }

    private fun assertClose(actual: Point2, expected: Point2, tol: Double, msg: String) {
        assertClose(actual.x, expected.x, tol, "$msg.x")
        assertClose(actual.y, expected.y, tol, "$msg.y")
    }

    @Test
    fun mathsMatchesPython() {
        val f = loadFixture("maths").jsonObject
        val w = ColourMath.xyYToXYZ(ColourMath.d65, 100.0)
        f["xyz"]!!.jsonArray.forEachIndexed { i, item ->
            val c = item.jsonObject
            val xyz = vec3(c["XYZ"]!!)
            val xy = ColourMath.xyzToXY(xyz)
            assertClose(xy, point(c["xy"]!!), 1e-9, "xy $i")
            assertClose(ColourMath.xyzToLab(xyz, w), vec3(c["lab"]!!), 1e-9, "lab $i")
            assertClose(ColourMath.whiteDE(xyz), c["white_de"]!!.jsonPrimitive.doubleOrNull, 1e-9, "white_de $i")
            assertClose(ColourMath.upvp(xy), point(c["upvp"]!!), 1e-9, "upvp $i")
            val pol = ColourMath.polar(xy)
            val want = c["polar"]!!.jsonArray
            assertClose(pol.r, want[0].jsonPrimitive.double, 1e-9, "polar r $i")
            assertClose(pol.angle, want[1].jsonPrimitive.double, 1e-9, "polar angle $i")
            assertClose(ColourMath.xyzToRGB709(xyz), vec3(c["rgb709"]!!), 1e-9, "rgb709 $i")
        }

        f["de2000"]!!.jsonArray.forEachIndexed { i, item ->
            val c = item.jsonObject
            assertClose(ColourMath.de2000(vec3(c["a"]!!), vec3(c["b"]!!)), c["de"]!!.jsonPrimitive.double, 1e-9, "dE2000 $i")
        }

        f["pq"]!!.jsonArray.forEach { item ->
            val c = item.jsonObject
            c["nits"]?.jsonPrimitive?.doubleOrNull?.let { n ->
                assertClose(ColourMath.pqEncode(n), c["enc"]!!.jsonPrimitive.double, 1e-9, "PQ encode $n")
            }
            c["enc_in"]?.jsonPrimitive?.doubleOrNull?.let { e ->
                assertClose(ColourMath.pqDecode(e), c["nits_out"]!!.jsonPrimitive.double, 1e-9, "PQ decode $e")
            }
        }

        f["wrap"]!!.jsonArray.forEach { item ->
            val c = item.jsonArray
            assertClose(ColourMath.wrap(c[0].jsonPrimitive.double), c[1].jsonPrimitive.double, 1e-12, "wrap")
        }

        val m709 = f["m709"]!!.jsonArray.map { vec3(it) }
        val inv = f["m709inv"]!!.jsonArray.map { vec3(it) }
        val p3 = f["p3"]!!.jsonArray.map { vec3(it) }
        val myP3 = ColourMath.rgbToXYZMatrix(ColourMath.Gamut.p3.primaries)
        for (r in 0 until 3) {
            assertClose(Vec3(ColourMath.m709[r][0], ColourMath.m709[r][1], ColourMath.m709[r][2]), m709[r], 1e-12, "M709")
            assertClose(Vec3(ColourMath.m709Inverse[r][0], ColourMath.m709Inverse[r][1], ColourMath.m709Inverse[r][2]), inv[r], 1e-12, "M709 inv")
            assertClose(Vec3(myP3[r][0], myP3[r][1], myP3[r][2]), p3[r], 1e-12, "P3")
        }

        assertEquals(2.0, pyRound(2.5), 0.0)
        assertEquals(4.0, pyRound(3.5), 0.0)
        assertEquals(-2.0, pyRound(-2.5), 0.0)
    }

    @Test
    fun sequencesMatchPython() {
        val f = loadFixture("sequences").jsonObject
        fun comparePatches(mine: List<Patch>, want: JsonArray, label: String) {
            assertEquals("$label count", want.size, mine.size)
            mine.zip(want).forEach { (p, item) ->
                val w = item.jsonObject
                assertEquals(label, w["id"]!!.jsonPrimitive.content, p.id)
                assertEquals("$label ${p.id} name", w["name"]!!.jsonPrimitive.content, p.name)
                assertEquals("$label ${p.id} kind", w["kind"]!!.jsonPrimitive.content, p.kind.name)
                assertClose(p.level, w["level"]?.jsonPrimitive?.doubleOrNull, 1e-12, "$label ${p.id} level")
                assertClose(p.hold, w["hold"]?.jsonPrimitive?.doubleOrNull ?: Patterns.HOLD, 1e-12, "$label ${p.id} hold")
                w["sig"]?.let { assertClose(p.signal ?: Vec3(-1.0, -1.0, -1.0), vec3(it), 1e-12, "$label ${p.id} sig") }
                w["nits"]?.let { assertClose(p.nits ?: Vec3(-1.0, -1.0, -1.0), vec3(it), 1e-9, "$label ${p.id} nits") }
            }
        }

        for (hdr in listOf(false, true)) {
            val w = f[if (hdr) "hdr" else "sdr"]!!.jsonObject
            val seq = Patterns.sequence(hdr)
            comparePatches(seq.patches, w["patches"]!!.jsonArray, if (hdr) "HDR" else "SDR")
            assertEquals(w["offsets"]!!.jsonArray.map { it.jsonPrimitive.double }, seq.offsets)
            assertEquals(w["video_length"]!!.jsonPrimitive.int, Patterns.videoLength(hdr))
            val finder = Patterns.finderSequence(hdr)
            comparePatches(finder.patches, w["finder"]!!.jsonArray, if (hdr) "HDR finder" else "SDR finder")
            assertEquals(w["finder_offsets"]!!.jsonArray.map { it.jsonPrimitive.double }, finder.offsets)
            assertEquals(w["quick_ids"]!!.jsonArray.map { it.jsonPrimitive.content }, Patterns.quickIDs(hdr))
            assertEquals(w["quick_offsets"]!!.jsonArray.map { it.jsonPrimitive.double }, Patterns.quickSequence(hdr).offsets)
        }
    }

    @Test
    fun analyseMatchesPython() {
        val cases = loadFixture("analyse").jsonArray
        for (item in cases) {
            val c = item.jsonObject
            val label = c["label"]?.jsonPrimitive?.content ?: "?"
            val hdr = c["hdr"]?.jsonPrimitive?.boolean ?: false
            val meas = json.decodeFromJsonElement<Measurements>(c["meas"]!!)
            val rep = Analysis.analyse(meas, hdr)
            val want = c["report"]!!.jsonObject
            val greys = want["greys"]!!.jsonArray
            assertEquals("$label greys", greys.size, rep.greys.size)
            rep.greys.zip(greys).forEach { (g, wi) ->
                val w = wi.jsonObject
                assertEquals(label, w["id"]!!.jsonPrimitive.content, g.id)
                assertClose(g.Y, w["Y"]!!.jsonPrimitive.double, 1e-9, "$label ${g.id} Y")
                assertClose(g.targetY, w["targetY"]!!.jsonPrimitive.double, 1e-9, "$label ${g.id} targetY")
                assertClose(g.bal, vec3(w["bal"]!!), 1e-9, "$label ${g.id} bal")
                assertClose(g.de, w["de"]!!.jsonPrimitive.double, 1e-9, "$label ${g.id} de")
                assertEquals("$label ${g.id} clipped", w["clipped"]!!.jsonPrimitive.boolean, g.clipped)
            }
            val cols = want["colours"]!!.jsonArray
            assertEquals("$label colours", cols.size, rep.colours.size)
            rep.colours.zip(cols).forEach { (col, wi) ->
                val w = wi.jsonObject
                assertEquals(label, w["name"]!!.jsonPrimitive.content, col.name)
                assertClose(col.sat, w["sat"]!!.jsonPrimitive.double, 1e-9, "$label ${col.name} sat")
                assertClose(col.hue, w["hue"]!!.jsonPrimitive.double, 1e-9, "$label ${col.name} hue")
                assertClose(col.lum, w["lum"]!!.jsonPrimitive.double, 1e-9, "$label ${col.name} lum")
                assertClose(col.de, w["de"]!!.jsonPrimitive.double, 1e-9, "$label ${col.name} de")
                assertClose(col.target, vec3(w["target"]!!), 1e-9, "$label ${col.name} target")
            }
            assertEquals("$label warnings", want["warnings"]!!.jsonArray.size, rep.warnings.size)
            assertClose(rep.drift, want["drift"]?.jsonPrimitive?.doubleOrNull, 1e-9, "$label drift")
            assertClose(rep.peak, want["peak"]?.jsonPrimitive?.doubleOrNull, 1e-9, "$label peak")
            assertClose(Analysis.greyAverage(rep, hdr), want["grey_avg"]?.jsonPrimitive?.doubleOrNull, 1e-9, "$label grey_avg")
            assertClose(Analysis.greyMax(rep, hdr), want["grey_max"]?.jsonPrimitive?.doubleOrNull, 1e-9, "$label grey_max")
            assertClose(Analysis.colourAverage(rep), want["colour_avg"]?.jsonPrimitive?.doubleOrNull, 1e-9, "$label colour_avg")
        }
    }

    @Test
    fun measurementsRoundTrip() {
        val m = Measurements()
        m["W0"] = Vec3(100.0, 105.0, 110.0)
        m.missed["G5"] = MissedPatch(name = "5% GREY", readings = listOf(5.9, 6.1), hold = 7.0)
        val encoded = json.encodeToString(Measurements.serializer(), m)
        val back = json.decodeFromString(Measurements.serializer(), encoded)
        assertEquals(m, back)
        val obj = json.parseToJsonElement(encoded).jsonObject
        assertTrue(obj["G5"] is JsonNull)
        assertNotNull(obj["_missed"])
    }

    @Test
    fun syncIsFoundAndEveryPatchMeasured() = runTest {
        for (hdr in listOf(false, true)) {
            val tv = SimTV(hdr, seed = 3L)
            val seq = Patterns.quickSequence(hdr)
            val meter = SimMeter(tv, seq, seed = 5L)
            val meas = Sweep.sweep(meter, seq)
            for (p in seq.patches) {
                assertNotNull("HDR=$hdr missing ${p.id}", meas[p.id])
            }
            assertTrue("HDR=$hdr out of order", !Sweep.outOfOrder(meas, hdr))
            val rep = Analysis.analyse(meas, hdr)
            assertTrue(abs(Analysis.greyAverage(rep, hdr)) >= 0.0)
        }
    }
}
