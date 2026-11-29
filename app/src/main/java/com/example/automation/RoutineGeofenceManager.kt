package com.example.automation

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.models.GeofenceTriggerMode
import com.example.models.SmartRoutine
import com.example.models.TriggerType
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingClient
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

enum class GeofenceRoutineAction {
    START_ROUTINE,
    END_ROUTINE,
    IGNORE
}

object RoutineGeofenceMapper {
    const val DEFAULT_RADIUS_METERS = 150f
    const val MIN_RADIUS_METERS = 50f
    const val MAX_RADIUS_METERS = 2000f

    fun isLocationTrigger(type: TriggerType): Boolean {
        return type == TriggerType.LOCATION_ENTERED || type == TriggerType.LOCATION_EXITED
    }

    fun geofenceTransitionFlagsFor(mode: GeofenceTriggerMode): Int {
        return when (mode) {
            GeofenceTriggerMode.ON_ARRIVE -> Geofence.GEOFENCE_TRANSITION_ENTER
            GeofenceTriggerMode.ON_LEAVE -> Geofence.GEOFENCE_TRANSITION_EXIT
            GeofenceTriggerMode.BOTH ->
                Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT
        }
    }

    fun mapTransitionToAction(
        transitionType: Int,
        routine: SmartRoutine
    ): GeofenceRoutineAction {
        if (!routine.isEnabled || !isLocationTrigger(routine.trigger.type)) {
            return GeofenceRoutineAction.IGNORE
        }
        val mode = routine.trigger.geofenceTriggerMode
        return when (transitionType) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> when (mode) {
                GeofenceTriggerMode.ON_ARRIVE,
                GeofenceTriggerMode.BOTH -> GeofenceRoutineAction.START_ROUTINE
                GeofenceTriggerMode.ON_LEAVE -> GeofenceRoutineAction.IGNORE
            }
            Geofence.GEOFENCE_TRANSITION_EXIT -> when (mode) {
                GeofenceTriggerMode.ON_LEAVE -> GeofenceRoutineAction.START_ROUTINE
                GeofenceTriggerMode.BOTH -> GeofenceRoutineAction.END_ROUTINE
                GeofenceTriggerMode.ON_ARRIVE -> GeofenceRoutineAction.IGNORE
            }
            else -> GeofenceRoutineAction.IGNORE
        }
    }
}

object LocationPermissionFallbackResolver {

    fun needsBackgroundLocation(sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        return sdkInt >= Build.VERSION_CODES.Q
    }

    fun hasFineLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasBackgroundLocationPermission(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        if (!needsBackgroundLocation(sdkInt)) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun canRegisterGeofences(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        return hasFineLocationPermission(context) && hasBackgroundLocationPermission(context, sdkInt)
    }

    fun applyPermissionDeniedFallback(routine: SmartRoutine): SmartRoutine {
        if (!RoutineGeofenceMapper.isLocationTrigger(routine.trigger.type)) {
            return routine
        }
        return routine.copy(
            trigger = routine.trigger.copy(
                type = TriggerType.SPECIFIC_TIME
            )
        )
    }
}

data class GeofenceSyncResult(
    val registeredCount: Int = 0,
    val missingLocationPermission: Boolean = false
)

interface RoutineGeofenceSchedulerGateway {
    fun hasForegroundLocationPermission(): Boolean = true
    fun hasBackgroundLocationPermission(): Boolean = true
    fun syncGeofences(routines: List<SmartRoutine>): GeofenceSyncResult
    fun removeGeofence(routineId: String)
}

class NoOpRoutineGeofenceScheduler : RoutineGeofenceSchedulerGateway {
    val syncedSnapshots = mutableListOf<List<SmartRoutine>>()
    val removedRoutineIds = mutableListOf<String>()
    var foregroundAllowed: Boolean = true
    var backgroundAllowed: Boolean = true

    override fun hasForegroundLocationPermission(): Boolean = foregroundAllowed
    override fun hasBackgroundLocationPermission(): Boolean = backgroundAllowed

    override fun syncGeofences(routines: List<SmartRoutine>): GeofenceSyncResult {
        syncedSnapshots.add(routines)
        val activeGeofences = routines.filter {
            it.isEnabled &&
                RoutineGeofenceMapper.isLocationTrigger(it.trigger.type) &&
                it.trigger.hasRealPlace
        }
        if (activeGeofences.isNotEmpty() && (!foregroundAllowed || !backgroundAllowed)) {
            return GeofenceSyncResult(registeredCount = 0, missingLocationPermission = true)
        }
        return GeofenceSyncResult(registeredCount = activeGeofences.size, missingLocationPermission = false)
    }

    override fun removeGeofence(routineId: String) {
        removedRoutineIds.add(routineId)
    }
}

class AndroidRoutineGeofenceScheduler(
    private val context: Context
) : RoutineGeofenceSchedulerGateway {

    private val geofencingClient: GeofencingClient by lazy {
        LocationServices.getGeofencingClient(context.applicationContext)
    }

    override fun hasForegroundLocationPermission(): Boolean {
        return LocationPermissionFallbackResolver.hasFineLocationPermission(context)
    }

    override fun hasBackgroundLocationPermission(): Boolean {
        return LocationPermissionFallbackResolver.hasBackgroundLocationPermission(context)
    }

    @SuppressLint("MissingPermission")
    override fun syncGeofences(routines: List<SmartRoutine>): GeofenceSyncResult {
        val locationRoutines = routines.filter {
            it.isEnabled &&
                RoutineGeofenceMapper.isLocationTrigger(it.trigger.type) &&
                it.trigger.hasRealPlace
        }
        val pendingIntent = buildGeofencePendingIntent(context)
        geofencingClient.removeGeofences(pendingIntent)

        if (locationRoutines.isEmpty()) {
            return GeofenceSyncResult(registeredCount = 0, missingLocationPermission = false)
        }

        if (!LocationPermissionFallbackResolver.canRegisterGeofences(context)) {
            return GeofenceSyncResult(registeredCount = 0, missingLocationPermission = true)
        }

        val geofences = locationRoutines.mapNotNull { routine ->
            val lat = routine.trigger.latitude ?: return@mapNotNull null
            val lng = routine.trigger.longitude ?: return@mapNotNull null
            val radius = routine.trigger.radiusMeters.coerceIn(
                RoutineGeofenceMapper.MIN_RADIUS_METERS,
                RoutineGeofenceMapper.MAX_RADIUS_METERS
            )
            Geofence.Builder()
                .setRequestId(routine.id)
                .setCircularRegion(lat, lng, radius)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(
                    RoutineGeofenceMapper.geofenceTransitionFlagsFor(routine.trigger.geofenceTriggerMode)
                )
                .build()
        }

        if (geofences.isEmpty()) {
            return GeofenceSyncResult(registeredCount = 0, missingLocationPermission = false)
        }

        val request = GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
            .addGeofences(geofences)
            .build()

        return try {
            geofencingClient.addGeofences(request, pendingIntent)
                .addOnFailureListener { err ->
                    Log.w(TAG, "Failed to add geofences: ${err.message}")
                }
            GeofenceSyncResult(registeredCount = geofences.size, missingLocationPermission = false)
        } catch (_: SecurityException) {
            GeofenceSyncResult(registeredCount = 0, missingLocationPermission = true)
        }
    }

    override fun removeGeofence(routineId: String) {
        geofencingClient.removeGeofences(listOf(routineId))
    }

    companion object {
        private const val TAG = "RoutineGeofenceSched"
        const val ACTION_ROUTINE_GEOFENCE = "com.example.ACTION_ROUTINE_GEOFENCE"

        fun buildGeofencePendingIntent(context: Context): PendingIntent {
            val intent = Intent(context.applicationContext, RoutineGeofenceReceiver::class.java).apply {
                action = ACTION_ROUTINE_GEOFENCE
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            return PendingIntent.getBroadcast(
                context.applicationContext,
                7104,
                intent,
                flags
            )
        }
    }
}

object CurrentLocationFetcher {
    @SuppressLint("MissingPermission")
    suspend fun fetchCurrentCoordinates(context: Context): Pair<Double, Double>? {
        if (!LocationPermissionFallbackResolver.hasFineLocationPermission(context)) {
            return null
        }
        val client = LocationServices.getFusedLocationProviderClient(context.applicationContext)
        val fresh = suspendCancellableCoroutine<Pair<Double, Double>?> { cont ->
            val tokenSource = CancellationTokenSource()
            cont.invokeOnCancellation { tokenSource.cancel() }
            try {
                client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, tokenSource.token)
                    .addOnSuccessListener { loc ->
                        if (cont.isActive) {
                            cont.resume(loc?.let { it.latitude to it.longitude })
                        }
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(null)
            }
        }
        if (fresh != null) return fresh

        return suspendCancellableCoroutine { cont ->
            try {
                client.lastLocation
                    .addOnSuccessListener { loc ->
                        if (cont.isActive) {
                            cont.resume(loc?.let { it.latitude to it.longitude })
                        }
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }
}
