package io.github.nakanomk.stacklife.widget

import android.appwidget.AppWidgetProvider
import kotlinx.serialization.Serializable

@Serializable internal enum class WidgetKind { TODAY, WEEK, TIMELINE, TIP }

internal val WidgetKind.provider: Class<out AppWidgetProvider>
    get() = when (this) {
        WidgetKind.TODAY -> TodayWidgetProvider::class.java
        WidgetKind.WEEK -> WeekWidgetProvider::class.java
        WidgetKind.TIMELINE -> TimelineWidgetProvider::class.java
        WidgetKind.TIP -> TipWidgetProvider::class.java
    }
