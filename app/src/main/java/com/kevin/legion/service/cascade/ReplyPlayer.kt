package com.kevin.legion.service.cascade

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plays the laptop's speech: PCM16 mono at the service's rate on a MODE_STREAM [AudioTrack].
 * A copy of the playback half of [com.kevin.legion.service.GeminiLiveSession] (Kevin's rule for
 * this branch: the Live path is not refactored to share code), trimmed to what the cascade needs.
 *
 * In call-style audio (barge-in on) it plays on the voice-communication usage, so the platform's
 * echo canceller has the reply as its reference, exactly as Live does; otherwise on the assistant
 * usage. [flush] stops a reply at once (barge-in, tap) and makes every write still in flight for
 * the old reply a no-op.
 */
@Suppress("TooManyFunctions") // one track's life: write, pause and resume, flush, rebuild, drain, release
internal class ReplyPlayer(
    val sampleRate: Int,
    private val callAudio: () -> Boolean,
    /**
     * Speaking speed, pitch kept (2026-11-17: the cloud voice was too slow; default 1.15x): read when
     * the track is built, so a Settings change applies from the next conversation. Every voice and
     * every scripted clip plays through here, so all of them speed up alike.
     */
    private val speed: () -> Float = { 1f },
) {
    private val lock = Any()
    private var track: AudioTrack? = null
    @Volatile private var framesWritten = 0L
    private val generation = AtomicInteger(0)

    // Bumped by every flush, rebuild and release: the head a watch reads is still the track it started on.
    private val trackGen = AtomicInteger(0)
    @Volatile private var released = false

    /** The track's buffer in frames (its default start threshold before API 31, [ShortClip]). */
    @Volatile private var bufferFrames = sampleRate / 2

    /** Held by a suspected barge-in ([pause]): the track keeps its buffer and the writer waits. */
    @Volatile private var paused = false

    /** The generation a writer must carry; a [flush] in between makes its writes no-ops. */
    fun generation(): Int = generation.get()

    /**
     * The track a playback-head watch must still be on ([HeadPast]): a [flush], [rebuild] or [release]
     * in between ends the watch, since the frame count starts again at zero and a later reply's audio
     * would read as the watched clip's. Not the write [generation]: a reply begun before a rebuild plays on.
     */
    fun trackGeneration(): Int = trackGen.get()

    /**
     * Writes [pcm] (blocking while the buffer is full, or while [pause]d). False once flushed or
     * released. A paused track may take a short count or none ([AudioTrack.write]): the rest waits
     * for [resume], never for a track that is not draining.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod") // every way a write stops early is a flush or a release
    fun write(pcm: ByteArray, gen: Int): Boolean {
        val t = synchronized(lock) {
            if (released || gen != generation.get()) return false
            val tr = track ?: build().also { track = it }
            try {
                if (!paused && tr.playState != AudioTrack.PLAYSTATE_PLAYING) tr.play()
            } catch (_: IllegalStateException) {
                return false
            }
            tr
        }
        var offset = 0
        while (offset < pcm.size) {
            if (gen != generation.get() || track !== t) return false
            if (paused) {
                Thread.sleep(POLL_MS)
                continue
            }
            val n = try {
                t.write(pcm, offset, pcm.size - offset)
            } catch (_: IllegalStateException) {
                return false
            }
            if (n < 0 || (n == 0 && !paused)) return false
            offset += n
        }
        framesWritten += offset / BYTES_PER_FRAME
        return true
    }

    /**
     * Holds playback where it is (a suspected barge-in, [BargeHold]): the track keeps what it has, a
     * write waits, and a drain does not count the time. [resume] plays on from the same frame; [flush]
     * or [release] drop it. [gen] is the [generation] read before the hold: false, and nothing
     * paused, once a [flush] came in between (a tap), so no later reply is left waiting (review r2 L2).
     */
    fun pause(gen: Int): Boolean = synchronized(lock) {
        if (released || gen != generation.get()) return@synchronized false
        paused = true
        track?.let { runCatching { it.pause() } }
        true
    }

    /** Plays on from the frame [pause] held. False when nothing was paused. */
    fun resume(): Boolean = synchronized(lock) {
        if (!paused) return@synchronized false
        paused = false
        track?.let { runCatching { it.play() } }
        true
    }

    /** Drops everything queued and playing now, a [pause] included. */
    fun flush() {
        generation.incrementAndGet()
        trackGen.incrementAndGet()
        synchronized(lock) {
            paused = false
            track?.let {
                runCatching {
                    it.pause()
                    it.flush()
                    it.play()
                }
            }
            framesWritten = 0
        }
    }

    /**
     * Rebuilds on the next write (the call-audio mode changed); a [pause]d buffer goes with the track.
     * A writer's [generation] stands, so a reply begun before plays on the new route; a head watch of
     * the old track ends ([trackGeneration]).
     */
    fun rebuild() = synchronized(lock) {
        trackGen.incrementAndGet()
        paused = false
        track?.let { runCatching { it.pause(); it.flush(); it.release() } }
        track = null
        framesWritten = 0
    }

    /**
     * Waits until the last written frame has played, or [timeoutMs], or the head moved and then stopped
     * for [DrainRule.STALL_MS] (2026-11-21). A head that has not moved yet is a track still starting (a
     * Bluetooth sink may take over a second): only the caller's [timeoutMs] bounds that (review H1).
     * Time [pause]d counts toward neither the timeout nor the stall: the reply is held, not drained.
     */
    suspend fun awaitDrained(timeoutMs: Long = DRAIN_TIMEOUT_MS) {
        var deadline = System.currentTimeMillis() + timeoutMs
        var lastHead = -1L
        var firstHead = -1L
        var movedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            if (paused && !released) {
                // The time actually held, not the poll asked for: a long pause must not run the deadline out.
                val heldFrom = System.currentTimeMillis()
                delay(POLL_MS)
                deadline += System.currentTimeMillis() - heldFrom
                movedAt = System.currentTimeMillis()
                continue
            }
            val head = synchronized(lock) {
                val t = track ?: return@synchronized null
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) return@synchronized null
                try {
                    t.playbackHeadPosition.toLong() and HEAD_MASK
                } catch (_: IllegalStateException) {
                    null
                }
            } ?: return
            val now = System.currentTimeMillis()
            if (firstHead < 0) firstHead = head
            if (head != lastHead) {
                lastHead = head
                movedAt = now
            }
            // Drained, or it played and then stopped: done. Not yet moving is still starting.
            if (head >= framesWritten || DrainRule.stalled(head != firstHead, now - movedAt)) return
            delay(POLL_MS)
        }
    }

    /** Frames written since the track was built or last flushed: the head passes this once they have played. */
    fun writtenFrames(): Long = framesWritten

    /** Audio written and not yet played, in ms of the source (0 with no playing track). */
    fun aheadMs(): Long = synchronized(lock) {
        // Paused, the buffer is still ahead of the ear ([pause]): what was written is not yet heard.
        val t = track?.takeIf { it.playState == AudioTrack.PLAYSTATE_PLAYING || paused } ?: return@synchronized 0L
        val head = runCatching { t.playbackHeadPosition.toLong() and HEAD_MASK }.getOrElse { framesWritten }
        (framesWritten - head).coerceAtLeast(0L) * MS_PER_S / sampleRate
    }

    /**
     * The frame the device says it has PRESENTED ([AudioTrack.getTimestamp]), in the device's own
     * count (it may not reset on a flush: compare only with an earlier reading); null when the
     * track gives no timestamp (none yet, not playing, or unsupported).
     */
    /**
     * [pcm] as a short clip must be written so it starts at once ([ShortClip.startable]): unchanged
     * from API 31, where the track starts at one frame; padded with silence to the buffer below it.
     */
    fun startable(pcm: ByteArray): ByteArray = ShortClip.startable(pcm, bufferFrames, Build.VERSION.SDK_INT)

    /** Frames the mixer has taken since the track was built or last flushed; null with no track playing. */
    fun headFrames(): Long? = synchronized(lock) {
        val t = track?.takeIf { it.playState == AudioTrack.PLAYSTATE_PLAYING } ?: return@synchronized null
        runCatching { t.playbackHeadPosition.toLong() and HEAD_MASK }.getOrNull()
    }

    fun presentedFrame(): Long? = synchronized(lock) {
        val t = track?.takeIf { it.playState == AudioTrack.PLAYSTATE_PLAYING } ?: return@synchronized null
        val ts = android.media.AudioTimestamp()
        runCatching { t.getTimestamp(ts) }.getOrDefault(false).takeIf { it }?.let { ts.framePosition }
    }

    fun release() = synchronized(lock) {
        released = true
        paused = false
        generation.incrementAndGet()
        trackGen.incrementAndGet()
        track?.let { runCatching { it.pause(); it.flush(); it.release() } }
        track = null
    }

    private fun build(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val usage = if (callAudio()) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, sampleRate)) // ~0.5 s, as Live's track
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.setVolume(AudioTrack.getMaxVolume())
        bufferFrames = runCatching { t.bufferSizeInFrames }.getOrDefault(bufferFrames)
        // A short clip plays at once, even right after a start, a flush or an underrun ([ShortClip]).
        if (Build.VERSION.SDK_INT >= ShortClip.THRESHOLD_API) {
            ShortClip.startThreshold(Build.VERSION.SDK_INT)?.let { runCatching { t.setStartThresholdInFrames(it) } }
        }
        val rate = VoiceEngineSettings.clampSpeed(speed())
        if (rate != 1f) {
            // Time-stretched, pitch kept. A device that refuses plays at normal speed rather than not at all.
            runCatching { t.playbackParams = PlaybackParams().setSpeed(rate).setPitch(1f) }
        }
        t.play()
        framesWritten = 0
        return t
    }

    companion object {
        private const val BYTES_PER_FRAME = 2
        private const val POLL_MS = 20L
        private const val DRAIN_TIMEOUT_MS = 4_000L
        private const val HEAD_MASK = 0xFFFF_FFFFL
        private const val MS_PER_S = 1_000L
    }
}
