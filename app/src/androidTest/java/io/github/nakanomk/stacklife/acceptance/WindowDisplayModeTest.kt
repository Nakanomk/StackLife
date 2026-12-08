package io.github.nakanomk.stacklife.acceptance

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import io.github.nakanomk.stacklife.StackLifeTheme
import io.github.nakanomk.stacklife.planner.Appearance
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.appearance.WindowDisplayModePreference
import io.github.nakanomk.stacklife.appearance.WindowMode
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.workspace.SettingsHelpHost
import io.github.nakanomk.stacklife.appearance.WindowDisplayModes
import io.github.nakanomk.stacklife.i18n.LocalizedActivity
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowDisplayModeTest {
    @Test fun advertisedModeIsRequestedOnlyWhileResumedAndAutoReleasesIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = instrumentation.targetContext.getSharedPreferences(WindowDisplayModes.PREFERENCES, Context.MODE_PRIVATE)
        val old = prefs.getString(WindowDisplayModes.MODE, null)
        try {
            val context = instrumentation.targetContext
            val launch = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            ActivityScenario.launch<LocalizedActivity>(launch).use { scenario ->
                var requested = 0
                val evidence = Bundle()
                scenario.onActivity { activity ->
                    @Suppress("DEPRECATION")
                    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) requireNotNull(activity.display) else activity.windowManager.defaultDisplay
                    val current = display.mode
                    val supported = display.supportedModes
                    val sameSize = supported.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                    val controller = activity.windowDisplayModes
                    assertEquals(sameSize.map { it.modeId }.toSet(), controller.modes.map { it.id }.toSet())
                    val choice = sameSize.firstOrNull { it.refreshRate.roundToInt() == 165 } ?: sameSize.maxBy { it.refreshRate }
                    requested = choice.modeId
                    controller.select(controller.modes.single { it.id == requested })
                    val powerSave = activity.getSystemService(PowerManager::class.java).isPowerSaveMode
                    assertEquals(if (powerSave) 0 else requested, activity.window.attributes.preferredDisplayModeId)
                    assertEquals(0f, activity.window.attributes.preferredRefreshRate, 0f)
                    evidence.putString("displayModes", supported.joinToString { "${it.modeId}:${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate}" })
                    evidence.putString("windowRequest", "${activity.packageName} display=${display.displayId} ${current.physicalWidth}x${current.physicalHeight} selected=$requested powerSave=$powerSave preferredDisplayModeId=${activity.window.attributes.preferredDisplayModeId}")
                }
                scenario.moveToState(Lifecycle.State.STARTED)
                scenario.onActivity { assertEquals(0, it.window.attributes.preferredDisplayModeId) }
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { activity ->
                    val powerSave = activity.getSystemService(PowerManager::class.java).isPowerSaveMode
                    assertEquals(if (powerSave) 0 else requested, activity.window.attributes.preferredDisplayModeId)
                    activity.windowDisplayModes.select(null)
                    assertEquals(0, activity.window.attributes.preferredDisplayModeId)
                }
                instrumentation.addResults(evidence)
            }
        } finally {
            prefs.edit().putString(WindowDisplayModes.MODE, old).commit()
        }
    }
}

@RunWith(AndroidJUnit4::class)
class WindowDisplayModeChooserTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactRateOpensDetailedChoicesAndHelpWithoutChangingSelection() {
        val mode = WindowMode(0, 1, 1272, 2800, 165f)
        val full = "165 Hz · 1272 × 2800"
        var changes = 0
        lateinit var info: String
        lateinit var help: String
        lateinit var auto: String
        val title = uiText("Preferred refresh rate", "首选刷新率")
        ui.setContent {
            var selected by remember { mutableStateOf<WindowMode?>(mode) }
            info = stringResource(R.string.setting_info, title)
            help = uiText("Lists the modes Android offers at this resolution. Battery Saver releases the request; the system decides the active rate.",
                "只列出 Android 在当前分辨率提供的模式。省电时暂停请求，实际刷新率由系统决定。")
            auto = stringResource(R.string.pref_follow_system)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                Box(Modifier.width(310.dp)) {
                    StackLifeTheme(Appearance()) {
                        SettingsHelpHost { WindowDisplayModePreference(listOf(mode), selected) { changes++; selected = it } }
                    }
                }
            }
        }
        ui.waitForIdle()
        fun assertSingleLine(text: String) {
            ui.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                val result = mutableListOf<TextLayoutResult>()
                assertTrue(get(result))
                val layout = result.single()
                val diagnostics = "$text: lines=${layout.lineCount}, size=${layout.size}, constraints=${layout.layoutInput.constraints}, " +
                    "paragraph=${layout.multiParagraph.width}×${layout.multiParagraph.height}, ellipsized=${layout.isLineEllipsized(0)}"
                assertEquals(diagnostics, 1, layout.lineCount)
                assertFalse(diagnostics, layout.hasVisualOverflow)
            }
        }
        assertSingleLine(title)
        assertSingleLine("165 Hz")
        ui.onNodeWithText("165 Hz").assertIsDisplayed()
        ui.onNodeWithText(full).assertDoesNotExist()
        ui.onNodeWithContentDescription(info).assertDoesNotExist()
        ui.onNodeWithTag("window-display-mode").performClick()
        ui.onNodeWithContentDescription(info).performClick()
        ui.onNodeWithText(help).assertIsDisplayed()
        ui.onNodeWithContentDescription(info).performClick()
        ui.onNodeWithText(help).assertDoesNotExist()
        ui.onNodeWithText(full).assertIsSelected()
        ui.runOnIdle { assertEquals(0, changes) }
        ui.onNodeWithText(auto).performClick()
        ui.onNodeWithText(auto).assertIsDisplayed()
        if (title == "首选刷新率") assertSingleLine(title)
        assertSingleLine(auto)
        ui.onNodeWithContentDescription(info).assertDoesNotExist()
        ui.runOnIdle { assertEquals(1, changes) }
    }
}
