package io.github.nakanomk.stacklife.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.RemoteViews
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.StackLifeApplication
import io.github.nakanomk.stacklife.i18n.AppLanguage
import io.github.nakanomk.stacklife.planner.PlannerQuery
import io.github.nakanomk.stacklife.planner.Terms
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class TodayWidgetProvider : ScheduleWidgetProvider()
class WeekWidgetProvider : ScheduleWidgetProvider()
class TimelineWidgetProvider : ScheduleWidgetProvider()
class TipWidgetProvider : ScheduleWidgetProvider()

abstract class ScheduleWidgetProvider : AppWidgetProvider() {
    private fun update(context: Context) = WorkspaceWidgets.schedule(context.applicationContext, goAsync())
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val kind = WidgetKind.entries.single { it.provider == javaClass }
        io.github.nakanomk.stacklife.archive.BackupWidgetTemplates.applyToNew(context, manager, ids, kind)
        update(context)
    }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = update(context)
    override fun onDeleted(context: Context, ids: IntArray) {
        WidgetPositions.clear(context, ids)
        update(context)
    }
    override fun onRestored(context: Context, oldIds: IntArray, newIds: IntArray) {
        WidgetPositions.clear(context, oldIds)
        WidgetPositions.clear(context, newIds)
        // AppWidgetProvider dispatches onUpdate(newIds) immediately after this callback.
    }
    override fun onDisabled(context: Context) = update(context)
}

/** Non-exported recipient of system clock changes, our own immutable controls and the one-shot boundary alarm. */
class WidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            CONTROL -> return applyControl(context, intent)
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> WidgetPositions.invalidate(context)
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                WidgetPositions.invalidate(context)
                WidgetPreviews.ensure(context)
            }
            REFRESH, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_DATE_CHANGED, Intent.ACTION_LOCALE_CHANGED -> Unit
            else -> return
        }
        WorkspaceWidgets.schedule(context.applicationContext, goAsync())
    }

    private fun applyControl(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val fields = uri.pathSegments
        if (uri.scheme != "stacklife-widget" || uri.host != "control" || fields.size < 2) return
        val id = fields[0].toIntOrNull() ?: return
        val manager = AppWidgetManager.getInstance(context)
        val provider = manager.getAppWidgetInfo(id)?.provider ?: return
        val kind = WidgetKind.entries.singleOrNull { provider == ComponentName(context, it.provider) } ?: return
        if (kind == WidgetKind.TIP) return // This provider never has a navigation control.
        if (kind == WidgetKind.TIMELINE) {
            if (fields[1] != "timeline" || fields.size != 3) return
            WidgetPositions.navigate(context, id, uri)
            WorkspaceWidgets.schedule(context.applicationContext, goAsync())
            return
        }
        if (fields.size != 4) return
        val value = fields[2].toLongOrNull() ?: return
        val date = fields[3].toLongOrNull() ?: return
        if ((kind == WidgetKind.TODAY && date != LocalDate.now().toEpochDay()) ||
            !WidgetPositions.dateMatches(context, id, date, System.currentTimeMillis())) {
            WorkspaceWidgets.schedule(context.applicationContext, goAsync())
            return
        }
        val patch = Bundle()
        when (fields[1]) {
            "week" -> {
                if (kind != WidgetKind.WEEK) return
                patch.putLong(PICKED_WEEK, value)
                patch.putInt(PAGE_START, -1)
            }
            "page" -> {
                if (value !in 0..Int.MAX_VALUE.toLong()) return
                patch.putInt(PAGE_START, value.toInt())
                patch.putLong(PAGE_DATE, date)
            }
            else -> return
        }
        // Options belong to this host instance; removing it drops its navigation without leaving a local id behind.
        io.github.nakanomk.stacklife.archive.DevicePreferenceGate.change { manager.updateAppWidgetOptions(id, patch) }
    }
}

internal object WorkspaceWidgets {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var active: Job? = null // Both scheduling and publication are serialized on the broadcast (main) thread.

    fun refresh(context: Context) {
        context.sendBroadcast(Intent(context, WidgetRefreshReceiver::class.java).setAction(REFRESH))
    }

    fun schedule(app: Context, pending: BroadcastReceiver.PendingResult) {
        active?.cancel()
        active = scope.launch {
            val manager = AppWidgetManager.getInstance(app)
            val days = manager.getAppWidgetIds(ComponentName(app, TodayWidgetProvider::class.java))
            val weeks = manager.getAppWidgetIds(ComponentName(app, WeekWidgetProvider::class.java))
            val timelines = manager.getAppWidgetIds(ComponentName(app, TimelineWidgetProvider::class.java))
            val tips = manager.getAppWidgetIds(ComponentName(app, TipWidgetProvider::class.java))
            val all = days + weeks + timelines + tips
            if (all.isEmpty()) {
                boundary(app, null)
                return@launch
            }
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val context = if (app.resources.configuration.locales[0] == AppLanguage.locale) app else
                app.createConfigurationContext(Configuration().apply { setLocale(AppLanguage.locale) })
            var expiry = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            try {
                withTimeout(8_000L) {
                    withContext(Dispatchers.IO) {
                        val planner = (app as StackLifeApplication).planner
                        val day = if (days.isNotEmpty()) planner.widgetDay(now, zone) else null
                        val terms = if (weeks.isNotEmpty()) planner.observe(PlannerQuery.Terms).first() as Terms else null
                        val tip = if (tips.isNotEmpty()) planner.widgetTip(now, zone) else null
                        val weekSnapshots = mutableMapOf<LocalDate?, WidgetSnapshot>()
                        for (id in all) {
                            ensureActive()
                            val options = manager.getAppWidgetOptions(id)
                            val snapshot = when (id) {
                                in days -> requireNotNull(day)
                                in tips -> requireNotNull(tip)
                                in weeks -> {
                                    val picked = options.getLong(PICKED_WEEK, FOLLOW).takeUnless { it == FOLLOW }?.let(LocalDate::ofEpochDay)
                                    weekSnapshots.getOrPut(picked) { planner.widgetWeek(requireNotNull(terms), picked, now, zone) }
                                }
                                else -> planner.widgetTimeline(now, zone, WidgetPositions.get(context, id),
                                    timelineCapacity(options, context.resources.configuration.fontScale))
                            }
                            val views = widgetViews(context, id, options, snapshot, now.toEpochMilli())
                            // Cancellation of a superseded generation prevents this handoff, including after blocking I/O.
                            withContext(Dispatchers.Main.immediate) {
                                manager.updateAppWidget(id, views)
                                val position = snapshot.timeline?.position
                                if (position != null) WidgetPositions.put(context, id, position)
                                else if (snapshot.tip == null) WidgetPositions.setDate(context, id, snapshot.date.toEpochDay(),
                                    now.atZone(snapshot.zone).toLocalDate().plusDays(1).atStartOfDay(snapshot.zone).toInstant().toEpochMilli())
                                expiry = minOf(expiry, snapshot.nextRefresh)
                            }
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                showError(context, manager, all)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("WorkspaceWidgets", "Widget update failed: ${error.javaClass.simpleName}")
                showError(context, manager, all)
            }
            boundary(app, expiry)
        }.also { job -> job.invokeOnCompletion { pending.finish() } }
    }

    private fun showError(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget_error)
        views.setTextViewText(R.id.widget_message, context.getString(R.string.widget_retry))
        views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getBroadcast(context, 0,
            Intent(context, WidgetRefreshReceiver::class.java).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE))
        manager.updateAppWidget(ids, views)
    }

    /** No periodic work or permission prompt. With exact alarms unavailable the host can update late in idle. */
    private fun boundary(context: Context, millis: Long?) {
        val alarms = checkNotNull(context.getSystemService(AlarmManager::class.java))
        val intent = Intent(context, WidgetRefreshReceiver::class.java).setAction(REFRESH)
        val pending = PendingIntent.getBroadcast(context, 1, intent, PendingIntent.FLAG_IMMUTABLE or
            if (millis == null) PendingIntent.FLAG_NO_CREATE else 0) ?: return
        if (millis == null) {
            alarms.cancel(pending)
            pending.cancel()
        } else if (Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms()) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC, millis, pending)
        } else {
            try { alarms.setExactAndAllowWhileIdle(AlarmManager.RTC, millis, pending) }
            catch (_: SecurityException) { alarms.setAndAllowWhileIdle(AlarmManager.RTC, millis, pending) }
        }
    }
}
