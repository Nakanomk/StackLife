package io.github.nakanomk.stacklife.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.nakanomk.stacklife.appearance.DateWheelField
import io.github.nakanomk.stacklife.appearance.PlannerAlertDialog
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.today.ScheduleZoneField
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun EnergyScopeChoice(draft: ChatDraft, grant: Disclosure, recipient: ServiceProfile?, epoch: Long,
    change: (Disclosure) -> Unit, startWithDates: Boolean = false) {
    // Replacing the recipient closes any pending confirmation; never move that consent to the replacement.
    key(draft, recipient, epoch) {
        var choosing by rememberSaveable { mutableStateOf(startWithDates && recipient != null) }
        val existing = grant.energy as? EnergyDisclosureRange
        io.github.nakanomk.stacklife.workspace.CheckRow(uiText("Daily energy summaries", "每日精力摘要"), grant.energy != null) {
            change(grant.copy(energy = if (grant.energy == null) EnergyDisclosure.AnyDates else null))
        }
        TextButton({ choosing = true }, enabled = recipient != null, modifier = Modifier.testTag("assistant-energy-scope")) {
            Text(existing?.let { "${it.from} – ${it.through} · ${it.zoneId}" } ?: uiText("Limit dates and time zone…", "限定日期和时区…"))
        }
        if (existing != null) TextButton({ change(grant.copy(energy = EnergyDisclosure.AnyDates)) }) {
            Text(uiText("Allow any dates, up to 28 days per query", "允许任意日期，每次最多 28 天"))
        }
        if (choosing && recipient != null) {
            val seed = draft.energyPickerSeed
            val local = seed?.zone ?: (draft.origin as? AssistantPage.Day)?.zone ?: ZoneId.systemDefault()
            val today = LocalDate.now(local)
            var first by rememberSaveable { mutableLongStateOf(existing?.fromEpochDay ?: (seed?.from ?: today).toEpochDay()) }
            var last by rememberSaveable { mutableLongStateOf(existing?.throughEpochDay ?: (seed?.through ?: today).toEpochDay()) }
            var zone by rememberSaveable { mutableStateOf(existing?.zoneId ?: local.id) }
            val valid = last - first in 0L..27L && zone in ZoneId.getAvailableZoneIds()
            PlannerAlertDialog(onDismissRequest = { choosing = false }, title = { Text(uiText("Limit energy summary dates", "限定精力摘要日期")) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${recipient.baseUrl} · ${recipient.model}")
                    Text(uiText("Only daily planned and logged loads, coverage, rating and reference with sample count. No titles, notes, steps or timestamps. Nothing is sent until you tap Send.",
                        "仅含逐日计划与登记负荷、覆盖率、自评、参考值及样本数；不含标题、笔记、步骤或完成时间戳。点击发送才会联网。"))
                    val from = LocalDate.ofEpochDay(first); val through = LocalDate.ofEpochDay(last)
                    DateWheelField(uiText("First date", "开始日期"), from, from, true, Modifier) { first = it.toEpochDay() }
                    DateWheelField(uiText("Last date (inclusive)", "结束日期（含）"), through, through, true, Modifier) { last = it.toEpochDay() }
                    ScheduleZoneField(zone, false, true) { if (it != null) zone = it }
                    if (!valid) Text(uiText("Choose 1–28 days and an IANA zone.", "请选择 1–28 天及 IANA 时区。"), color = MaterialTheme.colorScheme.error)
                }
            }, dismissButton = { TextButton({ choosing = false }) { Text(uiText("Cancel", "取消")) } }, confirmButton = {
                TextButton({
                    change(grant.copy(energy = EnergyDisclosureRange(first, last, zone)))
                    choosing = false
                }, enabled = valid, modifier = Modifier.testTag("assistant-authorize-energy")) { Text(uiText("Use this range", "使用此范围")) }
            })
        }
    }
}
