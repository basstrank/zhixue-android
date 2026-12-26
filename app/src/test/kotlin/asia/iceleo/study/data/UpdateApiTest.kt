package asia.iceleo.study.data

import asia.iceleo.study.data.update.parseUpdateResponse
import asia.iceleo.study.data.update.toSavedJson
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateApiTest {
    @Test
    fun distinguishesOptionalAndRequiredOffersAndRestoresMetadata() {
        val optional = requireNotNull(parseUpdateResponse(response(), 14).offer)
        assertFalse(optional.required)
        val json = response()
        json.getJSONObject("latest").put("minSupportedVersionCode", 15)
        val required = requireNotNull(parseUpdateResponse(json, 14).offer)
        assertTrue(required.required)
        assertEquals(required, parseUpdateResponse(required.toSavedJson(), 14).offer)
        assertTrue(requireNotNull(parseUpdateResponse(response().put("force", true), 14).offer).required)
    }

    @Test
    fun rejectsAnUnreachableMinimumOrNonIntegralVersionInsteadOfLockingTheApp() {
        for ((key, number) in listOf(
            "minSupportedVersionCode" to 16, "minSupportedVersionCode" to -1,
            "minSupportedVersionCode" to 14.9, "versionCode" to 15.9, "versionCode" to "15",
        )) {
            val response = response().put("force", true)
            response.getJSONObject("latest").put(key, number)
            assertThrows("$key=$number", IOException::class.java) { parseUpdateResponse(response, 14) }
        }
    }

    @Test
    fun anIntermediateUpgradeThatMeetsTheMinimumIsNoLongerForcedByTheCache() {
        val json = response()
        json.getJSONObject("latest").put("minSupportedVersionCode", 14)
        val saved = requireNotNull(parseUpdateResponse(json, 13).offer).toSavedJson()
        assertTrue(requireNotNull(parseUpdateResponse(saved, 13).offer).required)
        assertFalse(requireNotNull(parseUpdateResponse(saved, 14).offer).required)
    }

    @Test
    fun ignoresUnpublishedCurrentAndOlderReleases() {
        assertNull(parseUpdateResponse(response().put("update_available", false), 14).offer)
        assertNull(parseUpdateResponse(response(), 15).offer)
        assertNull(parseUpdateResponse(response(), 20).offer)
    }

    @Test
    fun rejects200ResponsesThatDoNotDeclareTheirAvailability() {
        assertThrows(IOException::class.java) {
            parseUpdateResponse(JSONObject().put("latest", JSONObject().put("versionCode", 15)), 14)
        }
        assertThrows(IOException::class.java) {
            parseUpdateResponse(JSONObject().put("update_available", true), 14)
        }
    }

    @Test
    fun aNoUpdateResponseStillCarriesTheServerInterval() {
        val parsed = parseUpdateResponse(
            response()
                .put("update_available", false)
                .put("policy", JSONObject().put("checkIntervalHours", 6)),
            14,
        )

        assertNull(parsed.offer)
        assertEquals(6, parsed.intervalHours)
    }

    @Test
    fun rejectsMalformedShaAndUntrustedDownloadAddresses() {
        val malformed = response()
        malformed.getJSONObject("latest").put("sha256", "0")
        assertThrows(IOException::class.java) { parseUpdateResponse(malformed, 14) }
        for (url in listOf(
            "http://study.iceleo.asia/download/android/zhixue.apk",
            "https://study.iceleo.asia.example.org/download/android/zhixue.apk",
            "https://other@study.iceleo.asia/download/android/zhixue.apk",
            "https://study.iceleo.asia:8080/download/android/zhixue.apk",
            "https://study.iceleo.asia/download/android/%2e%2e/zhixue.apk",
            "https://study.iceleo.asia/api/v1/session.apk",
        )) {
            val json = response()
            json.getJSONObject("latest").put("downloadUrl", url)
            assertThrows(url, IOException::class.java) { parseUpdateResponse(json, 14) }
        }
    }

    @Test
    fun defaultsMissingOptionalFieldsAndBoundsCheckInterval() {
        val json = response()
        json.getJSONObject("latest").remove("sizeBytes")
        val parsed = parseUpdateResponse(json, 14)
        assertEquals(24, parsed.intervalHours)
        assertNull(parsed.offer?.size)
        json.put("policy", JSONObject().put("checkIntervalHours", 9999))
        assertEquals(168, parseUpdateResponse(json, 14).intervalHours)
    }

    private fun response() = JSONObject().put("update_available", true).put(
        "latest",
        JSONObject().put("versionCode", 15).put("versionName", "0.1.14")
            .put("sizeBytes", 12345).put("sha256", "ab".repeat(32))
            .put("downloadUrl", "https://study.iceleo.asia/download/android/zhixue-0.1.14-15.apk"),
    )
}
