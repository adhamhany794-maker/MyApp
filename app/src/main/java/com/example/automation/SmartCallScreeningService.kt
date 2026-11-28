package com.example.automation

import android.net.Uri
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import androidx.annotation.RequiresApi
import com.example.data.PreferencesManager
import com.example.data.local.AppDatabase
import com.example.repositories.SmartCompanionRepository
import com.example.simulation.AndroidPhoneControlGateway
import com.example.simulation.PhoneControlManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@RequiresApi(Build.VERSION_CODES.Q)
class SmartCallScreeningService : CallScreeningService() {

    private val scope = CoroutineScope(Dispatchers.IO)

    override fun onScreenCall(callDetails: Call.Details) {
        val handle: Uri? = callDetails.handle
        val rawNumber = handle?.schemeSpecificPart.orEmpty()
        val normalized = EmergencyPhoneNumberUtils.normalizePhoneNumber(rawNumber)

        val app = applicationContext
        val db = AppDatabase.getInstance(app)
        val prefs = PreferencesManager(app)
        val repo = SmartCompanionRepository(db, prefs)
        val phoneControl = PhoneControlManager(AndroidPhoneControlGateway(app))
        val backupStore = SharedPreferencesEmergencyBypassBackupStore(app)

        scope.launch {
            val contacts = repo.getAllContactsOnce()
            val repeatRules = repo.getAllRepeatCallerRulesOnce()
            val preferences = repo.preferences.first()

            val emergencyMatch = EmergencyPhoneNumberUtils.findMatchingEmergencyContact(
                senderName = null,
                senderPhoneNumber = normalized,
                contacts = contacts
            )

            if (emergencyMatch != null) {
                val response = CallScreeningService.CallResponse.Builder()
                    .setDisallowCall(false)
                    .setRejectCall(false)
                    .setSilenceCall(false)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
                respondToCall(callDetails, response)
                return@launch
            }

            val tracker = RepeatCallTracker()
            val eval = RepeatCallPolicyResolver.resolveAndEvaluate(
                rawPhoneNumber = normalized,
                repeatCallsConfig = preferences.repeatCallsConfig,
                repeatCallerRules = repeatRules,
                tracker = tracker
            )

            if (eval.isAllowed) {
                val deviceState = phoneControl.refreshPermissionAndDeviceState()
                if (deviceState.hasDndAccess) {
                    backupStore.saveIfAbsent(
                        EmergencyBypassBackup(
                            previousRingerMode = deviceState.currentRingerMode,
                            previousInterruptionFilter = deviceState.currentInterruptionFilter,
                            notificationKey = "call_$normalized",
                            savedAtMillis = System.currentTimeMillis()
                        )
                    )
                    phoneControl.applyEmergencyBypass()
                }

                val response = CallScreeningService.CallResponse.Builder()
                    .setDisallowCall(false)
                    .setRejectCall(false)
                    .setSilenceCall(false)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
                respondToCall(callDetails, response)
            } else {
                val response = CallScreeningService.CallResponse.Builder()
                    .setDisallowCall(false)
                    .build()
                respondToCall(callDetails, response)
            }
        }
    }
}
