package com.slidebean.tvcalibrator.camera

import com.slidebean.calibrationkit.CameraProfile
import com.slidebean.calibrationkit.MeasureError
import com.slidebean.calibrationkit.Meter
import com.slidebean.calibrationkit.MeterClock
import com.slidebean.calibrationkit.MeterReading
import com.slidebean.calibrationkit.Vec3

class CameraXYZMeter(
    private val camera: CameraMeter,
    private val profile: CameraProfile,
    private val checkSettings: Boolean = true,
    private val panel: String? = null
) : Meter {
    override val integration: Double = 0.25
    override fun now(): Double = MeterClock.now()
    override suspend fun sleep(seconds: Double) = MeterClock.sleep(seconds)

    override suspend fun read(): MeterReading {
        val t0 = now()
        val (reading, problem) = camera.measure()
        val t1 = now()
        if (reading == null) {
            if (problem != null && problem.startsWith("Too bright")) {
                throw MeasureError.Message(problem)
            }
            MeterClock.sleep(0.3)
            return MeterReading(start = t0, end = now(), xyz = null)
        }
        val diffs = if (checkSettings) profile.camera.mismatches(reading.settings) else emptyList()
        if (diffs.isNotEmpty()) {
            throw MeasureError.Message(
                "The camera is running with different settings than its profile was trained with (${diffs.joinToString("; ")})."
            )
        }
        val rgb = Vec3(reading.rgb[0], reading.rgb[1], reading.rgb[2])
        return MeterReading(start = t0, end = t1, xyz = profile.xyz(rgb, panel))
    }
}
