package app.ferrite.android.update

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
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
