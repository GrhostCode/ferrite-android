package app.ferrite.android.update

import android.content.pm.PackageInstaller
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun describesAndroidInstallFailures() {
        val failures = listOf(
            Triple(PackageInstaller.STATUS_FAILURE_ABORTED, "STATUS_FAILURE_ABORTED", "Android cancelled the install"),
            Triple(PackageInstaller.STATUS_FAILURE_BLOCKED, "STATUS_FAILURE_BLOCKED", "device policy"),
            Triple(PackageInstaller.STATUS_FAILURE_CONFLICT, "STATUS_FAILURE_CONFLICT", "different signature"),
            Triple(PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, "STATUS_FAILURE_INCOMPATIBLE", "incompatible"),
            Triple(PackageInstaller.STATUS_FAILURE_INVALID, "STATUS_FAILURE_INVALID", "invalid"),
            Triple(PackageInstaller.STATUS_FAILURE_STORAGE, "STATUS_FAILURE_STORAGE", "enough storage"),
            Triple(PackageInstaller.STATUS_FAILURE_TIMEOUT, "STATUS_FAILURE_TIMEOUT", "timed out"),
            Triple(PackageInstaller.STATUS_FAILURE, "STATUS_FAILURE", "couldn't install"),
            Triple(99, "UNKNOWN_STATUS_99", "couldn't install"),
        )
        for ((status, name, explanation) in failures) {
            val (actualName, message) = installStatus(status)
            assertEquals(name, actualName)
            assertTrue(message, message.contains(explanation))
        }
    }

    @Test
    fun persistsInstallerDiagnosticsAndRestoresRetryForTheFailedVersion() {
        val result = InstallResult(
            statusName = "STATUS_FAILURE_CONFLICT",
            message = "The update conflicts with the installed app",
            statusMessage = "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
            otherPackageName = "app.ferrite.android",
            storagePath = "/data/app",
            timestamp = 123_456L,
            version = "0.2.0",
            sessionId = 42,
        )

        val restored = InstallResult.fromJson(result.toJson())
        assertEquals(result, restored)
        assertEquals(UpdateState.Failed(result.message, "0.2.0"), restored.retryState("0.1.2"))
        assertNull(restored.retryState("0.2.0"))
        assertNull(restored.retryState("0.3.0"))
    }

    @Test
    fun preservesMissingInstallerExtrasWithoutOfferingRetryForSuccess() {
        val result = InstallResult("STATUS_SUCCESS", "Update installed successfully", version = "0.2.0")
        val restored = InstallResult.fromJson(result.toJson())
        assertEquals(result, restored)
        assertNull(restored.retryState("0.1.2"))
    }

    @Test
    fun parsesThreeNumericComponentsWithOptionalPrefix() {
        assertEquals(listOf(1, 10, 3), parseVersion("v1.10.3"))
        assertEquals(listOf(0, 2, 0), parseVersion("0.2.0"))
    }

    @Test
    fun rejectsMalformedVersions() {
        listOf("", "1.2", "1.2.3.4", "v1.2.3-rc.1", "1.2.3+build", "1.2.-3", "vv1.2.3", "2147483648.0.0")
            .forEach { assertNull(it, parseVersion(it)) }
    }

    @Test
    fun comparesVersionsNumerically() {
        assertTrue(isNewer("v2.0.0", "1.99.99"))
        assertTrue(isNewer("1.10.0", "1.9.99"))
        assertTrue(isNewer("1.2.10", "1.2.9"))
        assertFalse(isNewer("1.9.99", "1.10.0"))
        assertFalse(isNewer("v1.2.3", "1.2.3"))
        assertFalse(isNewer("1.2.4-rc.1", "1.2.3"))
        assertFalse(isNewer("1.2.4", "unknown"))
    }

    @Test
    fun prefersDeviceAbiOrderOverAssetOrder() {
        val assets = JSONArray(
            """[
                {"name":"ferrite-universal.apk","browser_download_url":"https://example.com/all"},
                {"name":"ferrite-x86_64.apk","browser_download_url":"https://example.com/x86"},
                {"name":"ferrite-arm64-v8a.apk","browser_download_url":"https://example.com/arm"}
            ]""",
        )

        assertEquals("ferrite-arm64-v8a.apk" to "https://example.com/arm", pickAsset(assets, listOf("arm64-v8a", "x86_64")))
        assertEquals("ferrite-x86_64.apk" to "https://example.com/x86", pickAsset(assets, listOf("x86_64", "arm64-v8a")))
    }

    @Test
    fun fallsBackToUniversalWhenAbiAssetsAreUnavailable() {
        val assets = JSONArray(
            """[
                null,
                {"name":"ferrite-arm64-v8a.apk","browser_download_url":null},
                {"name":"ferrite-x86_64.apk","browser_download_url":" "},
                {"name":"ferrite-armeabi-v7a.apk","browser_download_url":"https://example.com/arm32"},
                {"name":"ferrite-universal.apk","browser_download_url":"https://example.com/all"}
            ]""",
        )

        val universal = "ferrite-universal.apk" to "https://example.com/all"
        assertEquals(universal, pickAsset(assets, listOf("arm64-v8a", "x86_64", "armeabi-v7a")))
        assertEquals(universal, pickAsset(assets, emptyList()))
    }

    @Test
    fun returnsNullWithoutCompatibleApk() {
        val assets = JSONArray(
            """[
                {"name":"ferrite-x86_64.apk","browser_download_url":"https://example.com/x86"},
                {"name":"ferrite-arm64-v8a.zip","browser_download_url":"https://example.com/zip"}
            ]""",
        )

        assertNull(pickAsset(assets, listOf("arm64-v8a")))
    }
}
