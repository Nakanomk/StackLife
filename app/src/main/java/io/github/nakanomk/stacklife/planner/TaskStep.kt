package io.github.nakanomk.stacklife.planner

import io.github.nakanomk.stacklife.i18n.uiText
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TaskStep(val id: String, val title: String, val checked: Boolean = false)

internal fun List<TaskStep>.validatedSteps(template: Boolean = false): List<TaskStep> {
    if (isEmpty()) return emptyList()
    val ids = HashSet<String>(size)
    return map { step ->
        require(step.id.isNotBlank() && ids.add(step.id)) { uiText("Each step needs a distinct ID.", "步骤标识不能为空或重复。") }
        val title = step.title.trim()
        require(title.isNotEmpty()) { uiText("Enter a title for each step.", "请填写每一步的标题。") }
        step.copy(title = title, checked = !template && step.checked)
    }
}
internal fun List<TaskStep>.instantiateSteps() = map { TaskStep(UUID.randomUUID().toString(), it.title) }
internal fun List<TaskStep>.stepsJson(): String = if (isEmpty()) "[]" else Json.encodeToString(this)
internal fun String.taskSteps(): List<TaskStep> = if (this == "[]") emptyList() else Json.decodeFromString(this)
