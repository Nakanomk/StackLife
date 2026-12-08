package io.github.nakanomk.stacklife.energy

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.ReadPanel
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.appearance.CardFrostGroup
import io.github.nakanomk.stacklife.i18n.AppLanguage
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.workspace.*
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId

private enum class EnergyEdit { CAPACITY, CLEAR, REVIEW, EFFORT, FEEDBACK }
internal fun energyRating(value: Int) = when (value) {
    1 -> uiText("Very hard", "很吃力")
    2 -> uiText("A bit hard", "有点吃力")
    3 -> uiText("About right", "刚好")
    4 -> uiText("Some energy left", "有余力")
    5 -> uiText("Plenty left", "很多余力")
    else -> error("Unknown daily rating")
}

@Composable
internal fun EnergyScreen(model: WorkspaceViewModel, date: LocalDate, zone: ZoneId, back: () -> Unit,
    onExplain: ((LocalDate, LocalDate, ZoneId) -> Unit)? = null) = SettingsHelpHost {
    var epoch by rememberSaveable(date.toEpochDay()) { mutableLongStateOf(date.toEpochDay()) }
    var length by rememberSaveable { mutableIntStateOf(7) }
    val selected = LocalDate.ofEpochDay(epoch)
    EditorPage(uiText("Energy log", "精力记录"), backAfterSettingHelp(back), insetScrollViewport = true) { top, bottom ->
        key(selected, zone) {
            val state by remember(model, selected, zone) { model.read<EnergyDayView>(PlannerQuery.EnergyDay(selected, zone)) }
                .collectAsStateWithLifecycle(initialValue = ReadState.Loading)
            ReadPanel(state) { view ->
                val from = selected.minusDays(length - 1L)
                val history by key(from) { remember(model, selected, zone, from) {
                    model.read<EnergyHistoryView>(PlannerQuery.EnergyHistory(from, selected, zone))
                }.collectAsStateWithLifecycle(initialValue = ReadState.Loading) }
                val format = remember(AppLanguage.locale) { NumberFormat.getNumberInstance(AppLanguage.locale).apply { maximumFractionDigits = 2 } }
                fun units(value: Double) = format.format(value)
                fun loadLabel(load: Double, items: List<EnergyItem>): String {
                    val reading = loadReading(load, items)
                    val number = reading.points?.let(::units) ?: return uiText("unknown", "未知")
                    return if (reading.partial) uiText("$number (partial)", "$number（部分）") else number
                }
                val plannedCoverage = remember(view.planned) {
                    val total = view.planned.sumOf { it.minutes ?: 0.0 }
                    if (total <= 0 || view.planned.any { it.minutes == null }) null else
                        view.planned.sumOf { if (it.level == null) 0.0 else it.minutes ?: 0.0 } / total
                }
                val settings = view.settings
                var editor by rememberSaveable { mutableStateOf<EnergyEdit?>(null) }
                var subjectKey by rememberSaveable { mutableStateOf<String?>(null) }
                var error by rememberSaveable { mutableStateOf<String?>(null) }
                val submission = rememberSubmission(model, onError = { error = it })
                fun changeSettings(next: EnergySettings) {
                    error = null
                    submission.submit { model.startReviewed(listOf(PlannerCommand.SetEnergySettings(next, view.revision)), view.revision) }
                }
                fun show(which: EnergyEdit, item: EnergyItem? = null) {
                    subjectKey = item?.subject?.storageKey(); editor = which
                }
                CardFrostGroup(enabled = true) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = dockListPadding(top, bottom), verticalArrangement = listSpacing) {
                        item("load") {
                            val reference = settings.manualCapacityUnits ?: view.capacity.median
                            DailyLoadCard(view, selected, zone, ::units, settings.enabled && settings.showOverload &&
                                reference != null && plannedCoverage != null && plannedCoverage >= .8 && view.plannedLoad > reference) {
                                epoch = it.toEpochDay()
                            }
                        }
                        item("practice") {
                            EnergyPracticeCard(view, ::units, settings.enabled && !selected.isAfter(LocalDate.now(zone)), submission.busy,
                                toggle = { changeSettings(settings.copy(enabled = !settings.enabled)) },
                                review = { show(EnergyEdit.REVIEW) }, capacity = { show(EnergyEdit.CAPACITY) })
                            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                        item {
                            val title = if (view.planned.isEmpty()) uiText("Scheduled effort · No contributing items", "已安排事项量级 · 当天无计入事项")
                                else uiText("Scheduled effort", "已安排事项量级")
                            SettingHeading(title, uiText("Suggestions need 3 independent effort ratings in a series, or 5 similar ratings across 3 days. Suggestions never assign effort automatically.",
                                "同一系列需 3 次独立量级记录，或同类事项跨 3 天至少 5 次，才给建议。建议不会自动赋值。"))
                        }
                        items(view.planned, key = { "planned:${it.subject.storageKey()}" }) { item ->
                            FormGroup(frosted = true) {
                                val effort = item.level?.label() ?: uiText("Not set", "未设置")
                                val value = item.minutes?.let { uiText("$effort · ${units(it)} min scheduled today", "$effort · 当天预约 ${units(it)} 分钟") } ?: effort
                                PreferenceRow(item.title ?: uiText("Scheduled item", "已安排事项"), value, enabled = settings.enabled,
                                    leadingIcon = R.drawable.ic_symbol_bolt, labelMaxLines = Int.MAX_VALUE, valueMaxLines = Int.MAX_VALUE) { show(EnergyEdit.EFFORT, item) }
                            }
                        }
                        item { SectionTitle(if (view.recorded.isEmpty()) uiText("Completion log · No entries", "完成登记与纠正 · 当天无登记")
                            else uiText("Completion log", "完成登记与纠正")) }
                        items(view.recorded, key = { "logged:${it.subject.storageKey()}" }) { item ->
                            FormGroup(frosted = true) {
                                val feedback = item.feedback
                                val minutes = item.minutes
                                val duration = when {
                                    minutes == null -> uiText("Duration unknown", "耗时未知")
                                    feedback?.actualMinutes == null -> uiText("Estimated: ${units(minutes)} min", "按估计：${units(minutes)} 分钟")
                                    else -> uiText("Actual: ${units(minutes)} min", "实际：${units(minutes)} 分钟")
                                }
                                val effort = item.level?.label() ?: uiText("Not rated", "未评量级")
                                val value = if (feedback?.excludeFromLearning == true) uiText("$effort · $duration · Excluded from learning", "$effort · $duration · 不计学习")
                                    else "$effort · $duration"
                                PreferenceRow(item.title ?: uiText("Archived item", "历史事项"), value,
                                    enabled = settings.enabled && feedback != null, labelMaxLines = Int.MAX_VALUE, valueMaxLines = Int.MAX_VALUE) { show(EnergyEdit.FEEDBACK, item) }
                            }
                        }
                        item { FormGroup(frosted = true) {
                            FormRow { SettingHeading(uiText("History and learning basis", "历史与学习依据"), uiText(
                                "Reviews scale load by 0.8–1.2×. In the previous 56 days, weight halves every 14 days. The weighted median and middle half are references, not a health assessment.",
                                "自评系数为 0.8–1.2。参考前 56 天，每 14 天权重减半。取加权中位数和中间一半的范围作参考，不作健康判断。")) }
                            FormRow { Actions { for (n in listOf(7, 28)) FilterChip(length == n, { length = n }, label = { Text(uiText("$n days", "$n 天")) }) } }
                            if (onExplain != null) PreferenceRow(uiText("Ask the assistant to explain", "让助理解释"), "$from – $selected",
                                labelMaxLines = Int.MAX_VALUE, valueMaxLines = Int.MAX_VALUE) { onExplain(from, selected, zone) }
                            CheckRow(uiText("Warn when plans exceed my reference", "提示计划超过参考值"), settings.showOverload, !submission.busy) {
                                changeSettings(settings.copy(showOverload = !settings.showOverload))
                            }
                            PreferenceRow(uiText("Clear learning records", "清除学习记录")) { show(EnergyEdit.CLEAR) }
                        } }
                        when (val h = history) {
                            ReadState.Loading -> item { CircularProgressIndicator() }
                            ReadState.ReadFailed -> item { FormGroup(frosted = true) { FormRow { Text(uiText("Could not read history", "未能读取历史记录"),
                                color = MaterialTheme.colorScheme.error) } } }
                            is ReadState.Loaded -> items(h.value.days.asReversed(), key = { "history:${it.day}" }) { day ->
                                val review = day.review
                                FormGroup(frosted = true) {
                                    val p = loadLabel(day.plannedLoad, day.planned)
                                    val r = loadLabel(day.recordedLoad, day.recorded)
                                    val rating = review?.let { energyRating(it.rating) } ?: uiText("Not rated", "未评价")
                                    val value = if (review?.excludeFromLearning == true) uiText("$rating · Planned $p · Logged $r · Excluded from learning",
                                        "$rating · 计划 $p · 登记 $r · 不计学习") else uiText("$rating · Planned $p · Logged $r", "$rating · 计划 $p · 登记 $r")
                                    PreferenceRow(LocalDate.ofEpochDay(day.day).toString(), value, labelMaxLines = Int.MAX_VALUE,
                                        valueMaxLines = Int.MAX_VALUE, enabled = day.day != epoch) { epoch = day.day }
                                }
                            }
                        }
                    }
                }
                val close = { editor = null; subjectKey = null }
                when (editor) {
                    EnergyEdit.CAPACITY -> CapacityDialog(model, settings, view.revision, close)
                    EnergyEdit.CLEAR -> ClearEnergyDialog(model, view.revision, close)
                    EnergyEdit.REVIEW -> DailyReviewDialog(model, selected, zone, view.review, view.revision, close)
                    EnergyEdit.EFFORT -> view.planned.firstOrNull { it.subject.storageKey() == subjectKey }?.let { EffortDialog(model, it, close) }
                    EnergyEdit.FEEDBACK -> view.recorded.firstOrNull { it.subject.storageKey() == subjectKey }?.let { item ->
                        item.feedback?.let { FeedbackDialog(model, item.subject, it, view.revision, close) }
                    }
                    null -> Unit
                }
            }
        }
    }
}
