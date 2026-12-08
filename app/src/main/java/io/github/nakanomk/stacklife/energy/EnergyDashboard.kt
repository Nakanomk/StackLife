package io.github.nakanomk.stacklife.energy

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.appearance.DateWheelDialog
import io.github.nakanomk.stacklife.appearance.FrostedCard
import io.github.nakanomk.stacklife.appearance.SwitchRow
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.EnergyDayView
import io.github.nakanomk.stacklife.planner.EnergyItem
import io.github.nakanomk.stacklife.workspace.Actions
import io.github.nakanomk.stacklife.workspace.SettingInfo
import java.time.LocalDate
import java.time.ZoneId

/** Null means there are items but none can be counted. An empty log really has zero entries. */
internal data class LoadReading(val points: Double?, val partial: Boolean)
internal fun loadReading(total: Double, items: List<EnergyItem>): LoadReading {
    val missing = items.count { it.level == null || it.minutes == null }
    return LoadReading(if (missing > 0 && missing == items.size) null else total, missing in 1 until items.size)
}

@Composable
internal fun DailyLoadCard(view: EnergyDayView, day: LocalDate, zone: ZoneId, format: (Double) -> String,
    aboveReference: Boolean, changeDay: (LocalDate) -> Unit) {
    val recorded = remember(view.recorded, view.recordedLoad) { loadReading(view.recordedLoad, view.recorded) }
    val planned = remember(view.planned, view.plannedLoad) { loadReading(view.plannedLoad, view.planned) }
    val colors = MaterialTheme.colorScheme
    var pickDay by rememberSaveable { mutableStateOf(false) }
    if (pickDay) DateWheelDialog(day, { pickDay = false; changeDay(it) }, { pickDay = false })
    Surface(Modifier.fillMaxWidth().testTag("energy:load"), shape = RoundedCornerShape(24.dp),
        color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(uiText("Daily load", "当日负荷"), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                val coverage = view.coverage?.let { "${format(it * 100)}%" } ?: uiText("unknown", "未知")
                SettingInfo(title = uiText("Load and coverage", "负荷与覆盖率"), help = uiText(
                    "1 point = 30 light-effort minutes. Both tracks use the same scale; missing effort or duration is not zero. Unrated scheduled items: ${view.unrated}. Rated share of logged time: $coverage.",
                    "1 点相当于 30 分钟顺手事项。两道刻度相同；缺少量级或时长不算零。已安排但未评量级：${view.unrated} 项；登记时长的量级覆盖率：$coverage。"))
            }
            val maximum = maxOf(recorded.points ?: 0.0, planned.points ?: 0.0)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp)) {
                val type = MaterialTheme.typography
                val unit = uiText("pt", "点")
                val unknown = AnnotatedString(uiText("Unknown", "未知"))
                fun amount(reading: LoadReading) = reading.points?.let { buildAnnotatedLoad(format(it), unit, type.labelLarge) } ?: unknown
                val logText = amount(recorded)
                val planText = amount(planned)
                val minStyle = type.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
                val measure = rememberTextMeasurer()
                val gap = 22.dp
                val slot = (constraints.maxWidth - with(LocalDensity.current) { gap.roundToPx() }) / 2
                // As in ImportActionRow, reflow the actual localized labels, not a guessed digit count.
                val stacked = maxWidth / LocalDensity.current.fontScale < 260.dp ||
                    measure.measure(logText, minStyle, softWrap = false).size.width > slot ||
                    measure.measure(planText, minStyle, softWrap = false).size.width > slot
                val log: @Composable (Modifier) -> Unit = { m -> LoadFigure(uiText("Logged", "已登记"), recorded, logText, maximum, true, m) }
                val plan: @Composable (Modifier) -> Unit = { m -> LoadFigure(uiText("Planned", "计划"), planned, planText, maximum, false, m) }
                if (stacked) Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { log(Modifier.fillMaxWidth()); plan(Modifier.fillMaxWidth()) }
                else Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.Bottom) {
                    log(Modifier.weight(1f)); plan(Modifier.weight(1f))
                }
            }
            if (aboveReference) Text(uiText("Plan exceeds your reference; scheduling is still available.", "计划负荷超过参考值，仍可照常排程。"),
                Modifier.padding(bottom = 8.dp), color = colors.error)
            HorizontalDivider(color = colors.onPrimaryContainer.copy(alpha = .24f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { pickDay = true }, modifier = Modifier.testTag("energy:date"),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onPrimaryContainer)) {
                    Icon(painterResource(R.drawable.ic_schedule), uiText("Choose date", "选择日期"), Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(day.toString()); Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(18.dp))
                }
                Spacer(Modifier.weight(1f))
                SettingInfo(uiText("Time zone: ${zone.id}", "时区：${zone.id}"), title = uiText("Time zone", "时区"))
            }
        }
    }
}

@Composable
private fun LoadFigure(label: String, value: LoadReading, amount: AnnotatedString, maximum: Double, logged: Boolean, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    val type = MaterialTheme.typography
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(if (value.partial) uiText("$label (partial)", "$label（部分）") else label, style = type.titleSmall)
        val points = value.points
        Column(Modifier.heightIn(min = 60.dp), verticalArrangement = Arrangement.Center) {
            if (points == null) Text(amount, style = type.headlineSmall)
            else {
                val style = if (logged) type.displayMedium else type.headlineLarge
                Text(amount, maxLines = 1, softWrap = false,
                    autoSize = TextAutoSize.StepBased(type.headlineSmall.fontSize, style.fontSize, 1.sp),
                    style = style.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"))
            }
        }
        // No fill for an unknown amount; leave the comparison track broken instead of implying zero.
        Canvas(Modifier.fillMaxWidth().height(5.dp)) {
            val r = CornerRadius(size.height / 2); val track = ink.copy(alpha = .18f)
            if (points == null) {
                val dash = 7.dp.toPx(); var x = 0f
                while (x < size.width) { drawRoundRect(track, Offset(x, 0f), Size(minOf(dash, size.width - x), size.height), r); x += 2 * dash }
            } else {
                drawRoundRect(track, cornerRadius = r)
                if (points > 0 && maximum > 0) drawRoundRect(ink, size = Size(size.width * (points / maximum).toFloat(), size.height), cornerRadius = r)
            }
        }
    }
}

private fun buildAnnotatedLoad(amount: String, unit: String, unitStyle: TextStyle) =
    buildAnnotatedString { append(amount); pushStyle(unitStyle.toSpanStyle()); append(" $unit"); pop() }

@Composable
internal fun EnergyPracticeCard(view: EnergyDayView, format: (Double) -> String, canReview: Boolean, busy: Boolean,
    toggle: () -> Unit, review: () -> Unit, capacity: () -> Unit) {
    val cap = view.capacity; val settings = view.settings; val colors = MaterialTheme.colorScheme
    FrostedCard(Modifier.fillMaxWidth().testTag("energy:practice")) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 12.dp)) {
            SwitchRow(uiText("Local learning", "本机学习"), settings.enabled, !busy, help = uiText(
                "New completions are logged on this device. Pausing stops collection and keeps past entries. Reviewed days count when durations are known and at least 80% of the time is rated.",
                "启用后在本机登记新完成的事项。暂停不再采集，已有记录保留。有自评、时长完整且量级覆盖至少 80% 的日子计入学习。"), change = toggle)
            val samples = cap.samples
            val target = if (samples < 7) 7 else 14
            val reference = cap.median
            Text(when {
                reference == null -> uiText("$samples of 7 eligible days", "已积累 $samples / 7 个有效日")
                samples < 14 -> uiText("Early reference: ${format(reference)} points ($samples days)", "初步参考 ${format(reference)} 点（$samples 个有效日）")
                else -> uiText("Reference: ${format(reference)} points (${format(requireNotNull(cap.lower))}–${format(requireNotNull(cap.upper))}, $samples days)",
                    "参考 ${format(reference)} 点（${format(requireNotNull(cap.lower))}–${format(requireNotNull(cap.upper))}，$samples 个有效日）")
            }, style = MaterialTheme.typography.bodyMedium)
            if (samples < 14) LearningDays(samples, target, colors.primary, colors.outlineVariant)
            val current = view.review
            val rating = current?.let { energyRating(it.rating) }
            Actions(Modifier.padding(top = 6.dp)) {
                FilledTonalButton(onClick = review, enabled = canReview && !busy, modifier = Modifier.testTag("energy:review")) {
                    Text(if (rating == null) uiText("Daily review", "每日自评") else uiText("Review: $rating", "自评：$rating"))
                }
                OutlinedButton(onClick = capacity, enabled = !busy, modifier = Modifier.testTag("energy:capacity")) {
                    Text(settings.manualCapacityUnits?.let { uiText("Capacity: ${format(it)} pt", "手动容量 ${format(it)} 点") } ?: uiText("Set capacity", "设置容量"))
                }
            }
            if (current?.excludeFromLearning == true) Text(uiText("Interrupted day, excluded from learning", "当天有突发打断，不计学习"), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun LearningDays(samples: Int, target: Int, ink: Color, remaining: Color) {
    Canvas(Modifier.fillMaxWidth().padding(top = 7.dp, bottom = 4.dp).height(5.dp)) {
        val gap = 3.dp.toPx(); val width = (size.width - (target - 1) * gap) / target
        val r = CornerRadius(size.height / 2)
        for (i in 0 until target) drawRoundRect(if (i < samples) ink else remaining, Offset(i * (width + gap), 0f), Size(width, size.height), r)
    }
}
