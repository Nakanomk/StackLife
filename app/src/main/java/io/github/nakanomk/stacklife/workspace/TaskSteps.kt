package io.github.nakanomk.stacklife.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.appearance.PlannerDropdownMenu
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.TaskStep
import sh.calvin.reorderable.ReorderableColumn
import java.util.UUID

@Composable
private fun StepRow(number: Int, total: Int, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val color = MaterialTheme.colorScheme.outlineVariant
    val lineHeight = MaterialTheme.typography.bodyLarge.lineHeight
    val firstLine = with(LocalDensity.current) { (lineHeight.toDp() + 24.dp).coerceAtLeast(48.dp) }
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).drawBehind {
        val center = 16.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Ltr) center else size.width - center
        val cy = firstLine.toPx() / 2
        if (number > 1) drawLine(color, Offset(x, 0f), Offset(x, cy), 1.dp.toPx())
        if (number < total) drawLine(color, Offset(x, cy), Offset(x, size.height), 1.dp.toPx())
    }) {
        Box(Modifier.size(width = 32.dp, height = firstLine), contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Text("$number", Modifier.wrapContentSize(unbounded = true).clearAndSetSemantics {}, softWrap = false,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        content()
    }
}

@Composable
internal fun TaskSteps(steps: List<TaskStep>, onChange: ((List<TaskStep>) -> Unit)? = null) {
    Column {
        steps.forEachIndexed { index, step -> key(step.id) {
            val n = index + 1
            val status = if (step.checked) uiText("Completed", "已完成") else uiText("Not completed", "未完成")
            val label = uiText("Step $n of ${steps.size}, ${step.title}", "第${n}步，共${steps.size}步，${step.title}")
            val toggle = if (onChange == null) Modifier else Modifier.toggleable(step.checked, role = Role.Checkbox) {
                onChange(steps.toMutableList().apply { this[index] = step.copy(checked = it) })
            }
            StepRow(n, steps.size, Modifier.testTag("step:${step.id}").then(toggle).semantics(mergeDescendants = true) {
                contentDescription = label; stateDescription = status
                if (onChange == null) { role = Role.Checkbox; toggleableState = ToggleableState(step.checked) }
            }) {
                Text(step.title, Modifier.weight(1f).padding(start = 8.dp, top = 12.dp, bottom = 12.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.bodyLarge)
                Checkbox(step.checked, null, Modifier.size(48.dp).clearAndSetSemantics {})
            }
        } }
    }
}

@Composable
internal fun TaskStepsEditor(steps: List<TaskStep>, onChange: (List<TaskStep>) -> Unit, enabled: Boolean = true, template: Boolean = false,
    focusInvalid: Int = 0) {
    var added by remember { mutableStateOf<String?>(null) }
    val invalid = steps.firstOrNull { it.title.isBlank() }?.id
    fun move(from: Int, to: Int) { if (enabled && from != to) onChange(steps.toMutableList().apply { add(to, removeAt(from)) }) }
    ReorderableColumn(steps, onSettle = ::move) { index, step, _ -> key(step.id) {
        ReorderableItem {
            val focus = remember { FocusRequester() }
            val n = index + 1
            var menu by remember { mutableStateOf(false) }
            LaunchedEffect(added, focusInvalid) {
                if (added == step.id || focusInvalid > 0 && invalid == step.id) {
                    focus.requestFocus(); if (added == step.id) added = null
                }
            }
            fun replace(value: TaskStep) { if (index >= 0) onChange(steps.toMutableList().apply { this[index] = value }) }
            StepRow(n, steps.size) {
                TextField(step.title, { replace(step.copy(title = it)) }, Modifier.weight(1f).focusRequester(focus).testTag("step-title:${step.id}"),
                    enabled = enabled, colors = lineFieldColors(), label = { Text(uiText("Step $n", "第${n}步")) }, isError = step.title.isBlank(),
                    supportingText = if (step.title.isBlank()) ({ Text(uiText("Enter a step title", "请输入步骤标题")) }) else null)
                if (!template) Checkbox(step.checked, { replace(step.copy(checked = it)) }, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = uiText("Complete step $n", "勾选第${n}步") })
                Box {
                    IconButton(onClick = { menu = true }, enabled = enabled, modifier = Modifier.size(48.dp).longPressDraggableHandle(enabled = enabled).testTag("step-actions:${step.id}")) {
                        Icon(painterResource(R.drawable.ic_drag_handle), uiText("Actions for step $n", "第${n}步操作"))
                    }
                    PlannerDropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(uiText("Move up", "上移")) }, { menu = false; move(index, index - 1) }, enabled = index > 0)
                        DropdownMenuItem({ Text(uiText("Move down", "下移")) }, { menu = false; move(index, index + 1) }, enabled = index in 0 until steps.lastIndex)
                        DropdownMenuItem({ Text(uiText("Delete step", "删除步骤")) }, { menu = false; onChange(steps.filterNot { it.id == step.id }) })
                    }
                }
            }
        }
    } }
    TextButton(enabled = enabled, onClick = {
        val id = UUID.randomUUID().toString(); added = id; onChange(steps + TaskStep(id, ""))
    }) { Text(uiText("Add step", "添加步骤")) }
}

@Composable
internal fun StepsHeading(steps: List<TaskStep>, help: String? = null) {
    val count = "${steps.count { it.checked }}/${steps.size}"
    val title = uiText("Task steps · $count", "本任务步骤 · $count")
    if (help == null) FormRow { SectionTitle(title) } else SettingHeading(title, help)
}

@Composable
internal fun WorkflowMenu(enabled: Boolean = true, content: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp), enabled = enabled) {
            Icon(painterResource(R.drawable.ic_more_vert), uiText("More actions", "更多操作"))
        }
        PlannerDropdownMenu(open, { open = false }) { content { open = false } }
    }
}
