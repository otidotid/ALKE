package com.otidotid.alke.widget

import android.content.Context
import android.content.Intent
import com.otidotid.alke.ui.MainActivity

/**
 * Typed, allowlisted entry from home-screen widgets. Never accepts arbitrary destinations.
 * CLEAR_TOP + SINGLE_TOP returns to an already running MainActivity rather than stacking another
 * activity. MainActivity handles both cold launch and onNewIntent.
 */
object WidgetNavigation {
    const val EXTRA_WIDGET_ACTION = "com.otidotid.alke.extra.WIDGET_ACTION"
    const val ACTION_HEART_RATE_TIMELINE = "com.otidotid.alke.action.OPEN_HR_TIMELINE"
    const val ROUTE_HEART_RATE_TIMELINE = "alke_hr_timeline"
    const val ACTION_STRESS = "com.otidotid.alke.action.OPEN_STRESS"
    const val ACTION_COACH_CHAT = "com.otidotid.alke.action.OPEN_COACH_CHAT"
    const val ROUTE_STRESS = "stress"
    const val ROUTE_COACH_CHAT = "coach"
    const val ACTION_HYDRATION = "com.otidotid.alke.action.OPEN_HYDRATION"
    const val ACTION_FOOD = "com.otidotid.alke.action.OPEN_FOOD_LOG"
    const val ACTION_JOURNAL = "com.otidotid.alke.action.OPEN_JOURNAL"
    const val ROUTE_HYDRATION = "hydration"
    const val ROUTE_FOOD_LOG = "alke_reminder_food"
    const val ROUTE_JOURNAL_LOG = "alke_reminder_journal"

    fun heartRateTimelineIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = ACTION_HEART_RATE_TIMELINE
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

    fun routeForAction(action: String?): String? = when (action) {
        ACTION_HEART_RATE_TIMELINE -> ROUTE_HEART_RATE_TIMELINE
        ACTION_STRESS -> ROUTE_STRESS
        ACTION_COACH_CHAT -> ROUTE_COACH_CHAT
        ACTION_HYDRATION -> ROUTE_HYDRATION
        ACTION_FOOD -> ROUTE_FOOD_LOG
        ACTION_JOURNAL -> ROUTE_JOURNAL_LOG
        else -> null
    }
}
