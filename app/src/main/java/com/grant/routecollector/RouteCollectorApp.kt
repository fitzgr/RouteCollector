package com.grant.routecollector

import android.app.Application
import com.grant.routecollector.integration.EngineRouteMonitor
import com.grant.routecollector.integration.CommaDisplayMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class RouteCollectorApp : Application() {
    internal val commaDisplayMonitor by lazy {
        CommaDisplayMonitor(this, CoroutineScope(SupervisorJob() + Dispatchers.Main), engineRouteMonitor.activityResumed)
    }

    internal val engineRouteMonitor by lazy {
        EngineRouteMonitor(this, CoroutineScope(SupervisorJob() + Dispatchers.Main))
    }
}
