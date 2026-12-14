package com.example.carwithin

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.StateFlow

private val PerfGreen = Color(0xFF34C759)
private val PerfYellow = Color(0xFFFFCC00)
private val PerfRed = Color(0xFFFF3B30)
private val PerfEmpty = Color(0x33FFFFFF)

private fun PerfHealth.color(): Color = when (this) {
    PerfHealth.NORMAL -> PerfGreen
    PerfHealth.DEGRADED -> PerfYellow
    PerfHealth.STALLED -> PerfRed
}

/**
 * 手机预览画面上的实时性能面板（2026-12-14）。纯 Compose 叠加层，不参与 VideoPreview.source()，
 * 因此不会出现在发给仪表的视频帧里。数据来自 ProjectionService.perfState，每秒更新一次。
 * 每根趋势柱的颜色是那一秒的整体状态（与左上角圆点同一判定），不是单行指标自己的状态。
 */
@Composable
internal fun PerformanceOverlay(flow: StateFlow<PerfPanelState>, carLifeFps: Int, modifier: Modifier = Modifier) {
    // 在这里收集，每秒的更新只重组面板本身。
    val perf by flow.collectAsState()
    val latest = perf.latest
    val history = perf.history
    // CarLife 行按请求帧率缩放；新画面/编码/仪表行按最新采样点的有效目标帧率缩放（与颜色判定用同一个目标）。
    val carLifeScale = carLifeFps.coerceAtLeast(1).toDouble()
    val outputScale = (latest?.targetFps ?: carLifeFps).coerceAtLeast(1).toDouble()
    val latencyScale = maxOf(200.0, history.maxOfOrNull { (it.latencyMs ?: 0L).toDouble() } ?: 0.0)
    Column(
        modifier.background(Color(0xB3000000), RoundedCornerShape(8.dp)).padding(horizontal = 7.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(6.dp).background(latest?.health?.color() ?: PerfEmpty, CircleShape))
            PerfText("性能 · 近 10 秒", Color(0xCCFFFFFF))
        }
        PerfRow("CarLife", formatFps(latest?.receiveFps), history, carLifeScale) { it.receiveFps }
        PerfRow("新画面", formatFps(latest?.freshFps), history, outputScale) { it.freshFps }
        PerfRow("编码", formatFps(latest?.encodeFps), history, outputScale) { it.encodeFps }
        PerfRow("仪表", formatFps(latest?.instrumentFps), history, outputScale) { it.instrumentFps }
        PerfRow("延迟", formatLatency(latest?.latencyMs), history, latencyScale) { it.latencyMs?.toDouble() }
    }
}

@Composable
private fun PerfText(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(text, modifier, color = color, fontSize = 10.sp, lineHeight = 12.sp, fontFamily = FontFamily.Monospace)
}

@Composable
private fun PerfRow(label: String, value: String, history: List<PerfSample>, scale: Double, pick: (PerfSample) -> Double?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        PerfText(label, Color(0xCCFFFFFF), Modifier.width(42.dp))
        PerfText(value, Color.White, Modifier.width(44.dp))
        Canvas(Modifier.size(width = 50.dp, height = 10.dp)) {
            val slots = 10
            val gap = 1.dp.toPx()
            val barWidth = (size.width - gap * (slots - 1)) / slots
            val offset = slots - history.size
            for (slot in 0 until slots) {
                val x = slot * (barWidth + gap)
                val sample = history.getOrNull(slot - offset)
                val v = sample?.let(pick)
                if (sample == null || v == null) {
                    drawRect(PerfEmpty, Offset(x, size.height - 1.dp.toPx()), Size(barWidth, 1.dp.toPx()))
                } else {
                    val h = (v / scale).coerceIn(0.08, 1.0).toFloat() * size.height
                    drawRect(sample.health.color(), Offset(x, size.height - h), Size(barWidth, h))
                }
            }
        }
    }
}
