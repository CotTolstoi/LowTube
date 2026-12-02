package com.lowtube.android.ui.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lowtube.android.MainActivity
import com.lowtube.android.R
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackSession
import com.lowtube.android.data.PlaybackSessionStore
import com.lowtube.android.model.VideoItem
import com.lowtube.android.playback.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in app-level queue transition acceptance; it advances the session without decoding media. */
@RunWith(AndroidJUnit4::class)
class PlaybackQueueBackgroundAcceptanceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun queueItemTransitionUpdatesBackgroundMainActivity() = runBlocking {
        assumeTrue(
            "Pass -e runPlaybackQueueBackgroundAcceptance true after playback queue lifecycle changes",
            InstrumentationRegistry.getArguments().getString("runPlaybackQueueBackgroundAcceptance") == "true",
        )
        val activity = compose.activity
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = context.getSharedPreferences("lowtube_settings", Context.MODE_PRIVATE)
        val savedPreferenceKeys = listOf("first_run_complete", "playback_auto_next", "playback_preload_next")
        val savedPreferences = savedPreferenceKeys.associateWith { key -> settings.all[key] }
        val library = LocalLibraryRepository(context)
        val sessionStore = PlaybackSessionStore(context)
        val previousSession = sessionStore.load()
        val controllerFuture = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        ).buildAsync()
        var controller: MediaController? = null
        var testQueueRowId = 0L
        val current = VideoItem(
            id = "aqz-KE-bpKQ",
            title = "Background queue current fixture",
            channel = "Blender Foundation",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
        )
        val queued = current.copy(title = "Background queue next fixture")

        try {
            check(settings.edit().putBoolean("first_run_complete", true)
                .putBoolean("playback_auto_next", true)
                .putBoolean("playback_preload_next", true).commit())
            library.enqueueAllAtFront(listOf(queued))
            val queueRow = library.queue().firstOrNull { it.video.title == queued.title }
                ?: throw AssertionError("Could not stage the isolated queue fixture")
            testQueueRowId = queueRow.rowId
            sessionStore.save(current, null, null, null)
            controller = withContext(Dispatchers.Main.immediate) {
                withTimeout(20_000) {
                    while (!controllerFuture.isDone) delay(50)
                    controllerFuture.get()
                }
            }
            val activeController = requireNotNull(controller)
            fun item(title: String, queueRowId: Long? = null): MediaItem {
                val extras = Bundle().apply {
                    putLong(PLAYBACK_REQUEST_ID_EXTRA, 0L)
                    queueRowId?.let { putLong(PRELOADED_QUEUE_ROW_ID_EXTRA, it) }
                }
                val metadata = MediaMetadata.Builder().setTitle(title).setArtist(current.channel).setExtras(extras).build()
                return MediaItem.Builder().setMediaId(current.id).setUri(Uri.parse(current.url)).setMediaMetadata(metadata).build()
            }
            suspend fun playerSnapshot(): Pair<Int, Long> = withContext(Dispatchers.Main.immediate) {
                activeController.currentMediaItemIndex to activeController.currentPosition
            }
            val nextItem = item(queued.title, queueRow.rowId)
            withContext(Dispatchers.Main.immediate) {
                activeController.pause()
                activeController.clearMediaItems()
                activeController.setMediaItems(listOf(item(current.title), nextItem), 0, 0L)
            }

            compose.activityRule.scenario.recreate()
            val openPlayer = compose.activity.getString(R.string.mini_player_open)
            val openMiniPlayerMatcher = SemanticsMatcher("miniPlayerOpen=$openPlayer") { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == openPlayer
            }
            compose.waitUntil(15_000) {
                compose.onAllNodes(openMiniPlayerMatcher).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(openMiniPlayerMatcher).performClick()
            compose.waitForIdle()
            compose.runOnUiThread {
                activeController.seekToNextMediaItem()
                compose.activity.onBackPressedDispatcher.onBackPressed()
            }
            compose.waitUntil(15_000) {
                compose.onAllNodes(openMiniPlayerMatcher).fetchSemanticsNodes().isNotEmpty()
            }

            withTimeout(15_000) {
                while (true) {
                    val nextTitle = withContext(Dispatchers.Main.immediate) {
                        activeController.currentMediaItem?.mediaMetadata?.title?.toString()
                    }
                    if (nextTitle == queued.title) break
                    delay(100)
                }
            }
            withTimeout(15_000) {
                while (true) {
                    val saved = sessionStore.load()?.video
                    val queueStillContainsFixture = withContext(Dispatchers.IO) {
                        library.queue().any { it.rowId == testQueueRowId }
                    }
                    if (saved?.title == queued.title && !queueStillContainsFixture) break
                    delay(100)
                }
            }
            assertEquals(queued.title, sessionStore.load()?.video?.title)
            withContext(Dispatchers.Main.immediate) { activeController.pause() }
        } finally {
            withContext(Dispatchers.Main.immediate) {
                controller?.pause()
                controller?.clearMediaItems()
                MediaController.releaseFuture(controllerFuture)
            }
            if (testQueueRowId > 0L) withContext(Dispatchers.IO) { library.removeQueueEntry(testQueueRowId) }
            if (previousSession == null) sessionStore.clear()
            else sessionStore.save(previousSession.video, previousSession.queueRowId, previousSession.localAudioTrack, previousSession.localVideoSource)
            settings.edit().apply {
                savedPreferences.forEach { (key, value) ->
                    when (value) {
                        null -> remove(key)
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is String -> putString(key, value)
                    }
                }
            }.commit()
            library.close()
            compose.activityRule.scenario.recreate()
        }
    }

}
