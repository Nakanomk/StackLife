package io.github.nakanomk.stacklife.energy

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.appearance.DateWheelField
import io.github.nakanomk.stacklife.appearance.PlannerAlertDialog
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.today.ScheduleZoneField
import io.github.nakanomk.stacklife.workspace.*
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

/** Freeze the revision at the first display of the actual form. A stale or failed write keeps its
 * inputs; it cannot silently overwrite a concurrent change or replay after process restoration. */
@Composable
private fun EnergyDialog(model: WorkspaceViewModel, title: String, revision: Long, close: () -> Unit,
    command: (Long) -> PlannerCommand, canSave: Boolean = true, confirm: String = uiText("Save", "保存"),
    content: @Composable ColumnScope.() -> Unit) {
    val base by rememberSaveable { mutableLongStateOf(revision) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    val submission = rememberSubmission(model, onError = { failure = it }) { if (it == SaveOutcome.APPLIED) close() }
    PlannerAlertDialog(onDismissRequest = { if (!submission.busy) close() }, title = { Text(title) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (base != revision && !submission.busy) Hint(uiText("The log changed. Reopen this editor to review the new values.", "记录已变更，请重新打开核对最新值。"))
        }
    }, dismissButton = { TextButton(close, enabled = !submission.busy) { Text(uiText("Cancel", "取消")) } }, confirmButton = {
        TextButton({ failure = null; submission.submit { model.startReviewed(listOf(command(base)), base) } },
            enabled = canSave && base == revision && !submission.busy) { Text(confirm) }
    })
}

@Composable
internal fun CapacityDialog(model: WorkspaceViewModel, settings: EnergySettings, revision: Long, close: () -> Unit) {
    var input by rememberSaveable { mutableStateOf(settings.manualCapacityUnits?.toString().orEmpty()) }
    val parsed = input.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    val valid = input.isBlank() || parsed != null
    EnergyDialog(model, uiText("Manual capacity", "手动容量"), revision, close,
        { PlannerCommand.SetEnergySettings(settings.copy(manualCapacityUnits = parsed), it) }, valid) {
        OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(uiText("Reference points", "参考负荷点数")) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = !valid)
        Hint(if (valid) uiText("Leave blank to use the learned reference when available.", "留空后，如有学习参考值就使用它。")
            else uiText("Enter a finite number greater than zero.", "请输入大于零的有限数值。"))
    }
}

@Composable
internal fun ClearEnergyDialog(model: WorkspaceViewModel, revision: Long, close: () -> Unit) {
    EnergyDialog(model, uiText("Clear learning records?", "清除学习记录？"), revision, close,
        { PlannerCommand.ClearEnergyLearning(it) }, confirm = uiText("Clear records", "确认清除")) {
        Text(uiText("This deletes completion observations and daily reviews, including corrections and learned references. Your manual effort levels, capacity and settings stay. This cannot be undone.",
            "将删除完成观测、纠正和每日自评，学习参考与建议也会清除。手动量级、容量和开关保留。此操作无法撤销。"))
    }
}

@Composable
internal fun DailyReviewDialog(model: WorkspaceViewModel, date: LocalDate, zone: ZoneId, original: DailyEnergyReview?, revision: Long, close: () -> Unit) {
    var rating by rememberSaveable { mutableStateOf(original?.rating) }
    var exclude by rememberSaveable { mutableStateOf(original?.excludeFromLearning ?: false) }
    EnergyDialog(model, uiText("Daily review", "每日自评"), revision, close,
        { PlannerCommand.SetDailyEnergy(date.toEpochDay(), zone.id, rating?.let { r -> DailyEnergyReview(r, exclude) }, it) }) {
        Hint("$date · ${zone.id}")
        Text(uiText("After the things I logged, it felt…", "做完已记录的事情后："))
        Actions {
            FilterChip(rating == null, { rating = null }, label = { Text(uiText("Not rated", "不评价")) })
            for (r in 1..5) FilterChip(rating == r, { rating = r }, label = { Text(energyRating(r)) })
        }
        CheckRow(uiText("Unexpected interruption; exclude this day", "当天有突发打断，不计学习"), exclude, enabled = rating != null) { exclude = !exclude }
    }
}

@Composable
internal fun EffortDialog(model: WorkspaceViewModel, item: EnergyItem, close: () -> Unit) {
    val state by remember(model, item.subject) { model.read<EventEnergyView>(PlannerQuery.EventEnergy(item.subject)) }
        .collectAsStateWithLifecycle(initialValue = ReadState.Loading)
    when (val read = state) {
        is ReadState.Loaded -> {
            val event = read.value
            var effort by rememberSaveable { mutableStateOf(event.manual) }
            EnergyDialog(model, item.title ?: uiText("Item effort", "事项量级"), event.revision, close,
                { PlannerCommand.SetEventEffort(item.subject, effort, it) }, canSave = event.settings.enabled) {
                Text(if (item.subject is EnergySubject.Occurrence) uiText("Effort for this occurrence only", "仅这次的耗力量级") else uiText("Task effort", "任务耗力量级"))
                EffortField(effort, event.inherited, event.suggested, event.suggestionSamples) { effort = it }
            }
        }
        else -> PlannerAlertDialog(onDismissRequest = close, text = {
            if (read == ReadState.Loading) CircularProgressIndicator() else Text(uiText("Could not read effort", "未能读取事项量级"))
        }, confirmButton = { TextButton(close) { Text(uiText("Close", "关闭")) } })
    }
}

@Composable
internal fun FeedbackDialog(model: WorkspaceViewModel, subject: EnergySubject, original: EnergyFeedback, revision: Long, close: () -> Unit) {
    var epoch by rememberSaveable { mutableLongStateOf(original.recordedDay) }
    var zoneId by rememberSaveable { mutableStateOf(original.zoneId) }
    var duration by rememberSaveable { mutableStateOf(original.actualMinutes?.toString().orEmpty()) }
    var effort by rememberSaveable { mutableStateOf(original.feltEffort) }
    var exclude by rememberSaveable { mutableStateOf(original.excludeFromLearning) }
    val day = LocalDate.ofEpochDay(epoch)
    val zone = ZoneId.of(zoneId)
    val dayMinutes = Duration.between(day.atStartOfDay(zone), day.plusDays(1).atStartOfDay(zone)).toMinutes()
    val minutes = duration.trim().toIntOrNull()
    val validDuration = duration.isBlank() || minutes != null && minutes.toLong() in 0L..dayMinutes
    val validDay = !day.isAfter(LocalDate.now(zone))
    EnergyDialog(model, uiText("Correct completion log", "纠正完成登记"), revision, close,
        { PlannerCommand.SetEnergyFeedback(subject, EnergyFeedback(epoch, zoneId, minutes, effort, exclude), it) }, validDuration && validDay) {
        DateWheelField(uiText("Recorded day", "登记日"), day, day, true, Modifier) { epoch = it.toEpochDay() }
        ScheduleZoneField(zoneId, false, true) { if (it != null) zoneId = it }
        if (!validDay) Text(uiText("Choose today or an earlier day.", "登记日不能在未来。"), color = MaterialTheme.colorScheme.error)
        OutlinedTextField(duration, { duration = it }, Modifier.fillMaxWidth(), singleLine = true, isError = !validDuration,
            label = { Text(uiText("Actual minutes", "实际分钟")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Hint(if (validDuration) uiText("Leave blank for unknown. Enter 0 only if no time was spent.", "未填即未知；确实没有耗时才填 0。")
            else uiText("Enter 0–$dayMinutes whole minutes for this local day.", "所选民用日可填 0–$dayMinutes 的整数分钟。"))
        Text(uiText("Actual effort", "实际耗力量级"))
        EffortChoices(effort, null) { effort = it }
        CheckRow(uiText("Exclude this record from learning", "这条记录不计学习"), exclude) { exclude = !exclude }
    }
}
