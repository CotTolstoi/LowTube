package com.lowtube.android.ui.main

import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.SearchFilterParams
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class StubFilterRepo : InnerTubeSearchRepository(context = null) {
    val calls = mutableListOf<List<String?>>()

    override suspend fun recommendations(
        language: String,
        topic: String,
        discoveryLanguage: String,
        continuation: String?,
    ) = SearchPage(items = emptyList(), continuation = null)

    override suspend fun search(
        input: String,
        continuation: String?,
        language: String,
        searchFilter: String,
        uploadDate: String,
        duration: String,
        sortBy: String,
    ): SearchPage {
        calls += listOf(input, continuation, language, searchFilter, uploadDate, duration, sortBy)
        val id = if (continuation == null) "vid00000001" else "vid00000002"
        val next = if (continuation == null) "next-token" else null
        return SearchPage(
            items = listOf(VideoItem(id = id, title = "Result", url = "https://www.youtube.com/watch?v=$id")),
            continuation = next,
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SearchFilterTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun encodesParams() {
        assertNull(SearchFilterParams.encode())
        assertEquals("EgIQAQ==", SearchFilterParams.encode(searchFilter = "video"))
        assertEquals("EgIQAg==", SearchFilterParams.encode(searchFilter = "channel"))
        assertEquals("EgIQAw==", SearchFilterParams.encode(searchFilter = "playlist"))
        assertEquals("EgJAAQ==", SearchFilterParams.encode(searchFilter = "live"))
        assertEquals("EgIYAQ==", SearchFilterParams.encode(searchFilter = "shorts"))
        assertEquals("EgIYAQ==", SearchFilterParams.encode(searchFilter = "shorts", duration = "long"))
        assertEquals("EgIIAg==", SearchFilterParams.encode(uploadDate = "today"))
        assertEquals("CAMSAhAB", SearchFilterParams.encode(searchFilter = "video", sortBy = "view_count"))
        assertEquals("CAI=", SearchFilterParams.encode(sortBy = "upload_date"))
        assertEquals("EgIQAg==", SearchFilterParams.encode(searchFilter = "channel", duration = "short"))
        assertEquals("EgIQAw==", SearchFilterParams.encode(searchFilter = "playlist", duration = "long"))
    }

    @Test
    fun forwardsFilters() = runTest {
        val repo = StubFilterRepo()
        val vm = SearchViewModel(repo)

        vm.search(
            query = "kotlin",
            language = "en",
            pageSize = 25,
            searchFilter = "shorts",
            uploadDate = "week",
            duration = "short",
            sortBy = "view_count",
        )
        assertEquals(listOf("kotlin", null, "en", "shorts", "week", "short", "view_count"), repo.calls[0])
        assertEquals("shorts", vm.state.value.searchFilter)
        assertEquals("week", vm.state.value.searchUploadDate)
        assertEquals("short", vm.state.value.searchDuration)
        assertEquals("view_count", vm.state.value.searchSortBy)

        vm.loadMore(pageSize = 25, availableItemCount = 1)
        assertEquals(listOf("kotlin", "next-token", "en", "shorts", "week", "short", "view_count"), repo.calls[1])
        assertEquals(listOf("vid00000001", "vid00000002"), vm.state.value.items.map { it.id })
    }

    @Test
    fun forceRefreshKeepsSource() = runTest {
        val gate = CompletableDeferred<SearchPage>()
        val item = VideoItem(id = "home0000001", title = "Personal", url = "https://www.youtube.com/watch?v=home0000001")
        val vm = SearchViewModel(StubFilterRepo())
        vm.loadHome(
            language = "en",
            homePageLoader = { SearchPage(items = listOf(item), continuation = "c1") },
        )
        assertTrue(vm.state.value.homeUsingPersonalizedSource)

        vm.loadHome(
            language = "en",
            force = true,
            homePageLoader = { gate.await() },
        )
        assertTrue(vm.state.value.loading)
        assertTrue(vm.state.value.homeUsingPersonalizedSource)

        gate.complete(SearchPage(items = listOf(item), continuation = "c2"))
        assertFalse(vm.state.value.loading)
        assertTrue(vm.state.value.homeUsingPersonalizedSource)
    }
}
