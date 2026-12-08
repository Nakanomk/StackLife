package io.github.nakanomk.stacklife.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.StackLifeApplication
import io.github.nakanomk.stacklife.appearance.PlannerAlertDialog
import io.github.nakanomk.stacklife.planner.PlannerQuery
import io.github.nakanomk.stacklife.planner.Terms
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import android.text.format.DateFormat
import androidx.compose.ui.graphics.toArgb
import io.github.nakanomk.stacklife.courses.courseColor
import io.github.nakanomk.stacklife.workspace.LocalWorkspaceFeedback
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.withContext

private val WidgetKind.label get() = when (this) {
    WidgetKind.TODAY -> R.string.widget_today
    WidgetKind.WEEK -> R.string.widget_week
    WidgetKind.TIMELINE -> R.string.widget_timeline
    WidgetKind.TIP -> R.string.widget_tip
}
private val WidgetKind.description get() = when (this) {
    WidgetKind.TODAY -> R.string.widget_today_description
    WidgetKind.WEEK -> R.string.widget_week_description
    WidgetKind.TIMELINE -> R.string.widget_timeline_description
    WidgetKind.TIP -> R.string.widget_tip_description
}
private val WidgetKind.previewLayout get() = when (this) {
    WidgetKind.TODAY -> R.layout.widget_preview_today
    WidgetKind.WEEK -> R.layout.widget_preview_week
    WidgetKind.TIMELINE -> R.layout.widget_preview_timeline
    WidgetKind.TIP -> R.layout.widget_preview_tip
}

/** Picker previews are public examples, never user titles or locations. Accepted previews are sent
 * once per design version; rejection leaves the previewImage/previewLayout intact. */
internal object WidgetPreviews {
    private const val VERSION = 1
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var checked = false
    @Synchronized fun ensure(context: Context) {
        if (Build.VERSION.SDK_INT < 35 || checked) return
        checked = true
        val app = context.applicationContext
        scope.launch {
            val manager = AppWidgetManager.getInstance(app)
            val prefs = app.getSharedPreferences("widget-picker-previews", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            for (kind in WidgetKind.entries) {
                if (prefs.getInt(kind.name, 0) == VERSION) continue
                if (prefs.getLong("retry:${kind.name}", 0) > now) continue
                val published = try {
                    manager.setWidgetPreview(ComponentName(app, kind.provider), AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
                        generatedExample(app, kind))
                } catch (e: RuntimeException) {
                    Log.w("WidgetPreviews", "Launcher preview unavailable: ${e.javaClass.simpleName}")
                    false
                }
                prefs.edit().apply {
                    if (published) { putInt(kind.name, VERSION); remove("retry:${kind.name}") }
                    else putLong("retry:${kind.name}", now + 86_400_000L)
                }.apply()
            }
        }
    }

    private fun generatedExample(context: Context, kind: WidgetKind): RemoteViews {
        val clock = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a",
            context.resources.configuration.locales[0])
        return RemoteViews(context.packageName, kind.previewLayout).apply {
            fun example(id: Int, hour: Int, minutes: Int) {
                val start = LocalTime.of(hour, 0)
                val detail = if (kind == WidgetKind.TIMELINE) context.getString(R.string.widget_minutes, minutes)
                    else clock.format(start.plusMinutes(minutes.toLong()))
                setTextViewText(id, clock.format(start) + (if (kind == WidgetKind.TIMELINE) " · " else "–") + detail)
            }
            example(R.id.widget_preview_time_1, 9, 30)
            if (kind != WidgetKind.TIP) example(R.id.widget_preview_time_2, 11, 45)
            if (kind == WidgetKind.WEEK) {
                setInt(R.id.widget_preview_swatch_1, "setBackgroundColor", courseColor("Example", 0).toArgb())
                setInt(R.id.widget_preview_swatch_2, "setBackgroundColor", courseColor("Example", 1).toArgb())
            }
        }
    }
}

@Composable
internal fun DesktopWidgetsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { AppWidgetManager.getInstance(context) }
    var kind by rememberSaveable { mutableStateOf(WidgetKind.TODAY) }
    var manual by rememberSaveable { mutableStateOf(!manager.isRequestPinAppWidgetSupported) }
    PlannerAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.widget_desktop)) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (option in WidgetKind.entries) FilterChip(selected = kind == option, onClick = { kind = option },
                    label = { Text(stringResource(option.label)) })
            }
            Text(stringResource(kind.description))
            key(kind) { LocalWidgetPreview(kind) }
            Text(stringResource(if (manual) R.string.widget_use_picker else R.string.widget_pin_hint))
        }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }, confirmButton = {
        if (!manual) TextButton(onClick = {
            val accepted = try { manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(ComponentName(context, kind.provider), null, null) }
                catch (_: IllegalStateException) { false }
                catch (_: SecurityException) { false }
                catch (_: IllegalArgumentException) { false }
            // Some launchers accept the request and immediately close their own confirmation.
            if (!accepted) manual = true
        }) { Text(stringResource(R.string.widget_pin)) }
    })
}

@Composable
private fun LocalWidgetPreview(kind: WidgetKind) {
    val context = LocalContext.current
    val model = LocalWorkspaceFeedback.current
    val scale = LocalDensity.current.fontScale
    val height = if (kind == WidgetKind.WEEK) (104 + 100 * scale).toInt() else (56 + 96 * scale).toInt()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth.value.toInt()
        val options = remember(width, height) { Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
        } }
        val now = remember(kind) { Instant.now() }
        val preview by produceState<Result<RemoteViews>?>(null, context, kind, options, scale, model) {
            value = try { Result.success(withContext(Dispatchers.IO) {
                val api = model?.planner ?: (context.applicationContext as StackLifeApplication).planner
                val zone = ZoneId.systemDefault()
                val snapshot = when (kind) {
                    WidgetKind.TODAY -> api.widgetDay(now, zone)
                    WidgetKind.WEEK -> api.widgetWeek(api.observe(PlannerQuery.Terms).first() as Terms, null, now, zone)
                    WidgetKind.TIMELINE -> api.widgetTimeline(now, zone, null, timelineCapacity(options, scale))
                    WidgetKind.TIP -> api.widgetTip(now, zone)
                }
                widgetViews(context, AppWidgetManager.INVALID_APPWIDGET_ID, options, snapshot, now.toEpochMilli())
            }) } catch (cancel: CancellationException) { throw cancel } catch (e: Exception) { Result.failure(e) }
        }
        val views = preview?.getOrNull()
        if (views != null) key(views) {
            AndroidView(factory = { c -> views.apply(c, FrameLayout(c)) }, modifier = Modifier.fillMaxWidth().height(height.dp))
        } else Text(stringResource(if (preview == null) R.string.widget_loading else R.string.widget_preview_unavailable))
    }
}
