package com.lowtube.android.ui.main

import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SearchVmHomeTest {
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
    fun personalizedHomeThenLoadMore() = runTest {
        val p1 = VideoItem(id = "vid00000001", title = "Home 1", url = "https://www.youtube.com/watch?v=vid00000001")
        val p2 = VideoItem(id = "vid00000002", title = "Home 2", url = "https://www.youtube.com/watch?v=vid00000002")
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ) = error("General recommendations should not be called")
        }
        val vm = SearchViewModel(repo)
        val tokens = ArrayList<String?>()

        vm.loadHome(
            language = "en",
            pageSize = 1,
            cacheNamespace = "user@example.com",
            homePageLoader = { token ->
                tokens.add(token)
                if (token == null) SearchPage(listOf(p1), "cont-2")
                else SearchPage(listOf(p2), "cont-3")
            },
        )
        assertEquals(listOf<String?>(null), tokens)
        assertTrue(vm.state.value.homeUsingPersonalizedSource)
        assertNull(vm.state.value.homeNotice)

        vm.loadMore(pageSize = 1)
        assertEquals(listOf(null, "cont-2"), tokens)
        assertEquals(listOf(p1, p2), vm.state.value.items)
        assertEquals(2, vm.state.value.displayLimit)
        assertEquals("cont-3", vm.state.value.continuation)
        assertTrue(vm.state.value.homeUsingPersonalizedSource)
    }

    @Test
    fun loadMoreSwitchesToGeneralOnError() = runTest {
        val p1 = VideoItem(id = "vid00000001", title = "Pers 1", url = "https://www.youtube.com/watch?v=vid00000001")
        val g1 = VideoItem(id = "vid00000002", title = "Gen 1", url = "https://www.youtube.com/watch?v=vid00000002")
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ) = SearchPage(listOf(p1, g1), "gen-cont-2")
        }
        val vm = SearchViewModel(repo)

        vm.loadHome(
            language = "en",
            pageSize = 1,
            cacheNamespace = "user@example.com",
            homePageLoader = { token ->
                if (token == null) SearchPage(listOf(p1), "pers-cont-2")
                else throw IOException("Token expired")
            },
            personalizedFallbackMessage = "Fallback notice",
        )
        vm.loadMore(pageSize = 1, personalizedFallbackMessage = "Fallback notice")

        val state = vm.state.value
        assertEquals(listOf(p1, g1), state.items)
        assertEquals(2, state.displayLimit)
        assertEquals("gen-cont-2", state.continuation)
        assertFalse(state.homeUsingPersonalizedSource)
        assertEquals("Fallback notice", state.homeNotice)
        assertEquals(0, state.continuationPagesLoaded)
    }

    @Test
    fun accountSwitchIsolatesAndClearsCache() = runTest {
        val vA = VideoItem(id = "vidA0000001", title = "A", url = "https://www.youtube.com/watch?v=vidA0000001")
        val vB = VideoItem(id = "vidB0000001", title = "B", url = "https://www.youtube.com/watch?v=vidB0000001")
        val vA2 = VideoItem(id = "vidA0000002", title = "A2", url = "https://www.youtube.com/watch?v=vidA0000002")
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ) = SearchPage(emptyList(), null)
        }
        val vm = SearchViewModel(repo)
        var callsA = 0

        vm.loadHome(
            language = "en",
            cacheNamespace = "a@example.com",
            homePageLoader = {
                callsA++
                SearchPage(listOf(if (callsA == 1) vA else vA2), null)
            },
        )
        assertEquals(listOf(vA), vm.state.value.items)

        vm.loadHome(
            language = "en",
            cacheNamespace = "browser:deadbeef",
            homePageLoader = { SearchPage(listOf(vB), null) },
        )
        assertEquals(listOf(vB), vm.state.value.items)

        vm.loadHome(
            language = "en",
            cacheNamespace = "a@example.com",
            homePageLoader = { error("Should use cache") },
        )
        assertEquals(listOf(vA), vm.state.value.items)

        vm.clearHomeCache("a@example.com")
        vm.loadHome(
            language = "en",
            cacheNamespace = "a@example.com",
            homePageLoader = {
                callsA++
                SearchPage(listOf(vA2), null)
            },
        )
        assertNotNull(vm.state.value.items.firstOrNull())
        assertEquals(listOf(vA2), vm.state.value.items)
        assertEquals(2, callsA)
    }
}
