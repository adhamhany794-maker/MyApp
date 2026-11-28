package com.example.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.example.data.PreferencesManager
import com.example.data.local.AppDatabase
import com.example.models.AppLanguage
import com.example.models.InterruptionType
import com.example.models.SoundMode
import com.example.repositories.SmartCompanionRepository
import com.example.simulation.AndroidPhoneControlGateway
import com.example.simulation.PhoneControlManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class IncomingCallStateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return

        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()

        val db = AppDatabase.getInstance(context)
        val prefs = PreferencesManager(context)
        val repo = SmartCompanionRepository(db, prefs)
        val phoneControl = PhoneControlManager(AndroidPhoneControlGateway(context))
        val backupStore = SharedPreferencesEmergencyBypassBackupStore(context)
        val bypassController = EmergencyBypassController(phoneControl, backupStore)

        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                if (incomingNumber.isBlank()) return
                CoroutineScope(Dispatchers.IO).launch {
                    val contacts = repo.getAllContactsOnce()
                    val repeatRules = repo.getAllRepeatCallerRulesOnce()
                    val preferences = repo.preferences.first()

                    val isEmergency = EmergencyPhoneNumberUtils.findMatchingEmergencyContact(
                        senderName = null,
                        senderPhoneNumber = incomingNumber,
                        contacts = contacts
                    ) != null

                    if (isEmergency) {
                        bypassController.handleIncomingCommunication(
                            senderName = null,
                            senderPhoneNumber = incomingNumber,
                            interruptionType = InterruptionType.CALL,
                            contacts = contacts,
                            isStarredInOs = false,
                            isArabic = preferences.language == AppLanguage.ARABIC,
                            notificationKey = "ringing_$incomingNumber"
                        )
                        return@launch
                    }

                    val tracker = RepeatCallTracker()
                    val eval = RepeatCallPolicyResolver.resolveAndEvaluate(
                        rawPhoneNumber = incomingNumber,
                        repeatCallsConfig = preferences.repeatCallsConfig,
                        repeatCallerRules = repeatRules,
                        tracker = tracker
                    )

                    if (eval.isAllowed) {
                        val deviceState = phoneControl.refreshPermissionAndDeviceState()
                        if (deviceState.hasDndAccess &&
                            (deviceState.currentRingerMode != SoundMode.SOUND || deviceState.isDndEnabled)
                        ) {
                            backupStore.saveIfAbsent(
                                EmergencyBypassBackup(
                                    previousRingerMode = deviceState.currentRingerMode,
                                    previousInterruptionFilter = deviceState.currentInterruptionFilter,
                                    notificationKey = "repeat_ringing_$incomingNumber",
                                    savedAtMillis = System.currentTimeMillis()
                                )
                            )
                            phoneControl.applyEmergencyBypass()
                        }
                    }
                }
            }

            TelephonyManager.EXTRA_STATE_IDLE -> {
                CoroutineScope(Dispatchers.IO).launch {
                    bypassController.restoreAfterBypass()
                }
            }
        }
    }
}
