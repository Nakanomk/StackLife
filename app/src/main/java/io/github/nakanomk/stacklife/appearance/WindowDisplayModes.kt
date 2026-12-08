package io.github.nakanomk.stacklife.appearance

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

// Adapted from jay3-yy/BiliPai AppDisplayModePreference.kt (6f33ca1e, GPL-3.0).
// Mode IDs are local to a display. Persist its description as well, so a recycled ID
// cannot turn a saved preference into a request for a different resolution or rate.
internal data class WindowMode(val displayId: Int, val id: Int, val width: Int, val height: Int, val hz: Float) {
    val key = "$displayId:$id:$width:$height:${hz.toBits()}"
}

internal fun modesAtResolution(width: Int, height: Int, modes: List<WindowMode>): List<WindowMode> =
    modes.filter { it.width == width && it.height == height }
        .sortedWith(compareByDescending<WindowMode> { it.hz }.thenBy { it.id })

internal fun preferredWindowMode(modes: List<WindowMode>, key: String?): WindowMode? =
    if (key == null) null else modes.firstOrNull { it.key == key }

internal fun windowModeVote(preference: WindowMode?, powerSave: Boolean): Int =
    if (powerSave) 0 else preference?.id ?: 0

/** Per-activity window preference. There is no display vote outside the resumed lifecycle. */
internal class WindowDisplayModes(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    internal companion object {
        const val PREFERENCES = "local_window_display"
        const val MODE = "mode"
    }

    private val preferences = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val power = activity.getSystemService(PowerManager::class.java)
    private val displays = activity.getSystemService(DisplayManager::class.java)
    private var resumed = false
    var modes by mutableStateOf(emptyList<WindowMode>())
        private set
    var selected by mutableStateOf<WindowMode?>(null)
        private set

    private val displayChanges = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) = refresh()
    }
    private val powerChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = applyPreference()
    }
    private val preferenceChanges = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == MODE || key == null) applyPreference()
    }

    override fun onResume(owner: LifecycleOwner) {
        resumed = true
        displays.registerDisplayListener(displayChanges, null)
        activity.registerReceiver(powerChanges, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        preferences.registerOnSharedPreferenceChangeListener(preferenceChanges)
        refresh()
    }

    override fun onPause(owner: LifecycleOwner) {
        resumed = false
        displays.unregisterDisplayListener(displayChanges)
        activity.unregisterReceiver(powerChanges)
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceChanges)
        vote(0)
    }

    fun select(mode: WindowMode?) {
        if (!resumed) return
        // A dialog can outlive its original display configuration. Recheck before saving.
        refresh()
        if (mode != null && mode !in modes) return
        preferences.edit().putString(MODE, mode?.key).apply()
    }

    private fun refresh() {
        if (!resumed) return
        @Suppress("DEPRECATION")
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display else activity.windowManager.defaultDisplay
        modes = display?.takeIf(Display::isValid)?.let {
            val current = it.mode
            modesAtResolution(current.physicalWidth, current.physicalHeight, it.supportedModes.map { mode ->
                WindowMode(it.displayId, mode.modeId, mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
            })
        }.orEmpty()
        applyPreference()
    }

    private fun applyPreference() {
        if (!resumed) return
        selected = preferredWindowMode(modes, preferences.getString(MODE, null))
        vote(windowModeVote(selected, power.isPowerSaveMode))
    }

    private fun vote(id: Int) {
        val window = activity.window
        val attrs = window.attributes
        if (attrs.preferredDisplayModeId == id && attrs.preferredRefreshRate == 0f) return
        attrs.preferredDisplayModeId = id
        attrs.preferredRefreshRate = 0f
        window.attributes = attrs
    }
}
