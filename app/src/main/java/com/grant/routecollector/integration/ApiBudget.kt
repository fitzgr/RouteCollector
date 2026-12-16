package com.grant.routecollector.integration

import android.content.Context
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow

/** Conservative local request-attempt accounting. Not provider billing data. */
internal object ApiBudget {
    data class Usage(val month: String, val day: String, val flow: Int, val incidents: Int, val today: Int) {
        val total: Int get() = flow + incidents
    }
    val revision = MutableStateFlow(0)
    private fun prefs(context: Context, provider: String) =
        context.getSharedPreferences("drivebuddy_api_budget_" + provider, Context.MODE_PRIVATE)
    fun ceiling(monthly: Int, percent: Int): Int = (monthly.toLong() * percent / 100).toInt()
    @Synchronized fun usage(context: Context, provider: String): Usage {
        val p = prefs(context, provider)
        val day = LocalDate.now(ZoneOffset.UTC).toString()
        val month = day.take(7)
        val sameMonth = p.getString("month", "") == month
        return Usage(month, day, if (sameMonth) p.getInt("flow", 0) else 0,
            if (sameMonth) p.getInt("incidents", 0) else 0,
            if (p.getString("day", "") == day) p.getInt("today", 0) else 0)
    }
    @Synchronized fun reserve(context: Context, provider: String, endpoint: String, monthly: Int, daily: Int, percent: Int): Boolean {
        require(endpoint == "flow" || endpoint == "incidents")
        val u = usage(context, provider)
        if (monthly <= 0 || u.total >= ceiling(monthly, percent) || (daily > 0 && u.today >= daily)) return false
        val ok = prefs(context, provider).edit().putString("month", u.month).putString("day", u.day)
            .putInt("flow", u.flow + if (endpoint == "flow") 1 else 0)
            .putInt("incidents", u.incidents + if (endpoint == "incidents") 1 else 0)
            .putInt("today", u.today + 1).commit()
        if (ok) revision.value++
        return ok
    }
}
