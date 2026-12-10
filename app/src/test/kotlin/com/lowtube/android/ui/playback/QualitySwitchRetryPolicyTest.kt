package com.lowtube.android.ui.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QualitySwitchRetryPolicyTest {
    @Test
    fun excludesCurrentAndPreviouslyAttemptedClientsOn403QualitySwitch() {
        val firstRetry = qualitySwitchAlternateClientRetry(
            attemptsUsed = 0,
            height = 720,
            httpStatusCode = 403,
            currentClientName = "ANDROID",
        )
        assertNotNull(firstRetry)
        assertEquals("WEB", firstRetry!!.preferredClientName)
        assertEquals(setOf("ANDROID"), firstRetry.excludedClientNames)
        assertEquals(1, firstRetry.nextAttempt)
        assertEquals(720, firstRetry.height)

        val secondRetry = qualitySwitchAlternateClientRetry(
            attemptsUsed = firstRetry.nextAttempt,
            height = 720,
            httpStatusCode = 403,
            currentClientName = firstRetry.preferredClientName,
            attemptedClientNames = firstRetry.excludedClientNames,
        )
        assertNotNull(secondRetry)
        assertEquals("IOS", secondRetry!!.preferredClientName)
        assertEquals(setOf("ANDROID", "WEB"), secondRetry.excludedClientNames)
        assertEquals(2, secondRetry.nextAttempt)
    }

    @Test
    fun returnsNullWhenRetryBudgetExhaustedOrNon403OrAllClientsExcluded() {
        assertNull(
            qualitySwitchAlternateClientRetry(
                attemptsUsed = 2,
                height = 720,
                httpStatusCode = 403,
                currentClientName = "IOS",
                attemptedClientNames = setOf("ANDROID", "WEB"),
            ),
        )
        assertNull(
            qualitySwitchAlternateClientRetry(
                attemptsUsed = 0,
                height = 720,
                httpStatusCode = 404,
                currentClientName = "ANDROID",
            ),
        )
        assertNull(
            qualitySwitchAlternateClientRetry(
                attemptsUsed = 0,
                height = 720,
                httpStatusCode = 403,
                currentClientName = "ANDROID",
                attemptedClientNames = setOf("WEB", "IOS", "MWEB", "WATCH_PAGE"),
            ),
        )
    }
}
