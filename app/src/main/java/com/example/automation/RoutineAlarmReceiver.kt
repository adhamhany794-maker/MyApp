package com.example.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.PreferencesManager
import com.example.data.local.AppDatabase
import com.example.models.AppLanguage
import com.example.models.ContactPriority
import com.example.models.EventCategory
import com.example.repositories.SmartCompanionRepository
import com.example.simulation.AndroidPhoneControlGateway
import com.example.simulation.PhoneControlManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class RoutineAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val routineId = intent.getStringExtra(AndroidRoutineAlarmScheduler.EXTRA_ROUTINE_ID) ?: return
        val eventType = intent.getStringExtra(AndroidRoutineAlarmScheduler.EXTRA_EVENT_TYPE) ?: return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                handleAlarmEvent(appContext, routineId, eventType)
            } finally {
                pendingResult.finish()
            }
        }
    }

    internal suspend fun handleAlarmEvent(
        context: Context,
        routineId: String,
        eventType: String,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val db = AppDatabase.getInstance(context)
        val prefs = PreferencesManager(context)
        val repository = SmartCompanionRepository(db, prefs)

        val appPrefs = repository.preferences.first()
        val isArabic = appPrefs.language == AppLanguage.ARABIC

        val phoneControlManager = PhoneControlManager(AndroidPhoneControlGateway(context))
        val backupStore = SharedPreferencesRoutineStateBackupStore(context)
        val controller = RoutinePhoneController(phoneControlManager, backupStore)
        val scheduler = AndroidRoutineAlarmScheduler(context)

        when (eventType) {
            AndroidRoutineAlarmScheduler.EVENT_START -> {
                RoutineExecutionHandler.executeStart(
                    context = context,
                    repository = repository,
                    controller = controller,
                    routineId = routineId,
                    isArabic = isArabic,
                    isAutomationPaused = appPrefs.isAutomationPaused,
                    triggerSource = "Exact Alarm",
                    nowMillis = nowMillis
                )
            }

            AndroidRoutineAlarmScheduler.EVENT_END -> {
                RoutineExecutionHandler.executeEnd(
                    context = context,
                    repository = repository,
                    controller = controller,
                    routineId = routineId,
                    isArabic = isArabic,
                    triggerSource = "Exact Alarm",
                    nowMillis = nowMillis
                )
            }
        }

        // Schedule next upcoming start/end events for all routines
        val latestRoutines = repository.getAllRoutinesOnce()
        scheduler.rescheduleAll(latestRoutines, nowMillis = nowMillis + 1_000L)
    }
}
