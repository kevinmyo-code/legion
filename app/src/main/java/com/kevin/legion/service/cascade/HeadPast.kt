package com.kevin.legion.service.cascade

import kotlinx.coroutines.delay

/**
 * When a clip is first HEARD: the player's head ([ReplyPlayer.headFrames]) passes [await]'s `frames`,
 * the frames written before the clip's first audio. A filler or a working line still queued ahead of
 * it in the same track is counted, never assumed gone. The way the first-sound line times its sound,
 * for a clip that need not be the first in the track.
 */
internal object HeadPast {
    /**
     * The time the head passed [frames], polled every [pollMs] while [watching] holds, up to [watchMs];
     * null when it did not. A null head is a track not playing yet (still starting): watched on. A head
     * read as [watching] ended is not trusted: it may be a later track's.
     */
    suspend fun await(
        frames: Long,
        head: () -> Long?,
        watchMs: Long,
        pollMs: Long,
        watching: () -> Boolean = { true },
        clock: () -> Long = System::currentTimeMillis,
    ): Long? {
        val until = clock() + watchMs
        while (watching() && clock() < until) {
            if ((head() ?: -1L) > frames) return clock().takeIf { watching() }
            delay(pollMs)
        }
        return null
    }
}
