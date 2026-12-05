package com.camerasettings.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.camerasettings.app.data.AppState
import com.camerasettings.app.logic.DofSim
import com.camerasettings.app.logic.Exposure
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

private data class Subject(val name: String, val heightM: Double)

private val subjects = listOf(
    Subject("Person", 1.8), Subject("Person at a desk", 1.35),
    Subject("Small dog", 0.5), Subject("Medium dog", 0.75), Subject("Large dog", 1.0),
)

private fun m(x: Double) = when {
    x.isInfinite() -> "∞"
    x >= 100 -> "${x.roundToInt()} m"
    x >= 10 -> String.format(Locale.US, "%.1f m", x)
    x >= 1 -> String.format(Locale.US, "%.2f m", x)
    else -> "${(x * 100).roundToInt()} cm"
}

private const val MIN_D = 0.25
private const val MAX_D = 60.0
private fun sliderToDistance(v: Float) = MIN_D * (MAX_D / MIN_D).pow(v.toDouble())
private fun distanceToSlider(d: Double) = (ln(d / MIN_D) / ln(MAX_D / MIN_D)).toFloat().coerceIn(0f, 1f)

/** Interactive depth-of-field + exposure simulator using only the user's own camera and lenses. */
@Composable
fun DofSimScreen(state: AppState, onBack: () -> Unit) {
    val body = state.camera
    val bag = state.lenses
    if (body == null || bag.isEmpty()) {
        Column(Modifier.padding(24.dp)) {
            BackBar("Depth of field", onBack)
            Text("Choose your camera and lenses first (More → My camera & lenses).")
        }
        return
    }
    val sensor = body.sensor
    var lensId by rememberSaveable { mutableStateOf(bag.first().id) }
    val lens = bag.firstOrNull { it.id == lensId } ?: bag.first()
    var focal by rememberSaveable(lens.id) { mutableIntStateOf(min(max(35, lens.minFocal), lens.maxFocal)) }
    val maxOpen = lens.apertureAt(focal)
    val apertures = Exposure.apertureStops.filter { it >= maxOpen - 0.05 && it <= 22.0 }
    var apIdx by rememberSaveable(lens.id) { mutableIntStateOf(0) }
    val n = apertures[apIdx.coerceIn(0, apertures.lastIndex)]
    var distSlider by rememberSaveable { mutableFloatStateOf(distanceToSlider(2.5)) }
    val distance = sliderToDistance(distSlider)
    var subjectIdx by rememberSaveable { mutableIntStateOf(0) }
    val subject = subjects[subjectIdx]
    val r = DofSim.compute(focal.toDouble(), n, distance, sensor)

    // light & exposure
    var video by rememberSaveable { mutableStateOf(false) }
    var sceneIdx by rememberSaveable { mutableIntStateOf(0) }
    val scene = DofSim.scenes[sceneIdx]
    var manual by rememberSaveable { mutableStateOf(false) }
    val shutters = DofSim.shutterSteps(body)
    var shIdx by rememberSaveable { mutableIntStateOf(shutters.indexOfFirst { it >= 1 / 250.0 }) }
    val isos = DofSim.isoSteps(body)
    var autoIso by rememberSaveable { mutableStateOf(true) }
    var isoIdx by rememberSaveable { mutableIntStateOf(0) }
    var wb by rememberSaveable { mutableStateOf("auto") }
    var nd by rememberSaveable { mutableIntStateOf(0) }
    var cpl by rememberSaveable { mutableStateOf(false) }
    var fps by rememberSaveable { mutableIntStateOf(25) }
    var mains by rememberSaveable { mutableIntStateOf(50) }

    val loss = DofSim.filterLoss(nd.toDouble(), cpl)
    val effectiveEv = scene.ev - loss
    // Choose shutter / ISO like the camera would.
    val shutter: Double
    val iso: Int
    var isoAtLimit = false
    if (video) {
        shutter = Exposure.nearestShutter(DofSim.rule180(fps))
        val need = 100 * 2.0.pow(effectiveEv.let { ev -> kotlin.math.log2(n * n / shutter) - ev })
        iso = if (autoIso) isos.minBy { abs(ln(it / need.coerceIn(100.0, isos.last().toDouble()))) } else isos[isoIdx.coerceIn(0, isos.lastIndex)]
        isoAtLimit = autoIso && need > isos.last() * 1.2
    } else if (manual) {
        shutter = shutters[shIdx.coerceIn(0, shutters.lastIndex)]
        val need = 100 * 2.0.pow(kotlin.math.log2(n * n / shutter) - effectiveEv)
        iso = if (autoIso) isos.minBy { abs(ln(it / need.coerceIn(100.0, isos.last().toDouble()))) } else isos[isoIdx.coerceIn(0, isos.lastIndex)]
        isoAtLimit = autoIso && need > isos.last() * 1.2
    } else {
        // Aperture priority: camera picks shutter (and ISO if auto, keeping the shutter handholdable).
        val safe = DofSim.shakeLimit(focal.toDouble(), sensor.crop) * if (lens.hasIs || body.ibis) 4 else 1
        var isoPick = if (autoIso) 100 else isos[isoIdx.coerceIn(0, isos.lastIndex)]
        var t = DofSim.shutterFor(effectiveEv, n, isoPick)
        if (autoIso) {
            while (t > safe && isoPick < isos.last()) { isoPick *= 2; t = DofSim.shutterFor(effectiveEv, n, isoPick) }
            isoAtLimit = t > safe && isoPick >= isos.last()
        }
        shutter = Exposure.nearestShutter(t.coerceIn(shutters.first(), 30.0))
        iso = isoPick
    }
    val exposureStops = effectiveEv - DofSim.ev(n, shutter, iso) // + = too bright
    val shakeLimit = DofSim.shakeLimit(focal.toDouble(), sensor.crop)
    val camK = DofSim.wbKelvin(wb, scene.kelvin, 5200)

    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { BackBar("Depth of field simulator", onBack) }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                ScreenTitle(
                    "What will be sharp?",
                    "Play with your ${body.name} and your own lenses: zoom, aperture and distance decide how much is sharp and how blurry the background gets.",
                )
            }
        }
        // ------------------------------------------------------------- monitor preview
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("What you see on the screen", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                MonitorPreview(
                    focal.toDouble(), n, distance, sensor, subject, r.fovDeg, scene,
                    exposureStops, scene.kelvin, camK, iso, shutter, video,
                )
                Text(
                    if (scene.indoor) "String lights ~2 m and a curtain ~4.5 m behind the ${subject.name.lowercase()}." else "String lights ~2 m and trees ~4.5 m behind the ${subject.name.lowercase()}.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // ------------------------------------------------------------- side view
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Seen from the side (drag to move the subject)", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                SideView(distance, r, subject, onDistance = { distSlider = distanceToSlider(it) })
            }
        }
        // ------------------------------------------------------------- results
        item {
            SectionCard(r.category, Modifier.padding(horizontal = 16.dp), container = MaterialTheme.colorScheme.primaryContainer, icon = Icons.Filled.CenterFocusStrong) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ValueTile("Sharp from", m(r.nearM), Modifier.weight(1f))
                    ValueTile("Sharp to", m(r.farM), Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ValueTile("Total depth", if (r.farM.isInfinite()) "∞" else m(r.totalM), Modifier.weight(1f))
                    ValueTile("Hyperfocal", m(r.hyperfocalM), Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (r.hyperfocalM <= MAX_D) "Focus at the hyperfocal distance and everything from half that distance (${m(r.hyperfocalM / 2)}) to the horizon is sharp."
                    else "The hyperfocal distance (${m(r.hyperfocalM)}) is very far away: choose a wider zoom or a bigger f-number for landscapes.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (r.hyperfocalM <= MAX_D) {
                    Spacer(Modifier.height(6.dp))
                    FilledTonalButton(onClick = { distSlider = distanceToSlider(r.hyperfocalM) }) { Text("Focus at hyperfocal") }
                }
            }
        }
        // ------------------------------------------------------------- controls
        item {
            SectionCard("Your lens", Modifier.padding(horizontal = 16.dp)) {
                if (bag.size > 1) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        bag.forEach { l -> FilterChip(l.id == lens.id, { lensId = l.id; apIdx = 0 }, label = { Text(l.name) }) }
                    }
                }
                if (lens.isZoom) {
                    Text("Zoom: $focal mm  (≈ ${(focal * sensor.crop).roundToInt()} mm full-frame look)", style = MaterialTheme.typography.labelLarge)
                    Slider(focal.toFloat(), { focal = it.roundToInt(); apIdx = 0.coerceAtLeast(apIdx) }, valueRange = lens.minFocal.toFloat()..lens.maxFocal.toFloat())
                } else {
                    Text("$focal mm  (≈ ${(focal * sensor.crop).roundToInt()} mm full-frame look)", style = MaterialTheme.typography.labelLarge)
                }
                Text("Aperture: ${Exposure.formatAperture(n)}" + if (apIdx == 0) "  (widest your lens opens here)" else "", style = MaterialTheme.typography.labelLarge)
                Slider(apIdx.toFloat().coerceAtMost(apertures.lastIndex.toFloat()), { apIdx = it.roundToInt() }, valueRange = 0f..max(1, apertures.lastIndex).toFloat(), steps = max(0, apertures.size - 2))
                if (n > r.diffractionF) Warn("Diffraction: above about ${Exposure.formatAperture(Exposure.nearestAperture(r.diffractionF))} your ${body.name} gets slightly softer overall.")
                Text("Focus distance: ${m(distance)}", style = MaterialTheme.typography.labelLarge)
                Slider(distSlider, { distSlider = it })
                Text("Subject", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    subjects.forEachIndexed { i, s -> FilterChip(subjectIdx == i, { subjectIdx = i }, label = { Text(s.name) }) }
                }
            }
        }
        item {
            SectionCard("Light & exposure", Modifier.padding(horizontal = 16.dp), icon = Icons.Filled.WbSunny) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!video, { video = false }, label = { Text("Photo") })
                    FilterChip(video, { video = true }, label = { Text("Video") })
                }
                Text("Light", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DofSim.scenes.forEachIndexed { i, s -> FilterChip(sceneIdx == i, { sceneIdx = i }, label = { Text(s.title) }) }
                }
                if (!video) {
                    Text("Mode", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!manual, { manual = false }, label = { Text("${body.brand.vocab.av} (aperture priority)") })
                        FilterChip(manual, { manual = true }, label = { Text("M (manual)") })
                    }
                    if (manual) {
                        Text("Shutter: ${Exposure.formatShutter(shutter)}", style = MaterialTheme.typography.labelLarge)
                        Slider(shIdx.toFloat(), { shIdx = it.roundToInt() }, valueRange = 0f..shutters.lastIndex.toFloat(), steps = shutters.size - 2)
                    }
                } else {
                    Text("Frame rate", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(24, 25, 30, 50, 60).forEach { f -> FilterChip(fps == f, { fps = f }, label = { Text("$f") }) }
                    }
                    Text("180° rule: shutter 1/${2 * fps} s for natural-looking motion.", style = MaterialTheme.typography.bodySmall)
                    Text("Mains electricity", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(mains == 50, { mains = 50 }, label = { Text("50 Hz (Europe, most of the world)") })
                        FilterChip(mains == 60, { mains = 60 }, label = { Text("60 Hz (Americas)") })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(autoIso, { autoIso = true }, label = { Text("Auto ISO") })
                    FilterChip(!autoIso, { autoIso = false; isoIdx = isos.indexOf(iso).coerceAtLeast(0) }, label = { Text("Fixed ISO") })
                }
                if (!autoIso) {
                    Text("ISO ${isos[isoIdx.coerceIn(0, isos.lastIndex)]}", style = MaterialTheme.typography.labelLarge)
                    Slider(isoIdx.toFloat(), { isoIdx = it.roundToInt() }, valueRange = 0f..isos.lastIndex.toFloat(), steps = isos.size - 2)
                }
                Text("White balance", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto" to "Auto", "daylight" to "Daylight", "cloudy" to "Cloudy", "tungsten" to "Tungsten").forEach { (k, l) ->
                        FilterChip(wb == k, { wb = k }, label = { Text(l) })
                    }
                }
                Text("Filters", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "None", 3 to "ND8 (3 stops)", 6 to "ND64 (6 stops)", 10 to "ND1000 (10 stops)").forEach { (k, l) ->
                        FilterChip(nd == k, { nd = k }, label = { Text(l) })
                    }
                    FilterChip(cpl, { cpl = !cpl }, label = { Text("Polariser (CPL)") })
                }
                if (loss > 0) Text("Light loss through filters: ${String.format(Locale.US, "%.1f", loss)} stops", style = MaterialTheme.typography.bodySmall)

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ValueTile("Aperture", Exposure.formatAperture(n), Modifier.weight(1f))
                    ValueTile("Shutter", Exposure.formatShutter(shutter), Modifier.weight(1f))
                    ValueTile("ISO", "$iso", Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        abs(exposureStops) < 0.5 -> "✅ Correctly exposed"
                        exposureStops > 0 -> "⚠️ Too bright by ${String.format(Locale.US, "%.1f", exposureStops)} stops"
                        else -> "⚠️ Too dark by ${String.format(Locale.US, "%.1f", -exposureStops)} stops"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (exposureStops > 0.5 && video) Warn("Too bright for the 180° rule: add an ND filter instead of a faster shutter.")
                if (!video && shutter > shakeLimit * (if (lens.hasIs || body.ibis) 4 else 1)) Warn("Risk of blur from shaky hands: faster than ${Exposure.formatShutter(Exposure.nearestShutter(shakeLimit))} is safe without stabilisation. Use a tripod or raise ISO.")
                if (isoAtLimit) Warn("Auto ISO is at its limit (${isos.last()}): the picture will be dark or need a slower shutter.")
                if (video && scene.indoor) DofSim.flickerFix(shutter, mains)?.let { Warn("Lamps may flicker on video ($mains Hz): use ${Exposure.formatShutter(it)} instead.") }
                if (video) Text("Your ${body.name} films Full HD up to 30 fps (60 fps at 720p) on most models; it has no Log profile.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            SectionCard("What it all means", Modifier.padding(horizontal = 16.dp), icon = Icons.Filled.Tv) {
                Bullets(
                    listOf(
                        "Nothing is perfectly sharp except the exact focus distance. Things in front and behind turn into tiny blur circles; while those are smaller than the 'circle of confusion' (${DofSim.coc(sensor)} mm on your sensor) they still look sharp.",
                        "Three things make the sharp zone thinner and the background blurrier: a smaller f-number, more zoom, and getting closer to the subject.",
                        "Distance matters most: twice as close gives roughly four times less depth of field.",
                        "Hyperfocal distance: focus there and everything from half that distance to infinity is sharp. Perfect for landscapes.",
                        "Background blur depends on how far the background is behind the subject: move your subject away from walls and trees.",
                        "Very big f-numbers (f/16–f/22) give more depth but diffraction makes the whole picture a little softer. f/8–f/11 is the sweet spot.",
                        "Your ${sensor.label} sensor gives more depth of field than full frame at the same framing; to blur the background, zoom in and open up.",
                    ),
                )
            }
        }
    }
}

@Composable
private fun Warn(text: String) {
    Text("⚠ $text", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
}

// =============================================================================== monitor preview

@Composable
private fun MonitorPreview(
    focal: Double, n: Double, distance: Double, sensor: com.camerasettings.app.data.SensorFormat,
    subject: Subject, fovDeg: Double, scene: DofSim.LightScene,
    exposureStops: Double, sceneK: Int, cameraK: Int, iso: Int, shutter: Double, video: Boolean,
) {
    val lightsBlur = DofSim.blurFraction(focal, n, distance, distance + 2.0, sensor)
    val treesBlur = DofSim.blurFraction(focal, n, distance, distance + 4.5, sensor)
    val night = scene.ev <= 7
    Box(Modifier.fillMaxWidth().aspectRatio(1.5f).clip(RoundedCornerShape(16.dp))) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val fieldH = { d: Double -> 2 * d * tan(Math.toRadians(fovDeg / 2)) }
            // sky / wall
            val (top, bottom) = skyColors(scene)
            drawRect(Brush.verticalGradient(listOf(top, bottom)), size = Size(w, h * 0.62f))
            drawRect(Brush.verticalGradient(listOf(groundColor(scene), groundColor(scene).copy(alpha = 1f).darken(0.6f)), startY = h * 0.62f), topLeft = Offset(0f, h * 0.62f), size = Size(w, h * 0.38f))
            // trees / curtain at distance + 4.5 m, blurred
            val treeScale = (3.5 / fieldH(distance + 4.5)).toFloat() * h
            val tb = treesBlur.toFloat() * h
            val treeColor = if (scene.indoor) Color(0xFF7A1F2B) else if (night) Color(0xFF13201A) else Color(0xFF3F6B3A)
            val horizon = h * 0.62f
            val tr = (treeScale * 0.3f).coerceIn(h * 0.12f, h * 0.38f)
            var x = -tr * 0.3f
            var i = 0
            while (x < w + tr) {
                drawBlurredCircle(treeColor, Offset(x, horizon - tr * (0.75f + (i % 2) * 0.25f)), tr, tb)
                x += tr * 1.6f; i++
            }
            // string lights at distance + 2 m: bokeh discs grow with blur
            val lb = lightsBlur.toFloat() * h
            val lightY = h * 0.3f
            val spacing = ((0.5 / fieldH(distance + 2.0)).toFloat() * h).coerceIn(22f, w / 7)
            var lx = spacing / 2
            var k = 0
            val colors = if (scene.id == "disco") listOf(Color(0xFFFF4FD8), Color(0xFF41E2FF), Color(0xFF7DFF6A), Color(0xFFFFD34D)) else listOf(Color(0xFFFFD98A))
            val alpha = if (night || scene.indoor) 0.95f else 0.7f
            while (lx < w) {
                val sag = (kotlin.math.sin(lx / w * Math.PI * 2).toFloat()) * h * 0.02f
                val c = colors[k % colors.size]
                val radius = max(2.5f, lb / 2)
                drawCircle(c.copy(alpha = alpha * min(1f, 6f / radius).coerceAtLeast(0.35f)), radius, Offset(lx, lightY + sag))
                lx += spacing; k++
            }
            // subject (sharp, in focus)
            val sh = ((subject.heightM / fieldH(distance)).toFloat() * h).coerceAtMost(h * 1.6f)
            val sw = sh * if (subject.name.contains("dog")) 1.2f else 0.34f
            // Zoomed in close: frame head and shoulders, like a real portrait.
            val base = if (sh > h * 0.9f) h * 0.06f + sh else h * 0.97f
            drawSubject(subject, Offset(w * 0.5f, base), sw, sh)
            // exposure: brighten / darken
            if (exposureStops > 0) drawRect(Color.White.copy(alpha = min(0.85f, (1 - 1 / 2.0.pow(exposureStops)).toFloat())))
            else if (exposureStops < 0) drawRect(Color.Black.copy(alpha = min(0.92f, (1 - 2.0.pow(exposureStops)).toFloat())))
            // white balance cast: scene light warmer than camera setting = orange, cooler = blue
            val cast = (ln(cameraK.toDouble() / sceneK)).toFloat()
            if (abs(cast) > 0.03f) drawRect((if (cast > 0) Color(0xFFFF9A3C) else Color(0xFF4A7BFF)).copy(alpha = min(0.35f, abs(cast) * 0.8f)))
            // noise at high ISO
            if (iso >= 1600) {
                val rnd = java.util.Random(7)
                val dots = ((iso / 1600.0) * 900).toInt().coerceAtMost(6000)
                repeat(dots) { drawCircle(Color.White.copy(alpha = 0.09f), 1.2f, Offset(rnd.nextFloat() * w, rnd.nextFloat() * h)) }
            }
        }
        Text(
            (if (video) "● REC  " else "") + "${Exposure.formatAperture(n)}  ${Exposure.formatShutter(shutter)}  ISO $iso",
            style = MaterialTheme.typography.labelMedium, color = Color.White,
            modifier = Modifier.padding(10.dp).clip(RoundedCornerShape(8.dp)).then(Modifier),
        )
    }
}

private fun Color.darken(f: Float) = Color(red * f, green * f, blue * f, alpha)

private fun skyColors(s: DofSim.LightScene): Pair<Color, Color> = when (s.id) {
    "summer" -> Color(0xFF5D93D6) to Color(0xFFCFE2F2)
    "spring" -> Color(0xFF86B2E0) to Color(0xFFDFE8EE)
    "autumn" -> Color(0xFF8AA9C8) to Color(0xFFE6DCCB)
    "winter" -> Color(0xFFA9C2DC) to Color(0xFFEEF3F7)
    "overcast" -> Color(0xFFA7ADB3) to Color(0xFFD5D8DA)
    "golden" -> Color(0xFF8FA6C9) to Color(0xFFF6D2A4)
    "blue" -> Color(0xFF1F3C78) to Color(0xFF6A86B8)
    "night" -> Color(0xFF080C1C) to Color(0xFF1C2238)
    "hall" -> Color(0xFF6B5444) to Color(0xFFA8876B)
    else -> Color(0xFF1A1426) to Color(0xFF33264A)
}

private fun groundColor(s: DofSim.LightScene): Color = when (s.id) {
    "winter" -> Color(0xFFF4F6F8)
    "autumn" -> Color(0xFFA08A4E)
    "blue", "night" -> Color(0xFF1A1F1A)
    "hall" -> Color(0xFF8A6A4C)
    "disco" -> Color(0xFF2A2230)
    else -> Color(0xFF7D9A5B)
}

/** A soft circle: approximate gaussian blur by stacking translucent discs. */
private fun DrawScope.drawBlurredCircle(color: Color, center: Offset, radius: Float, blur: Float) {
    if (blur < 1.5f) { drawCircle(color, radius, center); return }
    val layers = 6
    for (j in layers downTo 1) {
        val rr = radius + blur * j / layers
        drawCircle(color.copy(alpha = 1f / layers * 1.3f), rr, center)
    }
    drawCircle(color.copy(alpha = 0.25f), radius, center)
}

private fun DrawScope.drawSubject(s: Subject, foot: Offset, w: Float, h: Float) {
    val c = Color(0xFF2B2B33)
    if (s.name.contains("dog")) {
        val bodyH = h * 0.45f
        drawRoundRect(c, Offset(foot.x - w * 0.4f, foot.y - h * 0.75f), Size(w * 0.75f, bodyH), androidx.compose.ui.geometry.CornerRadius(bodyH / 2))
        drawCircle(c, h * 0.22f, Offset(foot.x + w * 0.38f, foot.y - h * 0.82f))
        for (dx in listOf(-0.32f, -0.15f, 0.12f, 0.28f)) drawRect(c, Offset(foot.x + w * dx, foot.y - h * 0.35f), Size(w * 0.07f, h * 0.35f))
    } else {
        val head = h * 0.065f
        drawCircle(Color(0xFF3A2A22), head * 1.08f, Offset(foot.x, foot.y - h + head * 0.95f))
        drawCircle(Color(0xFFE0B49A), head, Offset(foot.x, foot.y - h + head * 1.1f))
        val p = Path().apply {
            moveTo(foot.x - w * 0.5f, foot.y)
            lineTo(foot.x - w * 0.42f, foot.y - h * 0.8f)
            quadraticTo(foot.x - w * 0.4f, foot.y - h * 0.86f, foot.x - w * 0.12f, foot.y - h * 0.86f)
            lineTo(foot.x + w * 0.12f, foot.y - h * 0.86f)
            quadraticTo(foot.x + w * 0.4f, foot.y - h * 0.86f, foot.x + w * 0.42f, foot.y - h * 0.8f)
            lineTo(foot.x + w * 0.5f, foot.y)
            close()
        }
        drawPath(p, Color(0xFF2E5C8A))
    }
}

// =============================================================================== side view

@Composable
private fun SideView(distance: Double, r: DofSim.Result, subject: Subject, onDistance: (Double) -> Unit) {
    val range = (max(distance * 2.2, 6.0)).coerceAtMost(MAX_D)
    val zone = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.onSurfaceVariant
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    val hyper = MaterialTheme.colorScheme.tertiary
    Canvas(
        Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(16.dp))
            .pointerInput(range) {
                detectTapGestures { o -> onDistance(((o.x - 40f) / (size.width - 50f) * range).coerceIn(MIN_D, MAX_D)) }
            }
            .pointerInput(range) {
                detectHorizontalDragGestures { change, _ -> change.consume(); onDistance(((change.position.x - 40f) / (size.width - 50f) * range).coerceIn(MIN_D, MAX_D)) }
            },
    ) {
        drawRect(bg)
        val x0 = 40f
        val sx = { d: Double -> x0 + (d / range).toFloat() * (size.width - 50f) }
        val ground = size.height * 0.85f
        drawLine(line, Offset(0f, ground), Offset(size.width, ground), 2f)
        // field of view cone
        val camY = ground - size.height * 0.35f
        val half = tan(Math.toRadians(r.fovDeg / 2)).toFloat()
        val far = size.width
        val pxPerM = (size.width - 50f) / range.toFloat()
        drawLine(line.copy(alpha = 0.5f), Offset(x0, camY), Offset(far, camY - (far - x0) * half), 2f)
        drawLine(line.copy(alpha = 0.5f), Offset(x0, camY), Offset(far, camY + (far - x0) * half), 2f)
        // sharp zone
        val nx = sx(r.nearM)
        val fx = if (r.farM.isInfinite()) size.width else min(size.width, sx(r.farM))
        drawRect(zone.copy(alpha = 0.22f), Offset(nx, 0f), Size(max(2f, fx - nx), ground))
        drawLine(zone, Offset(nx, 0f), Offset(nx, ground), 3f)
        if (!r.farM.isInfinite() && fx < size.width) drawLine(zone, Offset(fx, 0f), Offset(fx, ground), 3f)
        // hyperfocal marker
        if (r.hyperfocalM < range) {
            val hx = sx(r.hyperfocalM)
            drawLine(hyper, Offset(hx, 0f), Offset(hx, ground), 2f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
        }
        // camera
        drawRect(Color(0xFF2B2B33), Offset(x0 - 28f, camY - 12f), Size(28f, 24f))
        drawRect(Color(0xFF2B2B33), Offset(x0 - 4f, camY - 7f), Size(10f, 14f))
        // subject
        val subjH = (subject.heightM.toFloat() * pxPerM).coerceIn(8f, ground - 6f)
        val subX = sx(distance)
        drawRoundRect(Color(0xFF2E5C8A), Offset(subX - subjH * 0.12f, ground - subjH), Size(subjH * 0.24f, subjH), androidx.compose.ui.geometry.CornerRadius(subjH * 0.08f))
        drawLine(zone, Offset(subX, 0f), Offset(subX, ground), 1.5f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
        // ticks every metre-ish
        val step = when { range <= 8 -> 1.0; range <= 20 -> 2.0; else -> 10.0 }
        var t = step
        while (t < range) { val tx = sx(t); drawLine(line, Offset(tx, ground), Offset(tx, ground + 8f), 2f); t += step }
        drawRect(line.copy(alpha = 0.2f), style = Stroke(1f))
    }
    Text(
        "Blue band = sharp zone · dashed orange line = hyperfocal distance · marks every ${if (range <= 8) "1 m" else if (range <= 20) "2 m" else "10 m"}",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
