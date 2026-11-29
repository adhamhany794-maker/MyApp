package com.example

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.automation.GeofenceRoutineAction
import com.example.automation.InMemoryRoutineStateBackupStore
import com.example.automation.LocationPermissionFallbackResolver
import com.example.automation.NoOpRoutineAlarmScheduler
import com.example.automation.NoOpRoutineGeofenceScheduler
import com.example.automation.RoutineGeofenceMapper
import com.example.automation.RoutineGeofenceReceiver
import com.example.data.PreferencesManager
import com.example.data.local.AppDatabase
import com.example.data.local.EntityMappers.toDomain
import com.example.data.local.EntityMappers.toEntity
import com.example.models.ActionType
import com.example.models.AppLanguage
import com.example.models.DayFilter
import com.example.models.GeofenceTriggerMode
import com.example.models.RoutineLogEventType
import com.example.models.RuleAction
import com.example.models.RuleTrigger
import com.example.models.SimulatedLocation
import com.example.models.SmartRoutine
import com.example.models.SoundMode
import com.example.models.TriggerType
import com.example.repositories.SmartCompanionRepository
import com.example.simulation.PhoneControlGateway
import com.example.simulation.PhoneControlManager
import com.example.ui.screens.RuleBuilderScreen
import com.example.ui.theme.SmartCompanionTheme
import com.example.utils.stringsFor
import com.example.viewmodels.SmartCompanionViewModel
import com.google.android.gms.location.Geofence
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocationGeofenceRoutineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakePhoneControlGateway(
        var granted: Boolean = true,
        var ringerMode: SoundMode = SoundMode.SOUND,
        var interruptionFilter: Int = NotificationManager.INTERRUPTION_FILTER_ALL,
        var starredAllowed: Boolean = false
    ) : PhoneControlGateway {
        override fun isNotificationPolicyAccessGranted(): Boolean = granted
        override fun getCurrentRingerMode(): SoundMode = ringerMode
        override fun setRingerMode(mode: SoundMode): Boolean {
            if (!granted) return false
            ringerMode = mode
            return true
        }

        override fun isDndEnabled(): Boolean {
            return interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }

        override fun isStarredContactsAllowedInDnd(): Boolean = starredAllowed

        override fun setDoNotDisturb(enabled: Boolean, allowStarredContacts: Boolean): Boolean {
            if (!granted) return false
            interruptionFilter = if (enabled) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
            if (enabled && allowStarredContacts) {
                starredAllowed = true
            }
            return true
        }

        override fun getCurrentInterruptionFilter(): Int = interruptionFilter

        override fun setInterruptionFilter(filter: Int): Boolean {
            if (!granted) return false
            interruptionFilter = filter
            return true
        }

        override fun createDndAccessSettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
    }

    private fun buildLocationRoutine(
        id: String = "routine_office_geo",
        mode: GeofenceTriggerMode = GeofenceTriggerMode.BOTH,
        type: TriggerType = TriggerType.LOCATION_ENTERED,
        isEnabled: Boolean = true
    ): SmartRoutine {
        return SmartRoutine(
            id = id,
            name = "Office Quiet",
            description = "Quiet at office",
            isEnabled = isEnabled,
            trigger = RuleTrigger(
                type = type,
                hour = 9,
                minute = 0,
                dayFilter = DayFilter.WEEKDAYS,
                location = SimulatedLocation.WORKPLACE,
                placeName = "Office",
                latitude = 24.7136,
                longitude = 46.6753,
                radiusMeters = 150f,
                geofenceTriggerMode = mode,
                summary = "Office (150m)"
            ),
            conditions = emptyList(),
            actions = listOf(
                RuleAction(ActionType.SET_SOUND_MODE, SoundMode.SILENT.name, "Silent")
            ),
            exceptions = emptyList(),
            priority = 8,
            scheduleStartTime = "9:00 AM",
            scheduleEndTime = "5:00 PM",
            targetProfileId = null,
            lastExecutionResult = "Saved",
            lastExecutedAtMillis = null,
            executionCount = 0,
            skippedCount = 0,
            enableDoNotDisturb = true
        )
    }

    @Test
    fun `geofence mapping handles ON_ARRIVE, ON_LEAVE, BOTH, and disabled states`() {
        val arriveRoutine = buildLocationRoutine(mode = GeofenceTriggerMode.ON_ARRIVE, type = TriggerType.LOCATION_ENTERED)
        assertEquals(
            GeofenceRoutineAction.START_ROUTINE,
            RoutineGeofenceMapper.mapTransitionToAction(Geofence.GEOFENCE_TRANSITION_ENTER, arriveRoutine)
        )
        assertEquals(
            GeofenceRoutineAction.IGNORE,
            RoutineGeofenceMapper.mapTransitionToAction(Geofence.GEOFENCE_TRANSITION_EXIT, arriveRoutine)
        )
        assertEquals(
            Geofence.GEOFENCE_TRANSITION_ENTER,
            RoutineGeofenceMapper.geofenceTransitionFlagsFor(GeofenceTriggerMode.ON_ARRIVE)
        )

        val leaveRoutine = buildLocationRoutine(mode = GeofenceTriggerMode.ON_LEAVE, type = TriggerType.LOCATION_EXITED)
        assertEquals(
            GeofenceRoutineAction.IGNORE,
            RoutineGeofenceMapper.mapTransitionToAction(Geofence.GEOFENCE_TRANSITION_ENTER, leaveRoutine)
        )
        assertEquals(
            GeofenceRoutineAction.START_ROUTINE,
            RoutineGeofenceMapper.mapTransitionToAction(Geofence.GEOFENCE_TRANSITION_EXIT, leaveRoutine)
        )
        assertEquals(
            Geofence.GEOFENCE_TRANSITION_EXIT,
            RoutineGeofenceMapper.geofenceTransitionFlagsFor(GeofenceTriggerMode.ON_LEAVE)
        )

        val bothRoutine = buildLocationRoutine(mode = GeofenceTriggerMode.BOTH, type = TriggerType.LOCATION_ENTERED)
        assertEquals(
            GeofenceRoutineAction.START_ROUTINE,
            RoutineGeofenceMapper.mapTransitionToAction(Geofence.GEOFENCE_TRANSITION_ENTER, bothRoutine)
        )
        assertEquals(
            GeofenceRoutineAction.END_ROUTINE,
            RoutineGeofenceMapper.mapTransitionToAction(Geofence.GEOFENCE_TRANSITION_EXIT, bothRoutine)
        )
        assertEquals(
            Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT,
            RoutineGeofenceMapper.geofenceTransitionFlagsFor(GeofenceTriggerMode.BOTH)
        )

        val disabledRoutine = bothRoutine.copy(isEnabled = false)
        assertEquals(
            GeofenceRoutineAction.IGNORE,
            RoutineGeofenceMapper.mapTransitionToAction(Geofence.GEOFENCE_TRANSITION_ENTER, disabledRoutine)
        )
    }

    @Test
    fun `geofence receiver applies routine on arrive and restores previous state on leave`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = PreferencesManager(context)
            val repository = SmartCompanionRepository(db, prefs)
            repository.ensureSeeded()

            val routine = buildLocationRoutine(id = "geo_both_1", mode = GeofenceTriggerMode.BOTH)
            repository.upsertRoutine(routine)

            val fakeGateway = FakePhoneControlGateway(
                granted = true,
                ringerMode = SoundMode.SOUND,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
            )
            val backupStore = InMemoryRoutineStateBackupStore()
            val receiver = RoutineGeofenceReceiver()

            // 1. Arrive -> starts routine, enables DND priority, stores previous backup
            receiver.handleGeofenceTransition(
                context = context,
                transitionType = Geofence.GEOFENCE_TRANSITION_ENTER,
                routineIds = listOf(routine.id),
                nowMillis = 1_700_000_000_000L,
                repositoryOverride = repository,
                phoneControlGatewayOverride = fakeGateway,
                backupStoreOverride = backupStore
            )

            assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, fakeGateway.interruptionFilter)
            assertNotNull(backupStore.getBackup())
            assertTrue(backupStore.getBackup()!!.activeRoutineIds.contains(routine.id))
            val afterStart = repository.getRoutineById(routine.id)!!
            assertEquals(1, afterStart.executionCount)

            val logsAfterStart = repository.routineLogs.first()
            assertTrue(logsAfterStart.any { it.routineId == routine.id && it.eventType == RoutineLogEventType.STARTED })

            // 2. Leave -> ends routine and restores previous phone state
            receiver.handleGeofenceTransition(
                context = context,
                transitionType = Geofence.GEOFENCE_TRANSITION_EXIT,
                routineIds = listOf(routine.id),
                nowMillis = 1_700_003_600_000L,
                repositoryOverride = repository,
                phoneControlGatewayOverride = fakeGateway,
                backupStoreOverride = backupStore
            )

            assertEquals(SoundMode.SOUND, fakeGateway.ringerMode)
            assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, fakeGateway.interruptionFilter)
            assertNull(backupStore.getBackup())

            val logsAfterEnd = repository.routineLogs.first()
            assertTrue(logsAfterEnd.any { it.routineId == routine.id && it.eventType == RoutineLogEventType.ENDED })
        } finally {
            db.close()
        }
    }

    @Test
    fun `permission-denied fallback converts location routine to time-based in resolver and ViewModel`() = runBlocking {
        val routine = buildLocationRoutine(id = "geo_fallback_unit", mode = GeofenceTriggerMode.ON_ARRIVE)
        val fallback = LocationPermissionFallbackResolver.applyPermissionDeniedFallback(routine)
        assertEquals(TriggerType.SPECIFIC_TIME, fallback.trigger.type)
        assertEquals(9, fallback.trigger.hour)
        assertEquals(0, fallback.trigger.minute)
        assertEquals("5:00 PM", fallback.scheduleEndTime)
        assertFalse(LocationPermissionFallbackResolver.needsBackgroundLocation(Build.VERSION_CODES.P))
        assertTrue(LocationPermissionFallbackResolver.needsBackgroundLocation(Build.VERSION_CODES.Q))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = PreferencesManager(context)
            val repository = SmartCompanionRepository(db, prefs)
            val alarmScheduler = NoOpRoutineAlarmScheduler()
            val geofenceScheduler = NoOpRoutineGeofenceScheduler().apply {
                foregroundAllowed = false
                backgroundAllowed = false
            }
            val viewModel = ViewModelProvider(
                ViewModelStore(),
                SmartCompanionViewModel.Factory(
                    repository = repository,
                    phoneControlManager = PhoneControlManager(FakePhoneControlGateway()),
                    routineBackupStore = InMemoryRoutineStateBackupStore(),
                    alarmScheduler = alarmScheduler,
                    geofenceScheduler = geofenceScheduler
                )
            )[SmartCompanionViewModel::class.java]

            delay(150)
            viewModel.saveRoutine(routine)
            delay(250)

            val saved = repository.getRoutineById(routine.id)
            assertNotNull(saved)
            assertEquals(TriggerType.SPECIFIC_TIME, saved!!.trigger.type)
            assertTrue(alarmScheduler.rescheduledSnapshots.last().any { it.id == routine.id && it.trigger.type == TriggerType.SPECIFIC_TIME })
        } finally {
            db.close()
        }
    }

    @Test
    fun `mappers round-trip geofence fields and real location labels drop simulated prefix`() {
        val original = buildLocationRoutine(id = "geo_mapper_1", mode = GeofenceTriggerMode.BOTH)
        assertEquals(150f, original.trigger.radiusMeters)

        val roundTripped = original.toEntity().toDomain()
        assertEquals("Office", roundTripped.trigger.placeName)
        assertEquals(24.7136, roundTripped.trigger.latitude!!, 0.0001)
        assertEquals(46.6753, roundTripped.trigger.longitude!!, 0.0001)
        assertEquals(150f, roundTripped.trigger.radiusMeters)
        assertEquals(GeofenceTriggerMode.BOTH, roundTripped.trigger.geofenceTriggerMode)

        val en = stringsFor(AppLanguage.ENGLISH)
        val ar = stringsFor(AppLanguage.ARABIC)
        assertFalse(en.triggerTypeLabel(TriggerType.LOCATION_ENTERED).contains("Simulated", ignoreCase = true))
        assertFalse(en.triggerTypeLabel(TriggerType.LOCATION_EXITED).contains("Simulated", ignoreCase = true))
        assertFalse(ar.triggerTypeLabel(TriggerType.LOCATION_ENTERED).contains("محاكى"))
        assertFalse(ar.triggerTypeLabel(TriggerType.LOCATION_EXITED).contains("محاكى"))
        // Simulation screen label stays available for testing screens
        assertTrue(en.simLocationTitle.contains("Simulated", ignoreCase = true))
    }

    @Test
    fun `RuleBuilder shows 150m default, map picker, Arabic fine location rationale, and keeps time-based on deny`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = PreferencesManager(context)
            val repository = SmartCompanionRepository(db, prefs)
            val viewModel = ViewModelProvider(
                ViewModelStore(),
                SmartCompanionViewModel.Factory(
                    repository = repository,
                    phoneControlManager = PhoneControlManager(FakePhoneControlGateway()),
                    routineBackupStore = InMemoryRoutineStateBackupStore(),
                    alarmScheduler = NoOpRoutineAlarmScheduler(),
                    geofenceScheduler = NoOpRoutineGeofenceScheduler().apply {
                        foregroundAllowed = false
                    }
                )
            )[SmartCompanionViewModel::class.java]

            var savedCalled = false
            composeRule.setContent {
                val state by viewModel.uiState.collectAsState()
                val strings = stringsFor(AppLanguage.ENGLISH)
                SmartCompanionTheme {
                    RuleBuilderScreen(
                        existingRoutine = null,
                        strings = strings,
                        state = state,
                        viewModel = viewModel,
                        onSaved = { savedCalled = true }
                    )
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithTag("builder_step_0").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("trigger_LOCATION_ENTERED").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("radius_value_text").assertTextContains("150m")
            composeRule.onNodeWithTag("geofence_mode_ON_ARRIVE").assertIsDisplayed()
            composeRule.onNodeWithTag("geofence_mode_ON_LEAVE").assertIsDisplayed()
            composeRule.onNodeWithTag("geofence_mode_BOTH").assertIsDisplayed()

            composeRule.onNodeWithTag("geofence_mode_BOTH").performClick()
            composeRule.onNodeWithTag("pick_on_map_button").performScrollTo().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("map_place_picker_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("map_picker_name_input").performTextInput("Campus")
            composeRule.onNodeWithTag("map_picker_confirm_btn").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("attached_place_summary").assertIsDisplayed()
            composeRule.onNodeWithTag("builder_step_done_btn").performScrollTo().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("rule_name_input").performScrollTo().performTextInput("Campus Silence")
            composeRule.onNodeWithTag("save_rule_button").performScrollTo().performClick()
            composeRule.waitForIdle()

            // Arabic fine location explanation dialog must appear first
            composeRule.onNodeWithTag("fine_location_rationale_dialog").assertIsDisplayed()
            composeRule.onNodeWithText(stringsFor(AppLanguage.ARABIC).locationFinePermDialogTitle).assertIsDisplayed()

            // Dismissing ("Keep Time-Based") saves routine as SPECIFIC_TIME
            composeRule.onNodeWithTag("dismiss_fine_location_btn").performClick()
            composeRule.waitForIdle()

            runBlocking { delay(200) }
            assertTrue(savedCalled)
            val savedRoutines = runBlocking { repository.getAllRoutinesOnce() }
            val campusRoutine = savedRoutines.firstOrNull { it.name == "Campus Silence" }
            assertNotNull(campusRoutine)
            assertEquals(TriggerType.SPECIFIC_TIME, campusRoutine!!.trigger.type)
        } finally {
            db.close()
        }
    }
}
