package io.github.nakanomk.stacklife.appearance

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.i18n.LocalizedActivity
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.workspace.Choice
import java.util.Locale

// BiliPai AppearanceSettingsScreen.kt (6f33ca1e, GPL-3.0): Auto followed by
// Android-reported choices. Show the preference, never label it as the active rate.
@Composable
internal fun WindowDisplayModePreference() {
    val controller = (LocalActivity.current as? LocalizedActivity)?.windowDisplayModes ?: return
    WindowDisplayModePreference(controller.modes, controller.selected, controller::select)
}

@Composable
internal fun WindowDisplayModePreference(modes: List<WindowMode>, selected: WindowMode?, change: (WindowMode?) -> Unit) {
    val options = remember(modes) { listOf(null) + modes }
    Choice(uiText("Preferred refresh rate", "首选刷新率"), options, selected, { mode ->
        if (mode == null) stringResource(R.string.pref_follow_system) else "${mode.rateLabel()} · ${mode.width} × ${mode.height}"
    }, Modifier.testTag("window-display-mode"), leadingIcon = R.drawable.ic_settings,
        selectedLabel = selected?.rateLabel() ?: stringResource(R.string.pref_follow_system),
        chooserHelp = uiText("Lists the modes Android offers at this resolution. Battery Saver releases the request; the system decides the active rate.",
            "只列出 Android 在当前分辨率提供的模式。省电时暂停请求，实际刷新率由系统决定。"),
        enabled = modes.isNotEmpty(), change = change)
}

private fun WindowMode.rateLabel() = String.format(Locale.ROOT, "%.2f", hz).trimEnd('0').trimEnd('.') + " Hz"
