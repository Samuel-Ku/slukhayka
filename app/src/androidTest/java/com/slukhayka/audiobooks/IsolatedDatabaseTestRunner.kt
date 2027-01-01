package com.slukhayka.audiobooks

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import com.slukhayka.audiobooks.data.db.AudiobookDatabase

/**
 * The instrumentation runner every device test runs under.
 *
 * It points the app at a SEPARATE database file before the first open, for
 * one reason: the accessibility journey legitimately wipes and reseeds the
 * database to get a deterministic screen, and it used to do that to the
 * listener's real library. Running device tests on a real phone destroyed
 * the listener's books, progress and bookmarks; this runner makes that
 * impossible by construction rather than by asking each test to be careful.
 *
 * The override lands in [AndroidJUnitRunner.onCreate], which the framework
 * calls before `Application.onCreate` — and the app opens its database
 * lazily, so nothing has touched it yet. Ordinary runs always start empty.
 * Only the dedicated two-process test reopens its own separate scratch file.
 *
 * Production is untouched: `databaseNameOverride` stays null outside tests.
 */
class IsolatedDatabaseTestRunner : AndroidJUnitRunner() {

    override fun onCreate(arguments: Bundle) {
        val safRevocationPhase = arguments.getString(SAF_REVOCATION_PHASE_ARGUMENT)
        val phase = arguments.getString("coldResumePhase")
        val scratch = when {
            safRevocationPhase != null -> {
                require(targetContext.packageName == "com.slukhayka.audiobooks.ci.oneplus8pro")
                require(arguments.getString("class") ==
                    "com.slukhayka.audiobooks.ci.oneplus8pro.SafGrantRevocationTest#revokesPersistedTestTreeGrant")
                require(phase == null)
                require(safRevocationPhase == "release" || safRevocationPhase == "verify")
                SAF_REVOCATION_DATABASE
            }
            phase == null -> TEST_DATABASE_NAME
            else -> {
                require(targetContext.packageName == "com.slukhayka.audiobooks.ci.oneplus8pro")
                require(arguments.getString("class") ==
                    "com.slukhayka.audiobooks.audio.ColdResumeTest#survivesProcessDeath")
                require(phase == "play" || phase == "verify")
                require(arguments.getString("coldResumeId").orEmpty().matches(Regex("[0-9a-f]{16}")))
                COLD_RESUME_DATABASE
            }
        }
        AudiobookDatabase.databaseNameOverride = scratch
        if (safRevocationPhase == null) {
            if (phase == "verify") {
                check(targetContext.getDatabasePath(scratch).isFile) { "Missing cold resume fixture" }
            } else {
                targetContext.deleteDatabase(scratch)
            }
        }
        super.onCreate(arguments)
    }

    companion object {
        /**
         * Deliberately NOT the production name (`read4_audiobook_database`)
         * — that separation is the whole point of this runner.
         */
        const val TEST_DATABASE_NAME = "read4_audiobook_database_test"
        const val COLD_RESUME_DATABASE = "read4_audiobook_database_test_resume"
        const val SAF_REVOCATION_DATABASE = "read4_audiobook_database_test_saf_revocation"
        const val SAF_REVOCATION_PHASE_ARGUMENT = "safRevocationPhase"
    }
}
