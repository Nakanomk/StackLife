package io.github.nakanomk.stacklife

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.nakanomk.stacklife.today.SlotEditorKey
import io.github.nakanomk.stacklife.planner.GraphLink
import io.github.nakanomk.stacklife.planner.LinkedSource
import java.time.Instant
import java.time.ZoneId
import java.time.LocalDate

internal data class WorkflowNavigation(val slot: ((SlotEditorKey) -> Unit)? = null, val frame: ((String) -> Unit)? = null,
    val energy: ((LocalDate) -> Unit)? = null)
internal val LocalWorkflowNavigation = staticCompositionLocalOf { WorkflowNavigation() }

internal fun LinkedSource.editorFor(link: GraphLink.Occurrence, revision: Long, pendingDate: LocalDate, zone: ZoneId): SlotEditorKey {
    val date = occurrence?.let { Instant.ofEpochMilli(it.startMillis).atZone(zone).toLocalDate() } ?: pendingDate
    return SlotEditorKey(link.scheduleId, title, date.toEpochDay(), zone.id, minutes, revision, link.key(), occurrence?.role)
}
