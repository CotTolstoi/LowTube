package com.lowtube.android.data

import com.lowtube.android.model.YouTubePlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.fail
import org.junit.Test

class YouTubeDataApiRepositoryTest {
    private val repo = YouTubeDataApiRepository()

    @Test
    fun rejectsSystemPlaylistsOutsidePlPrefixForAllMutations() = runBlocking {
        val systemPlaylist = YouTubePlaylist(id = "WL", title = "Watch later", videoCount = 0)

        assertFailsWithIllegalArgument { repo.deletePlaylist("token", "WL") }
        assertFailsWithIllegalArgument { repo.renamePlaylist("token", systemPlaylist, "New") }
        assertFailsWithIllegalArgument { repo.setPlaylistPrivacy("token", systemPlaylist, "private") }
        assertFailsWithIllegalArgument { repo.removePlaylistItem("token", "LL", "item-1") }
        assertFailsWithIllegalArgument { repo.movePlaylistItem("token", "LL", "item-1", "dQw4w9WgXcQ", 0) }
    }

    @Test
    fun rejectsBlankTokensAndInvalidIdentifiersBeforeNetwork() = runBlocking {
        val validPlaylist = YouTubePlaylist(id = "PL123", title = "Mine", videoCount = 1)

        assertFailsWithIllegalArgument { repo.subscriptions("   ") }
        assertFailsWithIllegalArgument { repo.renamePlaylist(" ", validPlaylist, "Renamed") }
        assertFailsWithIllegalArgument { repo.renamePlaylist("token", validPlaylist, "   ") }
        assertFailsWithIllegalArgument { repo.setPlaylistPrivacy("token", validPlaylist, "invalid") }
        assertFailsWithIllegalArgument { repo.movePlaylistItem("token", "PL123", "item-1", "bad", 0) }
        assertFailsWithIllegalArgument { repo.movePlaylistItem("token", "PL123", "item-1", "dQw4w9WgXcQ", -1) }
    }

    private suspend fun assertFailsWithIllegalArgument(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected.
        } catch (other: Throwable) {
            if (other is CancellationException) throw other
            fail("Unexpected exception type: ${other::class.java.simpleName}")
        }
    }
}
