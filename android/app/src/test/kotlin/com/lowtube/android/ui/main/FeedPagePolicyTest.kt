package com.lowtube.android.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedPagePolicyTest {
    @Test
    fun revealsBufferedResultsInPageSizedChunks() {
        assertEquals(20, FeedPagePolicy.nextDisplayLimit(currentLimit = 10, pageSize = 10, availableCount = 24))
        assertEquals(24, FeedPagePolicy.nextDisplayLimit(currentLimit = 20, pageSize = 10, availableCount = 24))
    }

    @Test
    fun onlyRequestsAnotherNetworkPageAfterBufferedItemsAreVisible() {
        assertTrue(FeedPagePolicy.hasBufferedResults(availableCount = 21, displayLimit = 20))
        assertFalse(FeedPagePolicy.hasBufferedResults(availableCount = 20, displayLimit = 20))
    }

    @Test
    fun homeInfinitePrefetchTriggersAtHomeDistanceWhileDefaultRemainsFour() {
        assertEquals(4, FeedAutoPaginationPolicy.DEFAULT_PREFETCH_DISTANCE)
        assertEquals(8, FeedAutoPaginationPolicy.HOME_INFINITE_PREFETCH_DISTANCE)
        assertFalse(FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex = 11, itemCount = 20))
        assertTrue(
            FeedAutoPaginationPolicy.shouldPrefetch(
                lastVisibleIndex = 12,
                itemCount = 20,
                prefetchDistance = FeedAutoPaginationPolicy.HOME_INFINITE_PREFETCH_DISTANCE,
            ),
        )
        assertFalse(
            FeedAutoPaginationPolicy.shouldPrefetch(
                lastVisibleIndex = 11,
                itemCount = 20,
                prefetchDistance = FeedAutoPaginationPolicy.HOME_INFINITE_PREFETCH_DISTANCE,
            ),
        )
    }
}
