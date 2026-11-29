package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.automation.EmergencyBypassController
import com.example.automation.EmergencyNotificationExtractor
import com.example.automation.EmergencyPhoneNumberUtils
import com.example.automation.InMemoryEmergencyBypassBackupStore
import com.example.automation.InMemoryRoutineStateBackupStore
import com.example.automation.NoOpRoutineAlarmScheduler
import com.example.automation.PhoneContactPickerResolver
import com.example.automation.RoutinePhoneController
import com.example.automation.SharedPreferencesEmergencyBypassBackupStore
import com.example.data.PreferencesManager
import com.example.data.local.AppDatabase
import com.example.models.ActionType
import com.example.models.AppLanguage
import com.example.models.ContactPriority
import com.example.models.DayFilter
import com.example.models.InterruptionType
import com.example.models.RuleAction
import com.example.models.RuleTrigger
import com.example.models.SmartRoutine
import com.example.models.SoundMode
import com.example.models.TriggerType
import com.example.repositories.SmartCompanionRepository
import com.example.simulation.PhoneControlGateway
import com.example.simulation.PhoneControlManager
import com.example.viewmodels.SaveContactResult
import com.example.viewmodels.SmartCompanionViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EmergencyContactsBehaviorTest {

    private class FakePhoneGateway(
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

        override fun isDndEnabled(): Boolean =
            interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

        override fun isStarredContactsAllowedInDnd(): Boolean = starredAllowed

        override fun setDoNotDisturb(enabled: Boolean, allowStarredContacts: Boolean): Boolean {
            if (!granted) return false
            interruptionFilter = if (enabled) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
            starredAllowed = enabled && allowStarredContacts
            return true
        }

        override fun getCurrentInterruptionFilter(): Int = interruptionFilter

        override fun setInterruptionFilter(filter: Int): Boolean {
            if (!granted) return false
            interruptionFilter = filter
            if (filter == NotificationManager.INTERRUPTION_FILTER_ALL) {
                starredAllowed = false
            }
            return true
        }

        override fun createDndAccessSettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
    }

    private suspend fun awaitMainLooper(maxIterations: Int = 100, condition: suspend () -> Boolean) {
        var wait = 0
        while (!condition() && wait < maxIterations) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(25)
            wait++
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `saving a picked contact resolves name and number and persists as EMERGENCY`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Register fake system contact provider returning a picked phone contact URI
        val pickedUri = Uri.parse("content://com.android.contacts/contacts/42")
        val provider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?
            ): android.database.Cursor {
                return if (uri == pickedUri) {
                    MatrixCursor(
                        arrayOf(
                            ContactsContract.Contacts._ID,
                            ContactsContract.Contacts.DISPLAY_NAME,
                            ContactsContract.Contacts.STARRED
                        )
                    ).apply {
                        addRow(arrayOf<Any>("42", "أمي (نادية)", 1))
                    }
                } else {
                    MatrixCursor(
                        arrayOf(
                            ContactsContract.CommonDataKinds.Phone.NUMBER,
                            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
                        )
                    ).apply {
                        addRow(arrayOf<Any>("+20 100 123 4567", 1))
                    }
                }
            }

            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        }
        Shadows.shadowOf(context.contentResolver)
            .let { org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("com.android.contacts", provider) }

        val resolved = PhoneContactPickerResolver.resolveFromUri(context.contentResolver, pickedUri)
        assertNotNull(resolved)
        assertEquals("أمي (نادية)", resolved!!.name)
        assertEquals("+20 100 123 4567", resolved.phoneNumber)
        assertTrue(resolved.isStarredInSystem)

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PreferencesManager(context)
        try {
            prefs.setLanguage(AppLanguage.ARABIC)
            val repository = SmartCompanionRepository(db, prefs)
            val viewModel = SmartCompanionViewModel(
                repository = repository,
                phoneControlManager = PhoneControlManager(FakePhoneGateway()),
                routineBackupStore = InMemoryRoutineStateBackupStore(),
                alarmScheduler = NoOpRoutineAlarmScheduler()
            )
            val job = launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
            try {
                awaitMainLooper { viewModel.uiState.value.isReady && viewModel.uiState.value.preferences.language == AppLanguage.ARABIC }

                val result = viewModel.savePickedEmergencyContact(
                    name = resolved.name,
                    phoneNumber = resolved.phoneNumber
                )
                assertTrue(result is SaveContactResult.Saved)
                val saved = (result as SaveContactResult.Saved).contact
                assertEquals("أمي (نادية)", saved.name)
                assertEquals("+20 100 123 4567", saved.phoneNumber)
                assertEquals(ContactPriority.EMERGENCY, saved.priorityLevel)
                assertTrue(saved.allowedInterruptions.contains(InterruptionType.CALL))
                assertTrue(saved.allowedInterruptions.contains(InterruptionType.MESSAGE))

                val dbContacts = repository.getAllContactsOnce()
                assertTrue(dbContacts.any { it.name == "أمي (نادية)" && it.phoneNumber == "+20 100 123 4567" && it.priorityLevel == ContactPriority.EMERGENCY })
                val banner = viewModel.uiState.value.feedbackBanner ?: ""
                assertTrue("Expected Arabic confirmation with هيوصلك دايما, got: $banner", banner.contains("هيوصلك دايما"))
            } finally {
                job.cancel()
                prefs.resetDefaults(preserveOnboarding = false)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `duplicate phone number prevents creating a second contact even with different formatting`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PreferencesManager(context)
        try {
            prefs.setLanguage(AppLanguage.ARABIC)
            val repository = SmartCompanionRepository(db, prefs)
            val viewModel = SmartCompanionViewModel(
                repository = repository,
                phoneControlManager = PhoneControlManager(FakePhoneGateway()),
                routineBackupStore = InMemoryRoutineStateBackupStore(),
                alarmScheduler = NoOpRoutineAlarmScheduler()
            )
            val job = launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
            try {
                awaitMainLooper { viewModel.uiState.value.isReady && viewModel.uiState.value.preferences.language == AppLanguage.ARABIC }

                val first = viewModel.savePickedEmergencyContact("أمي", "+20 100 123 4567")
                assertTrue(first is SaveContactResult.Saved)
                val countAfterFirst = repository.getAllContactsOnce().size

                // Same number formatted locally with spaces/dashes or Arabic digits
                val duplicateLocal = viewModel.savePickedEmergencyContact("ماما", "0100-123-4567")
                assertTrue("Expected Duplicate result for local equivalent", duplicateLocal is SaveContactResult.Duplicate)
                assertEquals("أمي", (duplicateLocal as SaveContactResult.Duplicate).existingContact.name)

                val duplicateArabicDigits = viewModel.savePickedEmergencyContact("أمى ٢", "٠١٠٠١٢٣٤٥٦٧")
                assertTrue("Expected Duplicate result for Arabic digits", duplicateArabicDigits is SaveContactResult.Duplicate)

                // Different number succeeds
                val distinct = viewModel.savePickedEmergencyContact("أخي", "01009998887")
                assertTrue(distinct is SaveContactResult.Saved)
                assertEquals(countAfterFirst + 1, repository.getAllContactsOnce().size)

                // Editing the same existing contact ID with its own number succeeds
                val existing = (first as SaveContactResult.Saved).contact
                val edited = viewModel.saveContactChecked(existing.copy(relationship = "الوالدة"))
                assertTrue(edited is SaveContactResult.Saved)
                assertEquals(countAfterFirst + 1, repository.getAllContactsOnce().size)

                assertTrue(EmergencyPhoneNumberUtils.numbersMatch("+20 100 123 4567", "0100-123-4567"))
                assertFalse(EmergencyPhoneNumberUtils.numbersMatch("01001234567", "01009998887"))
            } finally {
                job.cancel()
                prefs.resetDefaults(preserveOnboarding = false)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `emergency contact bypasses active Silent and DND routine via OS priority mechanism and app fallback`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PreferencesManager(context)
        try {
            prefs.setLanguage(AppLanguage.ARABIC)
            val repository = SmartCompanionRepository(db, prefs)
            val gateway = FakePhoneGateway(
                granted = true,
                ringerMode = SoundMode.SOUND,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
            )
            val phoneControlManager = PhoneControlManager(gateway)
            val viewModel = SmartCompanionViewModel(
                repository = repository,
                phoneControlManager = phoneControlManager,
                routineBackupStore = InMemoryRoutineStateBackupStore(),
                alarmScheduler = NoOpRoutineAlarmScheduler()
            )
            val job = launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
            try {
                awaitMainLooper { viewModel.uiState.value.isReady && viewModel.uiState.value.preferences.language == AppLanguage.ARABIC }

                // Save an emergency contact with a phone number
                val saveRes = viewModel.savePickedEmergencyContact("د. كريم", "01112223334")
                assertTrue(saveRes is SaveContactResult.Saved)
                awaitMainLooper { viewModel.uiState.value.contacts.any { it.phoneNumber == "01112223334" } }

                // Activate a strict Sleep / Silent + DND routine with NO explicit exception list
                val sleepRoutine = SmartRoutine(
                    id = "r_sleep_strict",
                    name = "نوم عميق",
                    description = "صامت وعدم إزعاج",
                    isEnabled = true,
                    trigger = RuleTrigger(type = TriggerType.SPECIFIC_TIME, hour = 23, minute = 0, dayFilter = DayFilter.EVERY_DAY),
                    conditions = emptyList(),
                    actions = listOf(RuleAction(ActionType.SET_SOUND_MODE, SoundMode.SILENT.name, "صامت")),
                    exceptions = emptyList(),
                    priority = 10,
                    scheduleStartTime = "23:00",
                    scheduleEndTime = "06:00",
                    targetProfileId = "profile_sleep",
                    lastExecutionResult = "",
                    lastExecutedAtMillis = null,
                    executionCount = 0,
                    skippedCount = 0,
                    enableDoNotDisturb = true
                )
                viewModel.saveRoutine(sleepRoutine, startImmediately = true)
                awaitMainLooper {
                    gateway.ringerMode == SoundMode.SOUND &&
                        gateway.interruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
                }

                // OS DND mechanism MUST have enabled starred/priority contacts even without routine exceptions
                assertEquals(SoundMode.SOUND, gateway.ringerMode)
                assertTrue("Expected OS DND to allow priority/starred contacts", gateway.starredAllowed)

                // Case 1: OS mechanism handles it when ringer is SOUND, starred in OS, and DND priority is allowed
                gateway.ringerMode = SoundMode.SOUND
                val osBypass = viewModel.evaluateIncomingEmergencyContact(
                    senderName = null,
                    senderPhoneNumber = "+20 111 222 3334",
                    interruptionType = InterruptionType.CALL,
                    isStarredInOs = true
                )
                assertTrue(osBypass.isEmergency)
                assertTrue(osBypass.allowed)
                assertTrue(osBypass.usedOsDndMechanism)
                assertFalse(osBypass.usedAppFallback)

                // Case 2: Active Silent + DND routine where OS starred mechanism does NOT cover (Silent ringer / unstarred contact)
                // -> App's own fallback check detects emergency contact and bypasses Silent + DND
                gateway.ringerMode = SoundMode.SILENT
                gateway.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
                val appFallbackCall = viewModel.evaluateIncomingEmergencyContact(
                    senderName = null,
                    senderPhoneNumber = "0111-222-3334",
                    interruptionType = InterruptionType.CALL,
                    isStarredInOs = false
                )
                assertTrue(appFallbackCall.isEmergency)
                assertTrue(appFallbackCall.allowed)
                assertFalse(appFallbackCall.usedOsDndMechanism)
                assertTrue(appFallbackCall.usedAppFallback)
                assertTrue(appFallbackCall.bypassAppliedOnDevice)
                assertEquals(SoundMode.SOUND, gateway.ringerMode)
                assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, gateway.interruptionFilter)
                assertTrue(appFallbackCall.explanation.contains("هيوصلك دايما"))

                // Notification from emergency contact during DND/Sleep also bypasses via app fallback
                gateway.ringerMode = SoundMode.SILENT
                gateway.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
                val appFallbackNotif = viewModel.evaluateIncomingEmergencyContact(
                    senderName = "د. كريم",
                    senderPhoneNumber = null,
                    interruptionType = InterruptionType.MESSAGE,
                    isStarredInOs = false
                )
                assertTrue(appFallbackNotif.isEmergency)
                assertTrue(appFallbackNotif.allowed)
                assertTrue(appFallbackNotif.usedAppFallback)
                assertEquals(SoundMode.SOUND, gateway.ringerMode)

                // Non-emergency caller does NOT bypass
                gateway.ringerMode = SoundMode.SILENT
                gateway.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
                val nonEmergency = viewModel.evaluateIncomingEmergencyContact(
                    senderName = "Unknown Caller",
                    senderPhoneNumber = "01555555555",
                    interruptionType = InterruptionType.CALL,
                    isStarredInOs = false
                )
                assertFalse(nonEmergency.isEmergency)
                assertFalse(nonEmergency.allowed)
                assertEquals(SoundMode.SILENT, gateway.ringerMode)

                // Also verify Controller keeps DND starred contacts enabled directly when hasEmergencyContacts = true
                val controller = RoutinePhoneController(phoneControlManager, InMemoryRoutineStateBackupStore())
                val startOutcome = controller.applyRoutineStart(sleepRoutine, emptyList(), isArabic = true, hasEmergencyContacts = true)
                assertTrue(startOutcome.success)
                assertTrue(gateway.starredAllowed)

                // And EmergencyBypassController triggers callback alert when bypassing
                var alertTriggered = false
                val bypassController = EmergencyBypassController(phoneControlManager) { _, _, _ ->
                    alertTriggered = true
                }
                val directBypass = bypassController.handleIncomingCommunication(
                    senderName = null,
                    senderPhoneNumber = "01112223334",
                    interruptionType = InterruptionType.MESSAGE,
                    contacts = repository.getAllContactsOnce(),
                    isStarredInOs = false,
                    isArabic = true
                )
                assertTrue(directBypass.allowed)
                assertTrue(alertTriggered)
            } finally {
                job.cancel()
                prefs.resetDefaults(preserveOnboarding = false)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `adding emergency contact stars it in phone contacts and deleting it unstars it`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as Application
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

        val starredUpdates = mutableListOf<Pair<String, Int>>()
        val provider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?
            ): android.database.Cursor {
                return MatrixCursor(arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)).apply {
                    addRow(arrayOf<Any>("77"))
                }
            }

            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(
                uri: Uri,
                values: ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?
            ): Int {
                val starred = values?.getAsInteger(ContactsContract.Contacts.STARRED)
                val targetId = selectionArgs?.firstOrNull() ?: "unknown"
                if (starred != null) {
                    starredUpdates.add(targetId to starred)
                    return 1
                }
                return 0
            }
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("com.android.contacts", provider)

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PreferencesManager(context)
        try {
            prefs.setLanguage(AppLanguage.ARABIC)
            val repository = SmartCompanionRepository(db, prefs)
            val viewModel = SmartCompanionViewModel(
                repository = repository,
                phoneControlManager = PhoneControlManager(FakePhoneGateway()),
                routineBackupStore = InMemoryRoutineStateBackupStore(),
                alarmScheduler = NoOpRoutineAlarmScheduler(),
                onStarEmergencyContact = { contact, starred ->
                    PhoneContactPickerResolver.setContactStarred(context, contact, starred)
                }
            )
            val job = launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
            try {
                awaitMainLooper { viewModel.uiState.value.isReady && viewModel.uiState.value.preferences.language == AppLanguage.ARABIC }

                // 1. Add emergency contact with systemContactId -> stars contact in system Contacts (STARRED = 1)
                val added = viewModel.savePickedEmergencyContact(
                    name = "خالي أحمد",
                    phoneNumber = "01022334455",
                    systemContactId = "77"
                )
                assertTrue(added is SaveContactResult.Saved)
                val savedContact = (added as SaveContactResult.Saved).contact
                assertEquals(listOf("77" to 1), starredUpdates)

                // 2. Deleting emergency contact un-stars contact in system Contacts (STARRED = 0)
                viewModel.deleteContact(savedContact)
                awaitMainLooper { repository.getAllContactsOnce().none { it.id == savedContact.id } }
                assertEquals(listOf("77" to 1, "77" to 0), starredUpdates)

                // 4. Denied WRITE_CONTACTS still allows manual entry inside app
                shadowApp.denyPermissions(Manifest.permission.WRITE_CONTACTS)
                val manualWithoutPerm = viewModel.savePickedEmergencyContact(
                    name = "جهة يدوية",
                    phoneNumber = "01234567890"
                )
                assertTrue(manualWithoutPerm is SaveContactResult.Saved)
                assertTrue(repository.getAllContactsOnce().any { it.name == "جهة يدوية" })
            } finally {
                job.cancel()
                prefs.resetDefaults(preserveOnboarding = false)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `backup emergency bypass saves phone state before bypass and restores it afterwards`() {
        val gateway = FakePhoneGateway(
            granted = true,
            ringerMode = SoundMode.SOUND,
            interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            starredAllowed = true
        )
        val manager = PhoneControlManager(gateway)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val backupStore = SharedPreferencesEmergencyBypassBackupStore(context)
        backupStore.clear()

        val controller = EmergencyBypassController(
            phoneControlManager = manager,
            backupStore = backupStore
        )
        val emergencyContacts = listOf(
            com.example.models.PriorityContact(
                id = "c_em",
                name = "د. طارق",
                initials = "ط",
                relationship = "طبيب",
                priorityLevel = ContactPriority.EMERGENCY,
                allowedInterruptions = listOf(InterruptionType.CALL, InterruptionType.MESSAGE),
                isEnabled = true,
                phoneNumber = "01055566677"
            )
        )

        val decision = controller.handleIncomingCommunication(
            senderName = null,
            senderPhoneNumber = "01055566677",
            interruptionType = InterruptionType.MESSAGE,
            contacts = emergencyContacts,
            isStarredInOs = false,
            isArabic = true,
            notificationKey = "notif_key_1"
        )

        assertTrue(decision.allowed)
        assertTrue(decision.bypassAppliedOnDevice)
        // Phone switched to SOUND + ALL during bypass
        assertEquals(SoundMode.SOUND, gateway.ringerMode)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, gateway.interruptionFilter)
        // Backup captured prior PRIORITY filter and notification key
        val backup = backupStore.getBackup()
        assertNotNull(backup)
        assertEquals(SoundMode.SOUND, backup!!.previousRingerMode)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, backup.previousInterruptionFilter)
        assertEquals("notif_key_1", backup.notificationKey)

        // Removing a different notification key must not prematurely restore
        assertFalse(controller.restoreAfterBypass("other_key"))
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, gateway.interruptionFilter)

        // Removing the matching notification restores the saved state and clears backup
        assertTrue(controller.restoreAfterBypass("notif_key_1"))
        assertEquals(SoundMode.SOUND, gateway.ringerMode)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, gateway.interruptionFilter)
        assertNull(backupStore.getBackup())
    }

    @Test
    fun `matching requires phone number or exact name and never uses notification text or title`() {
        val emergencyContact = com.example.models.PriorityContact(
            id = "c_strict",
            name = "د. كريم",
            initials = "دك",
            relationship = "طبيب",
            priorityLevel = ContactPriority.EMERGENCY,
            allowedInterruptions = listOf(InterruptionType.CALL, InterruptionType.MESSAGE),
            isEnabled = true,
            phoneNumber = "01112223334"
        )
        val list = listOf(emergencyContact)

        // Partial substring name must NOT match
        assertNull(EmergencyPhoneNumberUtils.findMatchingEmergencyContact("كريم", null, list))
        assertNull(EmergencyPhoneNumberUtils.findMatchingEmergencyContact("د. كريم منصور", null, list))

        // Exact trimmed name and matching phone number DO match
        assertEquals(emergencyContact.id, EmergencyPhoneNumberUtils.findMatchingEmergencyContact("  د. كريم  ", null, list)?.id)
        assertEquals(emergencyContact.id, EmergencyPhoneNumberUtils.findMatchingEmergencyContact(null, "+20 111 222 3334", list)?.id)

        // Notification with EXTRA_TITLE and EXTRA_TEXT containing emergency name/phone, but NO structured Person/URI -> NEVER extracted
        val context = ApplicationProvider.getApplicationContext<Context>()
        val textOnlyNotification = Notification.Builder(context, "test")
            .setContentTitle("د. كريم")
            .setContentText("اتصل بي فوراً 01112223334")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
        val extractedFromTextOnly = EmergencyNotificationExtractor.extractSenderIdentity(textOnlyNotification)
        assertNull(extractedFromTextOnly.senderName)
        assertNull(extractedFromTextOnly.senderPhoneNumber)

        // Notification with structured Person (EXTRA_PEOPLE_LIST / EXTRA_MESSAGING_PERSON) extracts sender cleanly
        val person = Person.Builder()
            .setName("د. كريم")
            .setUri("tel:+201112223334")
            .build()
        val structuredNotification = Notification.Builder(context, "test")
            .setContentTitle("Spam title ignored")
            .setContentText("Message body ignored")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .addPerson(person)
            .build()
        val extractedFromPerson = EmergencyNotificationExtractor.extractSenderIdentity(structuredNotification)
        assertEquals("د. كريم", extractedFromPerson.senderName)
        assertEquals("+201112223334", extractedFromPerson.senderPhoneNumber)
    }

    @Test
    fun `room migration 6 to 7 drops repeat_caller_rules and preserves emergency contacts without allowRepeatCallers`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_6_7_test.db"
        context.deleteDatabase(dbName)
        val helper = android.database.sqlite.SQLiteOpenHelper::class.java
        checkNotNull(helper)

        val openHelper = object : android.database.sqlite.SQLiteOpenHelper(context, dbName, null, 6) {
            override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS repeat_caller_rules (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        phoneNumber TEXT NOT NULL,
                        requiredCalls INTEGER NOT NULL,
                        windowMinutes INTEGER NOT NULL,
                        isEnabled INTEGER NOT NULL,
                        systemContactId TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS priority_contacts (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        initials TEXT NOT NULL,
                        relationship TEXT NOT NULL,
                        priorityLevel TEXT NOT NULL,
                        allowedInterruptionsJson TEXT NOT NULL,
                        isEnabled INTEGER NOT NULL,
                        allowRepeatCallers INTEGER NOT NULL,
                        phoneNumber TEXT NOT NULL DEFAULT '',
                        systemContactId TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }

        val writableDb = openHelper.writableDatabase
        writableDb.execSQL(
            "INSERT INTO repeat_caller_rules (id, name, phoneNumber, requiredCalls, windowMinutes, isEnabled, systemContactId) VALUES ('r1', 'Ali', '01099', 3, 10, 1, '12')"
        )
        writableDb.execSQL(
            "INSERT INTO priority_contacts (id, name, initials, relationship, priorityLevel, allowedInterruptionsJson, isEnabled, allowRepeatCallers, phoneNumber, systemContactId) VALUES ('c1', 'Mom', 'M', 'Family', 'EMERGENCY', 'CALL,MESSAGE', 1, 1, '01001234567', '77')"
        )

        val frameworkSupportDb = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
            .create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbName)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(6) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                        override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    })
                    .build()
            )
            .writableDatabase
        writableDb.close()

        try {
            AppDatabase.MIGRATION_6_7.migrate(frameworkSupportDb)

            frameworkSupportDb.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='repeat_caller_rules'"
            ).use { cursor ->
                assertFalse("repeat_caller_rules table must be dropped", cursor.moveToFirst())
            }

            val columnNames = mutableListOf<String>()
            frameworkSupportDb.query("PRAGMA table_info(priority_contacts)").use { cursor ->
                val nameCol = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    columnNames += cursor.getString(nameCol)
                }
            }
            assertFalse("allowRepeatCallers column must be removed", columnNames.contains("allowRepeatCallers"))

            frameworkSupportDb.query("SELECT id, name, phoneNumber, systemContactId FROM priority_contacts").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("c1", cursor.getString(0))
                assertEquals("Mom", cursor.getString(1))
                assertEquals("01001234567", cursor.getString(2))
                assertEquals("77", cursor.getString(3))
            }
        } finally {
            frameworkSupportDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `repeat call tracker counts required calls within window and resets after window`() {
        var currentTime = 1000L
        val tracker = com.example.automation.RepeatCallTracker(clock = { currentTime })

        // 1st call at t = 1000
        val eval1 = tracker.recordAndEvaluate("01001234567", requiredCalls = 2, windowMinutes = 10)
        assertFalse(eval1.isAllowed)
        assertEquals(1, eval1.currentCallCount)

        // 2nd call at t = 5000 (within 10 minutes = 600,000ms)
        currentTime = 5000L
        val eval2 = tracker.recordAndEvaluate("01001234567", requiredCalls = 2, windowMinutes = 10)
        assertTrue(eval2.isAllowed)
        assertEquals(2, eval2.currentCallCount)

        // Reset test with window expiration: advance time by 15 minutes (> 10 mins window)
        currentTime = 1000L + 15 * 60 * 1000L + 100L
        val eval3 = tracker.recordAndEvaluate("01001234567", requiredCalls = 2, windowMinutes = 10)
        assertFalse(eval3.isAllowed)
        assertEquals(1, eval3.currentCallCount)
    }

    @Test
    fun `different phone numbers do not add up to repeat call count`() {
        val tracker = com.example.automation.RepeatCallTracker()
        tracker.recordAndEvaluate("01001111111", requiredCalls = 2, windowMinutes = 10)
        val eval = tracker.recordAndEvaluate("01002222222", requiredCalls = 2, windowMinutes = 10)
        assertFalse(eval.isAllowed)
        assertEquals(1, eval.currentCallCount)
    }

    @Test
    fun `repeat calls EVERYONE scope allows any caller after N calls within M minutes`() {
        val tracker = com.example.automation.RepeatCallTracker()
        val config = com.example.models.RepeatCallsConfig(
            isEnabled = true,
            requiredCalls = 3,
            windowMinutes = 10,
            scope = com.example.models.RepeatCallScope.EVERYONE
        )
        val t0 = 100_000L

        val eval1 = com.example.automation.RepeatCallPolicyResolver.resolveAndEvaluate(
            rawPhoneNumber = "01055551111",
            repeatCallsConfig = config,
            repeatCallerRules = emptyList(),
            tracker = tracker,
            timestampMillis = t0
        )
        assertFalse(eval1.isAllowed)
        assertEquals(1, eval1.currentCallCount)

        val eval2 = com.example.automation.RepeatCallPolicyResolver.resolveAndEvaluate(
            rawPhoneNumber = "01055551111",
            repeatCallsConfig = config,
            repeatCallerRules = emptyList(),
            tracker = tracker,
            timestampMillis = t0 + 5_000L
        )
        assertFalse(eval2.isAllowed)
        assertEquals(2, eval2.currentCallCount)

        val eval3 = com.example.automation.RepeatCallPolicyResolver.resolveAndEvaluate(
            rawPhoneNumber = "01055551111",
            repeatCallsConfig = config,
            repeatCallerRules = emptyList(),
            tracker = tracker,
            timestampMillis = t0 + 10_000L
        )
        assertTrue(eval3.isAllowed)
        assertEquals(3, eval3.currentCallCount)
        assertFalse(eval3.isPerPersonRule)
    }

    @Test
    fun `repeat calls SELECTED_PEOPLE scope allows only selected people and blocks others`() {
        val tracker = com.example.automation.RepeatCallTracker()
        val config = com.example.models.RepeatCallsConfig(
            isEnabled = true,
            requiredCalls = 2,
            windowMinutes = 15,
            scope = com.example.models.RepeatCallScope.SELECTED_PEOPLE
        )
        val rules = listOf(
            com.example.models.RepeatCallerRule(
                id = "r1",
                name = "Dad",
                phoneNumber = "01098765432",
                requiredCalls = 2,
                windowMinutes = 15,
                isEnabled = true
            )
        )
        val t0 = 200_000L

        // Non-selected caller is blocked even on repeated calls
        repeat(3) { idx ->
            val nonSelectedEval = com.example.automation.RepeatCallPolicyResolver.resolveAndEvaluate(
                rawPhoneNumber = "01200001111",
                repeatCallsConfig = config,
                repeatCallerRules = rules,
                tracker = tracker,
                timestampMillis = t0 + (idx * 5_000L)
            )
            assertFalse(nonSelectedEval.isAllowed)
        }

        // Selected caller is allowed on 2nd call using N=2, M=15
        val selected1 = com.example.automation.RepeatCallPolicyResolver.resolveAndEvaluate(
            rawPhoneNumber = "+20 109 876 5432",
            repeatCallsConfig = config,
            repeatCallerRules = rules,
            tracker = tracker,
            timestampMillis = t0 + 20_000L
        )
        assertFalse(selected1.isAllowed)
        assertTrue(selected1.isPerPersonRule)
        assertEquals("Dad", selected1.matchedRuleName)

        val selected2 = com.example.automation.RepeatCallPolicyResolver.resolveAndEvaluate(
            rawPhoneNumber = "01098765432",
            repeatCallsConfig = config,
            repeatCallerRules = rules,
            tracker = tracker,
            timestampMillis = t0 + 25_000L
        )
        assertTrue(selected2.isAllowed)
        assertTrue(selected2.isPerPersonRule)
        assertEquals("Dad", selected2.matchedRuleName)
    }

    @Test
    fun `disabled repeat calls switch blocks repeat callers in both scopes while persisting settings and keeping emergency contacts allowed`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PreferencesManager(context)
        try {
            val repository = SmartCompanionRepository(db, prefs)
            val gateway = FakePhoneGateway(
                granted = true,
                ringerMode = SoundMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
            )
            val viewModel = SmartCompanionViewModel(
                repository = repository,
                phoneControlManager = PhoneControlManager(gateway),
                routineBackupStore = InMemoryRoutineStateBackupStore(),
                alarmScheduler = NoOpRoutineAlarmScheduler()
            )
            val job = launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
            try {
                awaitMainLooper { viewModel.uiState.value.isReady }

                viewModel.savePickedEmergencyContact("أمي", "01001234567")
                viewModel.setRepeatCallsConfig(
                    isEnabled = false,
                    requiredCalls = 4,
                    windowMinutes = 20,
                    scope = com.example.models.RepeatCallScope.SELECTED_PEOPLE
                )
                viewModel.savePickedRepeatCallPerson("Dad", "01098765432")
                awaitMainLooper {
                    val cfg = viewModel.uiState.value.preferences.repeatCallsConfig
                    !cfg.isEnabled &&
                        cfg.requiredCalls == 4 &&
                        cfg.windowMinutes == 20 &&
                        cfg.scope == com.example.models.RepeatCallScope.SELECTED_PEOPLE &&
                        viewModel.uiState.value.repeatCallerRules.size == 1
                }

                // Disabled switch blocks repeat call even for selected people
                val tracker = com.example.automation.RepeatCallTracker()
                repeat(4) {
                    val eval = com.example.automation.RepeatCallPolicyResolver.resolveAndEvaluate(
                        rawPhoneNumber = "01098765432",
                        repeatCallsConfig = viewModel.uiState.value.preferences.repeatCallsConfig,
                        repeatCallerRules = viewModel.uiState.value.repeatCallerRules,
                        tracker = tracker
                    )
                    assertFalse(eval.isAllowed)
                }

                // Emergency contact still bypasses even while repeat calls is OFF
                val emergencyOutcome = viewModel.evaluateIncomingEmergencyContact(
                    senderName = null,
                    senderPhoneNumber = "01001234567",
                    interruptionType = InterruptionType.CALL,
                    isStarredInOs = false
                )
                assertTrue(emergencyOutcome.isEmergency)
                assertTrue(emergencyOutcome.allowed)
            } finally {
                job.cancel()
                prefs.resetDefaults(preserveOnboarding = false)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `room migration 7 to 8 creates repeat_caller_rules table`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_7_8_test.db"
        context.deleteDatabase(dbName)

        val openHelper = object : android.database.sqlite.SQLiteOpenHelper(context, dbName, null, 7) {
            override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS priority_contacts (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        initials TEXT NOT NULL,
                        relationship TEXT NOT NULL,
                        priorityLevel TEXT NOT NULL,
                        allowedInterruptionsJson TEXT NOT NULL,
                        isEnabled INTEGER NOT NULL,
                        phoneNumber TEXT NOT NULL DEFAULT '',
                        systemContactId TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }

        val writableDb = openHelper.writableDatabase
        writableDb.close()

        val frameworkSupportDb = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
            .create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbName)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(7) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                        override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    })
                    .build()
            )
            .writableDatabase

        try {
            com.example.data.local.AppDatabase.MIGRATION_7_8.migrate(frameworkSupportDb)

            frameworkSupportDb.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='repeat_caller_rules'"
            ).use { cursor ->
                assertTrue("repeat_caller_rules table must be created", cursor.moveToFirst())
            }
        } finally {
            frameworkSupportDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `same call is not counted twice across 2-second dedupe, SharedPreferences persistence, CallLog seeding, and Screening vs Receiver`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as Application
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.READ_CALL_LOG)

        com.example.automation.RepeatCallIncomingCoordinator.clearAllState(context)
        val prefs = PreferencesManager(context)
        val now = 1_750_000_000_000L

        // Register fake CallLog provider containing 1 historical incoming call 3 minutes ago
        val callLogProvider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?
            ): android.database.Cursor {
                return MatrixCursor(
                    arrayOf(
                        android.provider.CallLog.Calls.NUMBER,
                        android.provider.CallLog.Calls.DATE,
                        android.provider.CallLog.Calls.TYPE
                    )
                ).apply {
                    addRow(arrayOf<Any>("01055557777", now - 3 * 60_000L, android.provider.CallLog.Calls.INCOMING_TYPE))
                }
            }

            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("call_log", callLogProvider)

        try {
            // 1. SharedPreferences persistence + 2-second dedupe
            val store1 = com.example.automation.SharedPreferencesRepeatCallHistoryStore(context)
            val tracker1 = com.example.automation.RepeatCallTracker(
                clock = { now },
                historyStore = store1
            )
            val firstEval = tracker1.recordAndEvaluate("01099990000", requiredCalls = 2, windowMinutes = 15, timestampMillis = now)
            assertFalse(firstEval.isAllowed)
            assertEquals(1, firstEval.currentCallCount)

            // Same call reported again within 2 seconds on a brand new tracker instance reading SharedPreferences -> NOT counted twice!
            val tracker2 = com.example.automation.RepeatCallTracker(
                clock = { now + 1_500L },
                historyStore = com.example.automation.SharedPreferencesRepeatCallHistoryStore(context)
            )
            val dupWithin2s = tracker2.recordAndEvaluate("01099990000", requiredCalls = 2, windowMinutes = 15, timestampMillis = now + 1_500L)
            assertFalse(dupWithin2s.isAllowed)
            assertEquals(1, dupWithin2s.currentCallCount)

            // Distinct 2nd call after 5 seconds IS counted and persists
            val secondCall = tracker2.recordAndEvaluate("01099990000", requiredCalls = 2, windowMinutes = 15, timestampMillis = now + 5_000L)
            assertTrue(secondCall.isAllowed)
            assertEquals(2, secondCall.currentCallCount)

            // 2. CallLog seeding + Screening vs IncomingCallStateReceiver single-resolver coordination
            com.example.automation.RepeatCallIncomingCoordinator.clearAllState(context)
            prefs.setRepeatCallsConfig(
                isEnabled = true,
                requiredCalls = 3,
                windowMinutes = 15,
                scope = com.example.models.RepeatCallScope.EVERYONE
            )

            // Screening handles call #2 (plus 1 seeded from CallLog = 2 of 3)
            val screeningOutcome = com.example.automation.RepeatCallIncomingCoordinator.resolveIncomingCallFromScreening(
                context = context,
                rawPhoneNumber = "01055557777",
                timestampMillis = now,
                phoneControlOverride = PhoneControlManager(FakePhoneGateway(granted = true))
            )
            assertFalse(screeningOutcome.isAllowed)
            assertEquals(2, screeningOutcome.evaluation?.currentCallCount)

            // IncomingCallStateReceiver receives RINGING for the SAME call 3 seconds later -> skipped so NOT counted twice!
            val receiverSameCall = com.example.automation.RepeatCallIncomingCoordinator.resolvePhoneStateChanged(
                context = context,
                state = android.telephony.TelephonyManager.EXTRA_STATE_RINGING,
                incomingNumber = "01055557777",
                timestampMillis = now + 3_000L,
                phoneControlOverride = PhoneControlManager(FakePhoneGateway(granted = true))
            )
            assertTrue("Expected receiver to skip call already handled by screening", receiverSameCall.skippedBecauseScreeningHandled)
            assertFalse(receiverSameCall.isAllowed)

            // Call ends -> IDLE clears active screening call lock
            com.example.automation.RepeatCallIncomingCoordinator.resolvePhoneStateChanged(
                context = context,
                state = android.telephony.TelephonyManager.EXTRA_STATE_IDLE,
                incomingNumber = "",
                timestampMillis = now + 8_000L,
                phoneControlOverride = PhoneControlManager(FakePhoneGateway(granted = true))
            )

            // Next genuine call (call #3 within window) reaches N=3 and is allowed
            val nextCallOutcome = com.example.automation.RepeatCallIncomingCoordinator.resolveIncomingCallFromScreening(
                context = context,
                rawPhoneNumber = "01055557777",
                timestampMillis = now + 12_000L,
                phoneControlOverride = PhoneControlManager(FakePhoneGateway(granted = true))
            )
            assertTrue(nextCallOutcome.isAllowed)
            assertEquals(3, nextCallOutcome.evaluation?.currentCallCount)
        } finally {
            com.example.automation.RepeatCallIncomingCoordinator.clearAllState(context)
            prefs.resetDefaults(preserveOnboarding = false)
        }
    }
}
