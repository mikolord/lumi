package club.netcraze.phototv

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdateFeedTest {
    private val app = "club.netcraze.lumi.beta"
    private val name = "0.9.0-beta2"
    private val url = "https://github.com/mikolord/lumi/releases/download/android-v$name/lumi-android-$name.apk"
    private fun manifest() = JSONObject()
        .put("versionCode", 20).put("versionName", name).put("applicationId", app)
        .put("notes", "Новая версия").put("sha256", "ae".repeat(32)).put("url", url)
    private fun read(json: JSONObject, installed: Int = 19) = UpdateFeed.parse(json.toString(), app, installed)

    @Test fun universalUsesTheSameFixedFeedRegardlessOfThePhotoServer() {
        assertEquals("https://raw.githubusercontent.com/mikolord/lumi/tv-updates/android/version.json",
            UpdateFeed.url(app, "https://photos.example"))
        assertEquals("https://raw.githubusercontent.com/mikolord/lumi/tv-updates/tv/version.json",
            UpdateFeed.url(UpdateFeed.CLASSIC_PACKAGE))
        assertThrows(UpdateFailure::class.java) { UpdateFeed.url("club.netcraze.lumi.preview") }
    }

    @Test fun offersExactlyOneNewerBuildAndPreservesNotes() {
        val info = read(manifest())!!
        assertEquals(name, info.versionName)
        assertEquals(url, info.url)
        assertEquals(20, info.versionCode)
        assertEquals("Новая версия", info.notes)
        assertNull(read(manifest(), 20))
        assertNull(read(manifest(), 21))
    }

    @Test fun universalRejectsClassicAndUnidentifiedPackages() {
        for (value in listOf(UpdateFeed.CLASSIC_PACKAGE, "", "club.netcraze.lumi.preview"))
            assertThrows(UpdateFailure::class.java) { read(manifest().put("applicationId", value)) }
        assertThrows(UpdateFailure::class.java) { UpdateFeed.parse(manifest().toString(), UpdateFeed.CLASSIC_PACKAGE, 17) }
    }

    @Test fun universalDoesNotFollowOtherHostsOrDifferentVersions() {
        for (value in listOf(url.replace("https:", "http:"), url.replace("mikolord", "other"),
            url.replace("beta2.apk", "beta3.apk"), "/latest.apk", "$url?next=x")) {
            assertThrows(UpdateFailure::class.java) { read(manifest().put("url", value)) }
        }
    }

    @Test fun malformedMetadataIsNotReportedAsUpToDate() {
        for ((key, value) in listOf("versionCode" to -1, "versionCode" to 3.5,
            "versionName" to "latest", "sha256" to "ab", "sha256" to "z".repeat(64))) {
            assertThrows(UpdateFailure::class.java) { read(manifest().put(key, value)) }
        }
    }

    @Test fun existingTvManifestStillWorksForItsOriginalSigningIdentity() {
        val legacy = manifest().put("versionCode", 17).put("versionName", "0.7.4")
            .put("url", "https://github.com/mikolord/lumi/releases/download/tv-v0.7.4/lumi-tv-0.7.4.apk")
        legacy.remove("applicationId")
        assertNotNull(UpdateFeed.parse(legacy.toString(), UpdateFeed.CLASSIC_PACKAGE, 16))
        assertNull(UpdateFeed.parse(legacy.toString(), UpdateFeed.CLASSIC_PACKAGE, 17))
        assertThrows(UpdateFailure::class.java) { read(legacy) }
    }

    @Test fun laterOnlyDefersTheSameVersionAndRecoversAfterClockChange() {
        val at = 12345678L
        assertFalse(UpdateTiming.canPrompt(20, 20, at, at + UpdateTiming.LATER_MS - 1))
        assertTrue(UpdateTiming.canPrompt(20, 20, at, at + UpdateTiming.LATER_MS))
        assertTrue(UpdateTiming.canPrompt(21, 20, at, at + 1))
        assertTrue(UpdateTiming.canPrompt(20, 20, at, at - 1))
    }
}
