package com.slukhayka.audiobooks.ci.oneplus8pro

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.UriPermission
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.slukhayka.audiobooks.IsolatedDatabaseTestRunner
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import java.security.MessageDigest
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2062 / #2284 — narrow manual opt-in proof that the exact persisted SAF tree
 * grant on the dedicated OnePlus CI package can be revoked without touching
 * any other package grant or the fixture file.
 *
 * The target is fixed here on purpose; no instrumentation argument may supply
 * a URI, path or hash:
 * - tree: content://com.android.externalstorage.documents/tree/primary%3ADownload%2Fqa-q17-audio-20261231T205624Z
 * - file: qa-q17-tone-20261231T205624Z.m4a inside that tree
 * - SHA-256: 3c6517be473e67c4d146faf1090d47be9de80619db293efd849b9ba6b53b21da
 *
 * Opt-in: `-e safRevocationPhase release` and then a fresh process with
 * `-e safRevocationPhase verify` for the durability check. Without the
 * argument the test is skipped before it reads or releases anything. The
 * dedicated scratch database plus exact CI package are required by both
 * [IsolatedDatabaseTestRunner] and this test before any release.
 */
@RunWith(AndroidJUnit4::class)
class SafGrantRevocationTest {

    @Test
    fun revokesPersistedTestTreeGrant() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val phase = arguments.getString(IsolatedDatabaseTestRunner.SAF_REVOCATION_PHASE_ARGUMENT)
        assumeTrue(
            "Opt in with ${IsolatedDatabaseTestRunner.SAF_REVOCATION_PHASE_ARGUMENT}=release or verify",
            phase != null
        )
        require(phase == "release" || phase == "verify") { "Invalid revocation phase: $phase" }
        val context = instrumentation.targetContext
        require(context.packageName == CI_PACKAGE) {
            "Dedicated CI package required, got ${context.packageName}"
        }
        require(AudiobookDatabase.databaseNameOverride == IsolatedDatabaseTestRunner.SAF_REVOCATION_DATABASE) {
            "Scratch database for SAF revocation test required"
        }
        val resolver = context.contentResolver
        val treeUri = Uri.parse(TREE_URI)
        require(treeUri.toString() == TREE_URI)
        val childUri = Uri.parse(CHILD_URI)
        require(childUri.toString() == CHILD_URI)

        when (phase) {
            "release" -> releaseTreeGrant(context, resolver, treeUri, childUri)
            "verify" -> verifyReleasedInFreshProcess(context, resolver, childUri)
            else -> error("unreachable")
        }
    }

    private fun releaseTreeGrant(
        context: Context,
        resolver: ContentResolver,
        treeUri: Uri,
        childUri: Uri
    ) {
        val before = resolver.persistedUriPermissions
        val targetBefore = before.filter { it.uri.toString() == TREE_URI }
        require(targetBefore.isNotEmpty()) {
            "Exact persisted test tree grant is missing: $TREE_URI; current grants=${describeUriPermissions(before)}"
        }
        val hasRead = targetBefore.any { it.isReadPermission }
        val hasWrite = targetBefore.any { it.isWritePermission }
        require(hasRead) {
            "Exact test tree grant lacks READ or READ|WRITE: $TREE_URI; " +
                "current grants=${describeUriPermissions(before)}"
        }
        val releaseFlags =
            (if (hasRead) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (hasWrite) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        val otherBefore = otherGrants(before)
        val digest = readExactBytes(context, childUri)
        require(digest.sha256 == EXPECTED_SHA256) {
            "Fixture SHA-256 mismatch for $childUri: expected $EXPECTED_SHA256, got ${digest.sha256} " +
                "(${digest.bytes} bytes); no grant was released"
        }
        Log.i(
            TAG,
            "before pid=${Process.myPid()} tree=$TREE_URI releaseFlags=$releaseFlags " +
                "own=${describeUriPermissions(targetBefore)} child=$childUri bytes=${digest.bytes} " +
                "sha256=${digest.sha256} otherGrants=${describeGrants(otherBefore)}"
        )

        resolver.releasePersistableUriPermission(treeUri, releaseFlags)
        Log.i(TAG, "released pid=${Process.myPid()} tree=$TREE_URI flags=$releaseFlags")

        val after = resolver.persistedUriPermissions
        val targetAfter = after.filter { it.uri.toString() == TREE_URI }
        val otherAfter = otherGrants(after)
        val child = checkChildRefused(context, childUri)
        Log.i(
            TAG,
            "after pid=${Process.myPid()} tree=$TREE_URI targetPresent=${targetAfter.isNotEmpty()} " +
                "own=${describeUriPermissions(targetAfter)} childRefused=${child.refused} " +
                "childDetail=${child.detail} otherGrants=${describeGrants(otherAfter)}"
        )

        val problems = mutableListOf<String>()
        if (targetAfter.isNotEmpty()) {
            problems += "exact tree grant still persisted: ${describeUriPermissions(targetAfter)}"
        }
        if (otherAfter != otherBefore) {
            problems += "other grants changed: before=${describeGrants(otherBefore)} " +
                "after=${describeGrants(otherAfter)}"
        }
        if (!child.refused) {
            problems += "child URI stayed readable or failed with a non-SecurityException: ${child.detail}"
        }
        assertTrue(
            "Post-release verification failed after releasing $TREE_URI with flags $releaseFlags " +
                "(release already happened; inspect logcat tag $TAG): ${problems.joinToString("; ")}",
            problems.isEmpty()
        )
        Log.i(
            TAG,
            "verified phase=release pid=${Process.myPid()} tree=$TREE_URI flags=$releaseFlags " +
                "childRefusal=${child.detail} otherGrantsUnchanged=true"
        )
    }

    private fun verifyReleasedInFreshProcess(
        context: Context,
        resolver: ContentResolver,
        childUri: Uri
    ) {
        val grants = resolver.persistedUriPermissions
        val target = grants.filter { it.uri.toString() == TREE_URI }
        val other = otherGrants(grants)
        val child = checkChildRefused(context, childUri)
        Log.i(
            TAG,
            "verify-fresh pid=${Process.myPid()} tree=$TREE_URI targetPresent=${target.isNotEmpty()} " +
                "own=${describeUriPermissions(target)} childRefused=${child.refused} " +
                "childDetail=${child.detail} otherGrants=${describeGrants(other)}"
        )

        val problems = mutableListOf<String>()
        if (target.isNotEmpty()) {
            problems += "exact tree grant persisted in fresh process: ${describeUriPermissions(target)}"
        }
        if (!child.refused) {
            problems += "child URI still readable or failed with a non-SecurityException: ${child.detail}"
        }
        assertTrue(
            "Fresh-process durability verification failed for $TREE_URI " +
                "(verify never releases anything): ${problems.joinToString("; ")}",
            problems.isEmpty()
        )
        Log.i(
            TAG,
            "verified phase=verify pid=${Process.myPid()} tree=$TREE_URI " +
                "targetAbsent=true childRefusal=${child.detail}"
        )
    }

    private fun readExactBytes(context: Context, uri: Uri): FixtureDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val input = context.contentResolver.openInputStream(uri)
            ?: error("ContentResolver returned no stream for $uri before release")
        input.use { stream ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                if (count > 0) {
                    digest.update(buffer, 0, count)
                    bytes += count
                }
            }
        }
        val hex = "0123456789abcdef"
        val sha256 = digest.digest().joinToString("") { byte ->
            val value = byte.toInt() and 0xff
            "${hex[value ushr 4]}${hex[value and 0x0f]}"
        }
        return FixtureDigest(sha256, bytes)
    }

    private fun checkChildRefused(context: Context, uri: Uri): ChildAccess =
        try {
            val stream = context.contentResolver.openInputStream(uri)
            if (stream == null) {
                ChildAccess(false, "openInputStream returned null")
            } else {
                stream.use { input ->
                    ChildAccess(false, "stream opened; firstByte=${input.read()}")
                }
            }
        } catch (error: SecurityException) {
            ChildAccess(true, "${error.javaClass.name}: ${error.message}")
        } catch (error: Exception) {
            ChildAccess(false, "unexpected ${error.javaClass.name}: ${error.message}")
        }

    private fun otherGrants(grants: List<UriPermission>): List<Grant> =
        grants
            .filter { it.uri.toString() != TREE_URI }
            .map { Grant(it.uri.toString(), it.isReadPermission, it.isWritePermission, it.persistedTime) }
            .sortedWith(compareBy({ it.uri }, { it.read }, { it.write }, { it.persistedTime }))

    private fun describeUriPermissions(grants: List<UriPermission>): String =
        if (grants.isEmpty()) {
            "[]"
        } else {
            grants.joinToString(prefix = "[", postfix = "]") { grant ->
                "${grant.uri} read=${grant.isReadPermission} write=${grant.isWritePermission} " +
                    "time=${grant.persistedTime}"
            }
        }

    private fun describeGrants(grants: List<Grant>): String =
        if (grants.isEmpty()) {
            "[]"
        } else {
            grants.joinToString(prefix = "[", postfix = "]") { grant ->
                "${grant.uri} read=${grant.read} write=${grant.write} time=${grant.persistedTime}"
            }
        }

    private data class FixtureDigest(val sha256: String, val bytes: Long)

    private data class ChildAccess(val refused: Boolean, val detail: String)

    private data class Grant(
        val uri: String,
        val read: Boolean,
        val write: Boolean,
        val persistedTime: Long
    )

    private companion object {
        const val TAG = "SafRevocation"
        const val CI_PACKAGE = "com.slukhayka.audiobooks.ci.oneplus8pro"
        const val TREE_URI =
            "content://com.android.externalstorage.documents/tree/primary%3ADownload%2Fqa-q17-audio-20261231T205624Z"
        const val FILE_NAME = "qa-q17-tone-20261231T205624Z.m4a"
        const val CHILD_URI =
            "$TREE_URI/document/primary%3ADownload%2Fqa-q17-audio-20261231T205624Z%2F$FILE_NAME"
        const val EXPECTED_SHA256 =
            "3c6517be473e67c4d146faf1090d47be9de80619db293efd849b9ba6b53b21da"
    }
}
