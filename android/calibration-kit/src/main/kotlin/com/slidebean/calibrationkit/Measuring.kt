package com.slidebean.calibrationkit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.max
import kotlin.math.min

@Serializable
data class MissedPatch(
    val name: String,
    @SerialName("readings_s") val readings: List<Double>,
    @SerialName("hold_s") val hold: Double
)

object MeasurementsSerializer : KSerializer<Measurements> {
    private val mapDescriptor = JsonObject.serializer().descriptor
    override val descriptor: SerialDescriptor = mapDescriptor

    override fun serialize(encoder: Encoder, value: Measurements) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: error("MeasurementsSerializer only supports JSON")
        val obj = buildJsonObject {
            for ((k, v) in value.values) {
                put(k, jsonEncoder.json.encodeToJsonElement(Vec3Serializer, v))
            }
            for (k in value.missed.keys) {
                if (k !in value.values) {
                    put(k, JsonNull)
                }
            }
            if (value.missed.isNotEmpty()) {
                put("_missed", jsonEncoder.json.encodeToJsonElement(value.missed))
            }
        }
        jsonEncoder.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): Measurements {
        val jsonDecoder = decoder as? JsonDecoder
            ?: error("MeasurementsSerializer only supports JSON")
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject
            ?: error("Expected JSON object for Measurements")
        val values = linkedMapOf<String, Vec3>()
        var missed = linkedMapOf<String, MissedPatch>()
        for ((k, elem) in obj) {
            if (k == "_missed") {
                missed = LinkedHashMap(jsonDecoder.json.decodeFromJsonElement<Map<String, MissedPatch>>(elem))
            } else if (elem is JsonArray && elem.size == 3) {
                val x = elem[0].jsonPrimitive.doubleOrNull
                val y = elem[1].jsonPrimitive.doubleOrNull
                val z = elem[2].jsonPrimitive.doubleOrNull
                if (x != null && y != null && z != null) {
                    values[k] = Vec3(x, y, z)
                }
            }
        }
        return Measurements(values = values, missed = missed)
    }
}

@Serializable(with = MeasurementsSerializer::class)
data class Measurements(
    val values: MutableMap<String, Vec3> = linkedMapOf(),
    val missed: MutableMap<String, MissedPatch> = linkedMapOf()
) {
    operator fun get(id: String): Vec3? = values[id]
    operator fun set(id: String, v: Vec3?) {
        if (v == null) values.remove(id) else values[id] = v
    }
}

data class MeterReading(
    val start: Double,
    val end: Double,
    val xyz: Vec3?
)

interface Meter {
    fun now(): Double
    suspend fun sleep(seconds: Double)
    suspend fun read(): MeterReading
    val integration: Double
}

object MeterClock {
    private val t0 = System.nanoTime()
    fun now(): Double = (System.nanoTime() - t0) / 1_000_000_000.0
    suspend fun sleep(seconds: Double) {
        if (seconds > 0.0) {
            delay((seconds * 1000.0).toLong())
        }
    }
}

sealed class MeasureError(message: String) : Exception(message) {
    class NoSync : MeasureError(
        "No sync flashes seen. Check the camera is pointed at the centre of the screen and the video is playing from the start."
    )

    class OutOfOrder : MeasureError(
        "The greys came in out of order, so the camera and the video got out of step. Start the measurement, then play the video from the very beginning."
    )

    class Message(msg: String) : MeasureError(msg)
}

sealed interface SweepEvent {
    data object Waiting : SweepEvent
    data class Reading(val y: Double?) : SweepEvent
    data object Synced : SweepEvent
    data class PatchStart(val index: Int, val id: String, val name: String) : SweepEvent
    data class PatchDone(val index: Int, val id: String, val name: String, val xyz: Vec3?) : SweepEvent
}

object Sweep {
    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return s[s.size / 2]
    }

    private fun neutral(v: Vec3, limit: Double = 0.05): Boolean =
        v.y > 0.0 && ColourMath.polar(ColourMath.xyzToXY(v)).r < limit

    private class Run(
        val ys: MutableList<Double> = mutableListOf(),
        val ts: MutableList<Double> = mutableListOf(),
        val xyz: MutableList<Vec3> = mutableListOf()
    )

    suspend fun findSync(
        meter: Meter,
        timeout: Double = 240.0,
        onEvent: ((SweepEvent) -> Unit)? = null
    ): Double {
        onEvent?.invoke(SweepEvent.Waiting)
        val tStart = meter.now()
        val runs = mutableListOf<Run>()
        while (meter.now() - tStart < timeout) {
            currentCoroutineContext().ensureActive()
            val r = meter.read()
            val xyz = r.xyz
            if (xyz == null) {
                onEvent?.invoke(SweepEvent.Reading(null))
                continue
            }
            val t = r.end - meter.integration
            val y = max(xyz.y, 1e-4)
            onEvent?.invoke(SweepEvent.Reading(xyz.y))
            val last = runs.lastOrNull()
            if (last != null && 1.0 / 1.6 < y / median(last.ys) && y / median(last.ys) < 1.6) {
                last.ys.add(y)
                last.ts.add(t)
                last.xyz.add(xyz)
            } else {
                runs.add(Run(mutableListOf(y), mutableListOf(t), mutableListOf(xyz)))
            }
            if (runs.size > 10) runs.subList(0, runs.size - 10).clear()

            val clean = mutableListOf<Run>()
            for (i in runs.indices) {
                val run = runs[i]
                if (i > 0 && i < runs.size - 1 && run.ys.size == 1) {
                    val a = median(runs[i - 1].ys)
                    val b = run.ys[0]
                    val c = median(runs[i + 1].ys)
                    if (min(a, c) < b && b < max(a, c)) continue
                }
                clean.add(run)
            }
            if (clean.size < 3) continue
            val h1Run = clean[clean.size - 3]
            val lRun = clean[clean.size - 2]
            val h2Run = clean[clean.size - 1]
            val h1 = median(h1Run.ys)
            val l = median(lRun.ys)
            val h2 = median(h2Run.ys)
            if (h1 / l !in 2.0..40.0 || h2 / l !in 1.6..40.0 || h1 / h2 <= 0.3 || h1 / h2 >= 3.5) continue
            if (!listOf(h1Run, lRun, h2Run).all { neutral(it.xyz[it.xyz.size / 2]) }) continue

            val fallLo = h1Run.ts.last()
            val fallHi = lRun.ts.first()
            val riseLo = lRun.ts.last()
            val riseHi = h2Run.ts.first()
            val tol = 0.6
            if (riseLo - fallHi - tol > Patterns.SYNC_HOLD || Patterns.SYNC_HOLD > riseHi - fallLo + tol) continue
            val lo = max(riseLo, fallLo + Patterns.SYNC_HOLD)
            val hi = min(riseHi, fallHi + Patterns.SYNC_HOLD)
            val est = if (lo <= hi) (lo + hi) / 2.0 else (riseLo + riseHi) / 2.0
            onEvent?.invoke(SweepEvent.Synced)
            return est
        }
        throw MeasureError.NoSync()
    }

    suspend fun sweep(
        meter: Meter,
        sequence: PatternSequence,
        onEvent: ((SweepEvent) -> Unit)? = null
    ): Measurements {
        val tSeq = findSync(meter, onEvent = onEvent)
        val offsets = sequence.offsets
        val meas = Measurements()
        for ((i, p) in sequence.patches.withIndex()) {
            val start = tSeq + offsets[i]
            val end = start + p.hold
            onEvent?.invoke(SweepEvent.PatchStart(i, p.id, p.name))
            while (meter.now() < start + 1.2) {
                currentCoroutineContext().ensureActive()
                meter.sleep(min(0.25, start + 1.2 - meter.now()))
            }
            val vals = mutableListOf<Vec3>()
            val tries = mutableListOf<Double>()
            while (meter.now() < end - 1.0) {
                currentCoroutineContext().ensureActive()
                val r = meter.read()
                tries.add(pyRound(r.end - r.start, 1))
                onEvent?.invoke(SweepEvent.Reading(r.xyz?.y))
                val xyz = r.xyz
                if (xyz == null || r.start < start + 0.5) continue
                if (r.end - meter.integration <= end - 0.15) {
                    vals.add(xyz)
                }
                if (r.end + (r.end - r.start) > end - 0.6) break
            }
            if (vals.isEmpty()) {
                meas.missed[p.id] = MissedPatch(name = p.name, readings = tries, hold = p.hold)
            } else {
                var sum = Vec3.ZERO
                for (v in vals) sum += v
                meas[p.id] = sum / vals.size.toDouble()
            }
            onEvent?.invoke(SweepEvent.PatchDone(i, p.id, p.name, meas[p.id]))
        }
        return meas
    }

    fun outOfOrder(meas: Measurements, hdr: Boolean): Boolean {
        val ys = Patterns.sequence(hdr).patches.filter { it.kind == PatchKind.grey }.mapNotNull { meas[it.id]?.y }
        return ys.zipWithNext().any { (a, b) -> b < a * 0.8 }
    }
}
