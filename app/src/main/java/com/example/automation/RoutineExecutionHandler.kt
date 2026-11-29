package com.example.automation

import android.content.Context
import com.example.models.ContactPriority
import com.example.models.EventCategory
import com.example.repositories.SmartCompanionRepository

object RoutineExecutionHandler {

    suspend fun executeStart(
        context: Context,
        repository: SmartCompanionRepository,
        controller: RoutinePhoneController,
        routineId: String,
        isArabic: Boolean,
        isAutomationPaused: Boolean,
        triggerSource: String,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val routine = repository.getRoutineById(routineId) ?: return
        if (!routine.isEnabled || isAutomationPaused) return

        val profiles = repository.getAllProfilesOnce()
        val contacts = repository.getAllContactsOnce()
        val hasEmergencyContacts = contacts.any { it.priorityLevel == ContactPriority.EMERGENCY }

        val outcome = controller.applyRoutineStart(
            routine = routine,
            profiles = profiles,
            isArabic = isArabic,
            timestampMillis = nowMillis,
            hasEmergencyContacts = hasEmergencyContacts
        )
        repository.addRoutineLog(outcome.logEntry)
        repository.upsertRoutine(
            routine.copy(
                executionCount = routine.executionCount + 1,
                lastExecutionResult = outcome.logEntry.note,
                lastExecutedAtMillis = nowMillis
            )
        )
        repository.logEvent(
            title = if (isArabic) "بدء روتين: ${routine.name}" else "Routine Started: ${routine.name}",
            category = EventCategory.ROUTINE,
            triggerSource = triggerSource,
            result = outcome.logEntry.note,
            explanation = outcome.logEntry.note,
            relatedRoutineName = routine.name
        )
        if (outcome.permissionRequired) {
            RoutineNotificationHelper.showDndPermissionRequiredNotification(
                context = context,
                routineName = routine.name,
                isArabic = isArabic
            )
        }
    }

    suspend fun executeEnd(
        context: Context,
        repository: SmartCompanionRepository,
        controller: RoutinePhoneController,
        routineId: String,
        isArabic: Boolean,
        triggerSource: String,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val routine = repository.getRoutineById(routineId)
        val routineName = routine?.name ?: routineId
        val outcome = controller.applyRoutineEnd(
            routineId = routineId,
            routineName = routineName,
            isArabic = isArabic,
            timestampMillis = nowMillis
        )
        repository.addRoutineLog(outcome.logEntry)
        if (routine != null) {
            val updated = if (routine.isOneTime) {
                routine.copy(
                    isEnabled = false,
                    lastExecutionResult = outcome.logEntry.note,
                    lastExecutedAtMillis = nowMillis
                )
            } else {
                routine.copy(
                    lastExecutionResult = outcome.logEntry.note,
                    lastExecutedAtMillis = nowMillis
                )
            }
            repository.upsertRoutine(updated)
        }
        repository.logEvent(
            title = if (isArabic) "انتهاء روتين: $routineName" else "Routine Ended: $routineName",
            category = EventCategory.ROUTINE,
            triggerSource = triggerSource,
            result = outcome.logEntry.note,
            explanation = outcome.logEntry.note,
            relatedRoutineName = routineName
        )
        if (outcome.permissionRequired) {
            RoutineNotificationHelper.showDndPermissionRequiredNotification(
                context = context,
                routineName = routineName,
                isArabic = isArabic
            )
        }
    }
}
