package asia.iceleo.study.data

import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.readRequiredPolicy
import asia.iceleo.study.data.update.storedRequiredPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A remembered forced update must keep blocking across a restart, but a withdrawn, superseded,
 * installed or expired policy must never lock the app.
 */
class UpdatePolicyTest {
    private val required = UpdateOffer(
        code = 16,
        name = "0.2.1",
        size = 12_000,
        sha256 = "cd".repeat(32),
        url = "https://study.iceleo.asia/download/android/zhixue-0.2.1.apk",
        changelog = "",
        required = true,
    )
    private val optional = required.copy(code = 17, required = false)
    private val window = 24 * 3_600_000L

    @Test
    fun aValidRequiredPolicyIsRestoredUntilItsWindowEnds() {
        val raw = storedRequiredPolicy(required, intervalHours = 24, now = 1_000)

        assertEquals(required, readRequiredPolicy(raw, installedCode = 15, now = 2_000))
        assertEquals(required, readRequiredPolicy(raw, 15, 1_000 + window - 1))
    }

    @Test
    fun invalidFutureExpiryCannotKeepTheDeviceLockedAfterAClockRollback() {
        val raw = storedRequiredPolicy(required, 24, 10_000L)
        assertNull(readRequiredPolicy(raw, 15, 1_000L))
        val corrupt = org.json.JSONObject(raw!!).put("validUntil", Long.MAX_VALUE).toString()
        assertNull(readRequiredPolicy(corrupt, 15, 10_001L))
    }

    @Test
    fun aPolicyIsExpiredAtItsWindowBoundary() {
        val raw = storedRequiredPolicy(required, intervalHours = 24, now = 1_000)

        assertNull(readRequiredPolicy(raw, 15, 1_000 + window))
        assertNull(readRequiredPolicy(raw, 15, 1_000 + window + 1))
    }

    @Test
    fun anInstalledOrOlderPolicyNoLongerBlocks() {
        val raw = storedRequiredPolicy(required, intervalHours = 24, now = 1_000)

        assertNull("The offered code is already installed", readRequiredPolicy(raw, 16, 2_000))
        assertNull("A newer build must not be asked to update", readRequiredPolicy(raw, 20, 2_000))
    }

    @Test
    fun optionalOffersAreNeverRemembered() {
        assertNull(storedRequiredPolicy(optional, intervalHours = 24, now = 1_000))
    }

    @Test
    fun malformedOrPartialPoliciesAreIgnoredInsteadOfBlocking() {
        for (raw in listOf(
            null,
            "",
            "{",
            "{}",
            """{"validUntil":9999999999999}""",
            """{"validUntil":9999999999999,"offer":{}}""",
            """{"offer":{"update_available":true,"force":true,"latest":{"versionCode":16}}}""",
        )) {
            assertNull("Unexpected policy for [$raw]", readRequiredPolicy(raw, 15, 1_000))
        }
    }

    @Test
    fun theStoredWindowFollowsTheServerIntervalWithinBounds() {
        val shortest = storedRequiredPolicy(required, intervalHours = 0, now = 1_000)!!
        val longest = storedRequiredPolicy(required, intervalHours = 9_999, now = 1_000)!!

        assertEquals(required, readRequiredPolicy(shortest, 15, 1_000 + 59 * 60_000L))
        assertNull(readRequiredPolicy(shortest, 15, 1_000 + 60 * 60_000L))
        assertEquals(required, readRequiredPolicy(longest, 15, 1_000 + 168 * 3_600_000L - 1))
        assertNull(readRequiredPolicy(longest, 15, 1_000 + 168 * 3_600_000L))
    }
}
