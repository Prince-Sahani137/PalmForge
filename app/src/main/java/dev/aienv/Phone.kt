package dev.aienv

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** One reading of the phone's sensors and resources. Null fields mean the device did not report that value. */
data class PhoneSnapshot(
    val batteryPercent: Int?, val charging: Boolean, val tempC: Float?, val currentMa: Float?,
    val memFree: Long, val memTotal: Long, val storageFree: Long, val storageTotal: Long,
    val load1: Float?, val cpuCores: Int, val avgFreqMhz: Int?,
    val network: String, val uptimeSec: Long?, val device: String, val android: String,
) {
    val memUsedFraction: Float get() = if (memTotal > 0) (memTotal - memFree).toFloat() / memTotal else 0f
    val storageUsedFraction: Float get() = if (storageTotal > 0) (storageTotal - storageFree).toFloat() / storageTotal else 0f
    /** 1-minute load average as a share of the core count. */
    val loadPercent: Float? get() = load1?.let { (it / cpuCores.coerceAtLeast(1) * 100f).coerceIn(0f, 100f) }
}

fun formatUptime(seconds: Long): String {
    if (seconds < 0) return "—"
    val days = seconds / 86_400
    val hours = (seconds % 86_400) / 3_600
    val minutes = (seconds % 3_600) / 60
    return when {
        days > 0 -> "${days}d ${hours}h"
        hours > 0 -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}

fun parseLoadAverage(text: String): Float? =
    text.trim().split(Regex("\\s+")).firstOrNull()?.toFloatOrNull()?.takeIf { it >= 0f }

/** Average of the per-core frequencies reported in kHz, converted to MHz. */
fun averageCpuMhz(khz: List<Long>): Int? {
    val ok = khz.filter { it > 0 }
    if (ok.isEmpty()) return null
    return (ok.average() / 1000.0).roundToInt()
}

/** Padded low/high values for a chart, with at least [minSpan] between them so flat lines stay visible. */
fun chartRange(values: List<Float>, minSpan: Float = 1f): Pair<Float, Float> {
    if (values.isEmpty()) return 0f to 1f
    var lo = values.min()
    var hi = values.max()
    if (hi - lo < minSpan) {
        val mid = (hi + lo) / 2f
        lo = mid - minSpan / 2f
        hi = mid + minSpan / 2f
    }
    val pad = (hi - lo) * 0.12f
    return (lo - pad) to (hi + pad)
}

/** Reads battery, memory, storage, CPU frequency, load average and uptime. Safe to call from any thread. */
fun readPhoneSnapshot(context: Context): PhoneSnapshot {
    val mem = ActivityManager.MemoryInfo()
    runCatching { (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mem) }
    val disk = runCatching { StatFs(context.filesDir.path) }.getOrNull()
    val battery = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    var percent: Int? = if (level >= 0 && scale > 0) level * 100 / scale else null
    if (percent == null) {
        percent = runCatching {
            (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrNull()?.takeIf { it in 0..100 }
    }
    val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL ||
        (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
    val currentMa = runCatching {
        val v = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (v == Int.MIN_VALUE || abs(v) < 50_000 || abs(v) > 20_000_000) null else abs(v) / 1000f
    }.getOrNull()
    val cores = Runtime.getRuntime().availableProcessors()
    val freqs = (0 until cores).mapNotNull { i ->
        runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq").readText().trim().toLongOrNull() }.getOrNull()
    }
    val load = runCatching { parseLoadAverage(File("/proc/loadavg").readText()) }.getOrNull()
    val uptime = runCatching {
        File("/proc/uptime").readText().trim().substringBefore(' ').toDoubleOrNull()?.toLong()
    }.getOrNull()
    return PhoneSnapshot(
        batteryPercent = percent, charging = charging,
        tempC = if (temp > 0) temp / 10f else null, currentMa = currentMa,
        memFree = mem.availMem, memTotal = mem.totalMem,
        storageFree = disk?.availableBytes ?: 0L, storageTotal = disk?.totalBytes ?: 0L,
        load1 = load, cpuCores = cores, avgFreqMhz = averageCpuMhz(freqs),
        network = runCatching { Device.networkSummary(context) }.getOrDefault("Unknown"),
        uptimeSec = uptime, device = "${Build.MANUFACTURER} ${Build.MODEL}",
        android = DeviceFormat.androidLabel(Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
    )
}

@Composable
private fun batteryColor(percent: Int?): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        percent == null -> colors.onSurfaceVariant
        percent <= 15 -> colors.error
        percent <= 35 -> warningColor()
        else -> colors.primary
    }
}

/** Circular progress arc, open at the bottom, with composable content in the middle. */
@Composable
private fun RingGauge(
    progress: Float?, color: Color, size: Dp, stroke: Dp, content: @Composable BoxScope.() -> Unit,
) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = stroke.toPx()
            val inset = sw / 2f
            val arcSize = Size(this.size.width - sw, this.size.height - sw)
            drawArc(track, startAngle = 135f, sweepAngle = 270f, useCenter = false,
                topLeft = Offset(inset, inset), size = arcSize, style = Stroke(sw, cap = StrokeCap.Round))
            if (progress != null) {
                val p = progress.coerceIn(0f, 1f)
                drawArc(color, startAngle = 135f, sweepAngle = 270f * p, useCenter = false,
                    topLeft = Offset(inset, inset), size = arcSize, style = Stroke(sw, cap = StrokeCap.Round))
            }
        }
        content()
    }
}

/** Filled line chart for a short series of live readings. */
@Composable
private fun Sparkline(values: List<Float>, color: Color, range: Pair<Float, Float>, modifier: Modifier = Modifier) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val dotBackground = MaterialTheme.colorScheme.surfaceContainerLow
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        for (i in 1..3) {
            val y = h * i / 4f
            drawLine(grid.copy(alpha = 0.5f), Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
        }
        if (values.size < 2) return@Canvas
        val (lo, hi) = range
        val span = (hi - lo).takeIf { it > 0f } ?: 1f
        fun x(i: Int) = w * i / (values.size - 1).toFloat()
        fun y(v: Float) = h - ((v - lo) / span).coerceIn(0f, 1f) * h
        val line = Path().apply {
            moveTo(x(0), y(values[0]))
            for (i in 1 until values.size) {
                val px = x(i)
                val py = y(values[i])
                val prevY = y(values[i - 1])
                val cx = (x(i - 1) + px) / 2f
                cubicTo(cx, prevY, cx, py, px, py)
            }
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0f)), startY = 0f, endY = h))
        drawPath(line, color = color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(dotBackground, radius = 5.dp.toPx(), center = Offset(x(values.lastIndex), y(values.last())))
        drawCircle(color, radius = 3.dp.toPx(), center = Offset(x(values.lastIndex), y(values.last())))
    }
}

@Composable
private fun StatChip(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.clip(RoundedCornerShape(10.dp)).background(colors.surfaceContainer).padding(horizontal = 8.dp, vertical = 5.dp)) {
        Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontSize = 10.sp)
        Text(value, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun UsageRing(title: String, fraction: Float, color: Color, free: String, total: String) {
    val colors = MaterialTheme.colorScheme
    Text(title, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        RingGauge(progress = fraction, color = color, size = 108.dp, stroke = 9.dp) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${(fraction * 100).roundToInt()}%", style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                Text("used", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontSize = 10.sp)
            }
        }
    }
    Text("$free free", style = MaterialTheme.typography.bodySmall)
    Text("of $total", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Phone() {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var snap by remember { mutableStateOf(readPhoneSnapshot(context)) }
    var histMem by remember { mutableStateOf(listOf<Float>()) }
    var histLoad by remember { mutableStateOf(listOf<Float>()) }
    var histTemp by remember { mutableStateOf(listOf<Float>()) }
    var metric by remember { mutableStateOf(0) } // 0 memory, 1 load, 2 battery temperature

    LaunchedEffect(Unit) {
        while (true) {
            val s = withContext(Dispatchers.IO) { readPhoneSnapshot(context) }
            snap = s
            histMem = (histMem + s.memUsedFraction * 100f).takeLast(60)
            s.loadPercent?.let { histLoad = (histLoad + it).takeLast(60) }
            s.tempC?.let { histTemp = (histTemp + it).takeLast(60) }
            delay(2_000)
        }
    }

    val orange = Color(0xFFFF8A3D)
    val violet = Color(0xFF8B7CF6)

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Phone stats", style = MaterialTheme.typography.titleLarge)
                Text("${snap.device} · ${snap.android}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(colors.primary))
                Text("Live · 2 s", color = colors.primary, style = MaterialTheme.typography.labelMedium)
            }
        }

        // Battery hero with a ring gauge and a live temperature line.
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RingGauge(progress = snap.batteryPercent?.let { it / 100f }, color = batteryColor(snap.batteryPercent), size = 128.dp, stroke = 11.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(snap.batteryPercent?.let { "$it%" } ?: "—", style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace)
                        Text(if (snap.charging) "Charging" else "Battery",
                            color = if (snap.charging) colors.primary else colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                    Text(
                        when {
                            snap.charging -> "Charging"
                            (snap.batteryPercent ?: 100) <= 20 -> "Battery low"
                            else -> "On battery"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatChip("Temp", snap.tempC?.let { "%.1f °C".format(it) } ?: "—")
                        snap.currentMa?.let { StatChip("Current", "≈ ${it.toInt()} mA") }
                        snap.uptimeSec?.let { StatChip("Uptime", formatUptime(it)) }
                    }
                    snap.tempC?.let {
                        Text("Battery temperature · last 2 min", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontSize = 10.sp)
                        Sparkline(histTemp, color = orange, range = chartRange(histTemp, 4f), modifier = Modifier.fillMaxWidth().height(42.dp))
                    }
                }
            }
        }

        // Memory and storage as two ring gauges.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Panel(Modifier.weight(1f)) {
                UsageRing("Memory", snap.memUsedFraction, colors.primary,
                    DeviceFormat.bytes(snap.memFree), DeviceFormat.bytes(snap.memTotal))
            }
            Panel(Modifier.weight(1f)) {
                UsageRing("Storage", snap.storageUsedFraction, if (snap.storageUsedFraction > 0.9f) colors.error else orange,
                    DeviceFormat.bytes(snap.storageFree), DeviceFormat.bytes(snap.storageTotal))
            }
        }

        // Live chart with a metric switch.
        val values = when (metric) {
            0 -> histMem
            1 -> histLoad
            else -> histTemp
        }
        val lineColor = when (metric) {
            0 -> colors.primary
            1 -> violet
            else -> orange
        }
        val isTemp = metric == 2
        val unit = if (isTemp) "°C" else "%"
        val range = if (isTemp) chartRange(values, 4f)
        else chartRange(values, 6f).let { (lo, hi) -> lo.coerceAtLeast(0f) to hi.coerceAtMost(100f) }
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Live activity", style = MaterialTheme.typography.titleSmall)
                    Text("${values.size} sample(s), every 2 s", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
                val current = values.lastOrNull()
                Text(
                    current?.let { if (isTemp) "%.1f".format(it) else "%.0f".format(it) }?.plus(unit) ?: "—",
                    style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace, color = lineColor,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Pill("Memory", selected = metric == 0) { metric = 0 }
                Pill("CPU load", selected = metric == 1) { metric = 1 }
                Pill("Battery temp", selected = metric == 2) { metric = 2 }
            }
            Sparkline(values, lineColor, range, Modifier.fillMaxWidth().height(132.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("low " + (values.minOrNull()?.let { if (isTemp) "%.1f".format(it) else "%.0f".format(it) } ?: "—") + unit,
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                Text("avg " + (values.takeIf { it.isNotEmpty() }?.average()?.let { if (isTemp) "%.1f".format(it) else "%.0f".format(it) } ?: "—") + unit,
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                Text("high " + (values.maxOrNull()?.let { if (isTemp) "%.1f".format(it) else "%.0f".format(it) } ?: "—") + unit,
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
            }
            if (metric == 1) Text("CPU load is the 1-minute load average divided by the number of cores. Per-core CPU usage is not readable on recent Android versions.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            if (metric == 0) Text("Memory used = total RAM minus available RAM (Android's MemAvailable equivalent).",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }

        Panel {
            Text("Details", style = MaterialTheme.typography.titleSmall)
            val rows = listOf(
                "CPU" to (buildString {
                    append("${snap.cpuCores} cores")
                    snap.avgFreqMhz?.let { append(" · avg $it MHz") }
                }),
                "Load average" to (snap.load1?.let { "%.2f".format(it) } ?: "—") +
                    (snap.loadPercent?.let { " (${it.roundToInt()}% of ${snap.cpuCores} cores)" } ?: ""),
                "Network" to snap.network,
                "Battery" to (snap.batteryPercent?.let { "$it%" } ?: "Unknown") +
                    (if (snap.charging) ", charging" else "") +
                    (snap.tempC?.let { ", %.1f °C".format(it) } ?: "") +
                    (snap.currentMa?.let { ", ≈ ${it.toInt()} mA" } ?: ""),
                "Uptime" to (snap.uptimeSec?.let { formatUptime(it) } ?: "—"),
                "Device" to snap.device,
                "Android" to snap.android,
            )
            rows.forEachIndexed { i, (label, value) ->
                if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.width(108.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
