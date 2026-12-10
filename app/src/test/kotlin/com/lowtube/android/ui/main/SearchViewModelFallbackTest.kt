package com.lowtube.android.ui.main

import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import java.io.IOException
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

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelFallbackTest {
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
    fun fallsBackToGeneralRecommendationsWhenPersonalizedLoaderFails() = runTest {
        val generalItem = VideoItem(id = "gen-1", title = "General", url = "https://www.youtube.com/watch?v=gen-1")
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ) = SearchPage(items = listOf(generalItem), continuation = "topic-cont")
        }
        val viewModel = SearchViewModel(repo)

        viewModel.loadHome(
            language = "en",
            homePageLoader = { throw IOException("OAuth unavailable") },
            personalizedFallbackMessage = "Fallback active",
        )

        val state = viewModel.state.value
        assertEquals(listOf(generalItem), state.items)
        assertEquals("Fallback active", state.homeNotice)
        assertFalse(state.homeUsingPersonalizedSource)
        assertFalse(state.loading)
    }

    @Test
    fun fallsBackToGeneralRecommendationsWhenPersonalizedLoaderReturnsEmpty() = runTest {
        val generalItem = VideoItem(id = "gen-2", title = "General 2", url = "https://www.youtube.com/watch?v=gen-2")
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ) = SearchPage(items = listOf(generalItem), continuation = null)
        }
        val viewModel = SearchViewModel(repo)

        viewModel.loadHome(
            language = "en",
            homePageLoader = { SearchPage(items = emptyList(), continuation = null) },
            personalizedFallbackMessage = "Empty fallback",
        )

        val state = viewModel.state.value
        assertEquals(listOf(generalItem), state.items)
        assertEquals("Empty fallback", state.homeNotice)
        assertFalse(state.homeUsingPersonalizedSource)
    }

    @Test
    fun keepsPersonalizedSourceWhenLoaderReturnsItems() = runTest {
        val personalItem = VideoItem(id = "pers-1", title = "Personal", url = "https://www.youtube.com/watch?v=pers-1")
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ) = error("General recommendations should not be called")
        }
        val viewModel = SearchViewModel(repo)

        viewModel.loadHome(
            language = "en",
            homePageLoader = { SearchPage(items = listOf(personalItem), continuation = "next") },
        )

        val state = viewModel.state.value
        assertEquals(listOf(personalItem), state.items)
        assertNull(state.homeNotice)
        assertTrue(state.homeUsingPersonalizedSource)
    }
}
