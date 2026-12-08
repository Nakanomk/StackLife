package io.github.nakanomk.stacklife.energy

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.EffortLevel
import io.github.nakanomk.stacklife.workspace.Actions
import io.github.nakanomk.stacklife.workspace.Hint

internal fun EffortLevel.label(): String = when (this) {
    EffortLevel.LIGHT -> uiText("Light", "顺手")
    EffortLevel.NORMAL -> uiText("Needs focus", "需要专注")
    EffortLevel.HEAVY -> uiText("Very demanding", "很费力")
}

/** Selection only: the containing form decides whether its change is staged or committed. */
@Composable
internal fun EffortField(value: EffortLevel?, inherited: EffortLevel?, suggested: EffortLevel?, samples: Int,
    onChange: (EffortLevel?) -> Unit) {
    Column {
        EffortChoices(value, inherited, onChange)
        if (value == null && inherited != null) Hint(uiText("Task default: ${inherited.label()}", "任务默认：${inherited.label()}"))
        if (value == null && inherited == null && suggested != null) TextButton({ onChange(suggested) }) {
            Text(uiText("Use ${suggested.label()} · $samples local records", "采用「${suggested.label()}」 · $samples 次本机记录"))
        }
        if (value == null && inherited == null && suggested == null) Hint(
            if (samples == 0) uiText("No local suggestion yet", "暂无本机建议")
            else uiText("Not enough similar records yet ($samples labels)", "同类经验尚不足（$samples 次量级记录）"))
    }
}

@Composable
internal fun EffortChoices(value: EffortLevel?, inherited: EffortLevel?, onChange: (EffortLevel?) -> Unit) {
    Actions {
        FilterChip(value == null, { onChange(null) }, label = {
            Text(if (inherited == null) uiText("Not set", "未设置") else uiText("Use task default", "随任务默认"))
        })
        for (level in EffortLevel.entries) FilterChip(value == level, { onChange(level) }, label = { Text(level.label()) })
    }
}
