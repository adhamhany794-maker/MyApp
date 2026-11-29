package com.example.automation

import android.net.Uri
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@RequiresApi(Build.VERSION_CODES.Q)
class SmartCallScreeningService : CallScreeningService() {

    private val scope = CoroutineScope(Dispatchers.IO)

    override fun onScreenCall(callDetails: Call.Details) {
        val handle: Uri? = callDetails.handle
        val rawNumber = handle?.schemeSpecificPart.orEmpty()
        val app = applicationContext

        scope.launch {
            val outcome = RepeatCallIncomingCoordinator.resolveIncomingCallFromScreening(
                context = app,
                rawPhoneNumber = rawNumber
            )

            val response = if (outcome.isEmergency || outcome.isAllowed) {
                CallScreeningService.CallResponse.Builder()
                    .setDisallowCall(false)
                    .setRejectCall(false)
                    .setSilenceCall(false)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
            } else {
                CallScreeningService.CallResponse.Builder()
                    .setDisallowCall(false)
                    .build()
            }
            respondToCall(callDetails, response)
        }
    }
}
