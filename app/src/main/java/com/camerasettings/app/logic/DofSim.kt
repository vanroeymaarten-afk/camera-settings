package com.camerasettings.app.logic

import com.camerasettings.app.data.CameraBody
import com.camerasettings.app.data.SensorFormat
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Depth-of-field and exposure simulator maths (same model as the interactive
 * depth-of-field explainer at jherr.github.io/depth-of-field), limited to the
 * user's own camera and lenses.
 */
object DofSim {

    /** Circle of confusion (mm) and sensor height (mm) per sensor format. */
    fun coc(s: SensorFormat): Double = when (s) {
        SensorFormat.FULL_FRAME -> 0.029
        SensorFormat.APS_C -> 0.019
        SensorFormat.APS_C_CANON -> 0.018
        SensorFormat.MFT -> 0.015
        SensorFormat.ONE_INCH -> 0.011
        SensorFormat.MEDIUM -> sqrt(43.8 * 43.8 + 32.9 * 32.9) / 1500
    }

    fun sensorHeight(s: SensorFormat): Double = when (s) {
        SensorFormat.FULL_FRAME -> 24.0
        SensorFormat.APS_C -> 15.6
        SensorFormat.APS_C_CANON -> 14.9
        SensorFormat.MFT -> 13.0
        SensorFormat.ONE_INCH -> 8.8
        SensorFormat.MEDIUM -> 32.9
    }

    data class Result(
        val nearM: Double,
        /** Infinity when everything to the horizon is sharp. */
        val farM: Double,
        val totalM: Double,
        val hyperfocalM: Double,
        val category: String,
        /** Above this f-number diffraction starts to soften the image on this sensor. */
        val diffractionF: Double,
        /** Vertical field of view in degrees. */
        val fovDeg: Double,
    )

    /** f = focal length (mm), n = f-number, s = focus distance (m). */
    fun compute(focalMm: Double, n: Double, distanceM: Double, sensor: SensorFormat): Result {
        val c = coc(sensor)
        val s = distanceM * 1000
        val f = focalMm
        val h = f + f * f / (n * c)
        val near = h * s / (h + (s - f))
        val farRaw = h * s / (h - (s - f))
        val far = if (s >= h || farRaw <= 0) Double.POSITIVE_INFINITY else farRaw
        val total = far - near
        val totalFeet = total / 304.8
        val category = when {
            totalFeet < 0.5 -> "Macro / product"
            totalFeet < 3 -> "Portrait"
            totalFeet < 10 -> "Group / event"
            totalFeet < 30 -> "Street / architecture"
            else -> "Landscape"
        }
        val fov = Math.toDegrees(2 * atan(sensorHeight(sensor) / 2 / f))
        return Result(near / 1000, far / 1000, total / 1000, h / 1000, category, c / 0.001342, fov)
    }

    /**
     * Diameter of the blur circle (mm, on the sensor) of an object at [objectM] metres when focused at
     * [focusM]. 0 when it is still within the circle of confusion (= looks sharp).
     */
    fun blurDiscMm(focalMm: Double, n: Double, focusM: Double, objectM: Double, sensor: SensorFormat): Double {
        val s = focusM * 1000
        val d = objectM * 1000
        if (s <= focalMm) return 0.0
        val b = focalMm * focalMm * abs(d - s) / (n * d * (s - focalMm))
        return if (b <= coc(sensor)) 0.0 else b
    }

    /** Blur as a fraction of the picture height (what you see on the monitor). */
    fun blurFraction(focalMm: Double, n: Double, focusM: Double, objectM: Double, sensor: SensorFormat): Double =
        min(blurDiscMm(focalMm, n, focusM, objectM, sensor) / sensorHeight(sensor), 0.4)

    // ------------------------------------------------------------------ light & exposure

    data class LightScene(val id: String, val title: String, val ev: Double, val kelvin: Int, val indoor: Boolean = false)

    val scenes = listOf(
        LightScene("summer", "Summer – midday sun", 15.0, 5500),
        LightScene("spring", "Spring", 14.0, 5600),
        LightScene("autumn", "Autumn", 13.0, 5000),
        LightScene("winter", "Winter – snow", 15.0, 6800),
        LightScene("overcast", "Overcast", 12.0, 6500),
        LightScene("golden", "Golden hour", 11.0, 3500),
        LightScene("blue", "Blue hour", 7.0, 9000),
        LightScene("night", "Night – string lights", 4.0, 3000),
        LightScene("hall", "Wedding hall", 7.0, 3200, indoor = true),
        LightScene("disco", "Party / disco lights", 5.0, 4000, indoor = true),
    )

    /** EV (at ISO 100) of the settings. */
    fun ev(n: Double, t: Double, iso: Int) = log2(n * n / t) - log2(iso / 100.0)

    /** Shutter time for a correct exposure. */
    fun shutterFor(sceneEv: Double, n: Double, iso: Int) = n * n / 2.0.pow(sceneEv + log2(iso / 100.0))

    fun isoSteps(body: CameraBody): List<Int> = listOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200).filter { it <= maxIso(body) }

    /** Highest ISO the camera offers (not counting expansion). */
    fun maxIso(body: CameraBody): Int = when {
        body.maxGoodIso <= 1600 -> 6400
        body.maxGoodIso <= 3200 -> 12800
        body.maxGoodIso <= 6400 -> 25600
        else -> 51200
    }

    /** Fastest shutter speed: 1/4000 s for consumer DSLRs and compacts, else 1/8000 s. */
    fun fastestShutter(body: CameraBody): Double =
        if ((!body.mirrorless && body.sensor != SensorFormat.FULL_FRAME) || body.fixedLens != null) 1 / 4000.0 else 1 / 8000.0

    fun shutterSteps(body: CameraBody): List<Double> =
        listOf(1 / 8000.0, 1 / 4000.0, 1 / 2000.0, 1 / 1000.0, 1 / 500.0, 1 / 250.0, 1 / 125.0, 1 / 60.0, 1 / 30.0, 1 / 15.0, 1 / 8.0, 1 / 4.0, 1 / 2.0, 1.0, 2.0, 4.0, 8.0, 15.0, 30.0)
            .filter { it >= fastestShutter(body) * 0.99 }

    /** The camera's white balance (Kelvin) for a mode. Auto corrects 75% of the way to 5200 K. */
    fun wbKelvin(mode: String, sceneK: Int, manualK: Int): Int = when (mode) {
        "daylight" -> 5500
        "cloudy" -> 6500
        "tungsten" -> 3200
        "kelvin" -> manualK
        else -> (5200 + (sceneK - 5200) * 0.75).toInt()
    }

    /** Light lost through filters, in stops. */
    fun filterLoss(ndStops: Double, cpl: Boolean): Double = ndStops + if (cpl) 1.5 else 0.0

    /** Slowest safe handheld shutter (1 / full-frame-equivalent focal length), before stabilisation. */
    fun shakeLimit(focalMm: Double, crop: Double) = 1.0 / (focalMm * crop)

    /** 180° rule for video: shutter = 1 / (2 × frame rate). */
    fun rule180(fps: Int) = 1.0 / (2 * fps)

    /**
     * Flicker under artificial light: the shutter should be a whole number of light pulses
     * (mains frequency × 2). Returns a better shutter if the current one would flicker.
     */
    fun flickerFix(shutter: Double, mainsHz: Int): Double? {
        val pulse = 1.0 / (2 * mainsHz)
        if (shutter < pulse * 0.99) return pulse
        val k = shutter / pulse
        return if (abs(k - Math.round(k)) < 0.05) null else max(1L, Math.round(k)) * pulse
    }
}
