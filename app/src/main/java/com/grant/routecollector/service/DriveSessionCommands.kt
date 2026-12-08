package com.grant.routecollector.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.grant.routecollector.data.TrackingState

/** Shared by manual controls and the engine monitor. Called on the main thread. */
internal object DriveSessionCommands {
    fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun start(context: Context): Boolean {
        if (TrackingState.activeDriveId.value != null || !hasLocationPermission(context)) return false
        return dispatch(context, DriveTrackingService.ACTION_START) { ContextCompat.startForegroundService(context, it) }
    }

    fun stop(context: Context, driveId: Long): Boolean {
        if (TrackingState.activeDriveId.value != driveId) return false
        return dispatch(context, DriveTrackingService.ACTION_STOP) {
            context.startService(it.putExtra(DriveTrackingService.EXTRA_DRIVE_ID, driveId))
        }
    }

    private inline fun dispatch(context: Context, action: String, send: (Intent) -> Unit): Boolean {
        if (TrackingState.driveTransitionPending.value) return false
        TrackingState.driveTransitionPending.value = true
        return try {
            send(Intent(context, DriveTrackingService::class.java).setAction(action))
            true
        } catch (e: RuntimeException) {
            TrackingState.driveTransitionPending.value = false
            Log.w("DriveSession", "Could not dispatch $action", e)
            TrackingState.postDriverAlert("Could not change recording state")
            false
        }
    }
}
