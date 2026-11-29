package com.example.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.data.PreferencesManager
import com.example.data.local.AppDatabase
import com.example.models.AppLanguage
import com.example.repositories.SmartCompanionRepository
import com.example.simulation.AndroidPhoneControlGateway
import com.example.simulation.PhoneControlGateway
import com.example.simulation.PhoneControlManager
import com.google.android.gms.location.GeofencingEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class RoutineGeofenceReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val geofencingEvent = GeofencingEvent.fromIntent(intent) ?: return
        if (geofencingEvent.hasError()) {
            Log.w(TAG, "Geofencing error code=${geofencingEvent.errorCode}")
            return
        }
        val transitionType = geofencingEvent.geofenceTransition
        val triggeringIds = geofencingEvent.triggeringGeofences
            ?.mapNotNull { it.requestId }
            .orEmpty()
        if (triggeringIds.isEmpty()) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                handleGeofenceTransition(
                    context = appContext,
                    transitionType = transitionType,
                    routineIds = triggeringIds
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    internal suspend fun handleGeofenceTransition(
        context: Context,
        transitionType: Int,
        routineIds: List<String>,
        nowMillis: Long = System.currentTimeMillis(),
        repositoryOverride: SmartCompanionRepository? = null,
        phoneControlGatewayOverride: PhoneControlGateway? = null,
        backupStoreOverride: RoutineStateBackupStore? = null
    ) {
        val repository = repositoryOverride ?: SmartCompanionRepository(
            AppDatabase.getInstance(context),
            PreferencesManager(context)
        )
        val appPrefs = repository.preferences.first()
        val isArabic = appPrefs.language == AppLanguage.ARABIC

        val phoneControlManager = PhoneControlManager(
            phoneControlGatewayOverride ?: AndroidPhoneControlGateway(context)
        )
        val backupStore = backupStoreOverride ?: SharedPreferencesRoutineStateBackupStore(context)
        val controller = RoutinePhoneController(phoneControlManager, backupStore)

        for (routineId in routineIds) {
            val routine = repository.getRoutineById(routineId) ?: continue
            when (RoutineGeofenceMapper.mapTransitionToAction(transitionType, routine)) {
                GeofenceRoutineAction.START_ROUTINE -> {
                    RoutineExecutionHandler.executeStart(
                        context = context,
                        repository = repository,
                        controller = controller,
                        routineId = routineId,
                        isArabic = isArabic,
                        isAutomationPaused = appPrefs.isAutomationPaused,
                        triggerSource = if (isArabic) "السياج الجغرافي" else "Location Geofence",
                        nowMillis = nowMillis
                    )
                }
                GeofenceRoutineAction.END_ROUTINE -> {
                    RoutineExecutionHandler.executeEnd(
                        context = context,
                        repository = repository,
                        controller = controller,
                        routineId = routineId,
                        isArabic = isArabic,
                        triggerSource = if (isArabic) "السياج الجغرافي" else "Location Geofence",
                        nowMillis = nowMillis
                    )
                }
                GeofenceRoutineAction.IGNORE -> Unit
            }
        }
    }

    private companion object {
        const val TAG = "RoutineGeofenceReceiver"
    }
}
