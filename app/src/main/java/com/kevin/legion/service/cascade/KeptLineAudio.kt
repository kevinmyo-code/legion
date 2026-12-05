package com.kevin.legion.service.cascade

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The scripted lines' audio ([ScriptedLines.KEEP]: the opening acknowledgements and the tool
 * filler), kept ON DISK as well as in memory (2026-11-15). Kept only for the process, the first
 * "Yes?" after every app start was a full TTS round trip (laptop ~0.75 s, cloud more) on the very
 * line whose job is to be instant; kept on disk it is instant from the second time ever.
 *
 * Both voices use it ([LaptopVoiceConnection], [GeminiTts]) through the `kept` map they already
 * took. The key is the voice's own: engine, model, voice, sample rate and the exact text, so a new
 * voice or a reworded line never plays old audio. Bounded by [maxFiles] and [maxBytes], the least
 * recently played file going first. A disk that cannot be read or written costs only the speed-up.
 *
 * Since 2026-11-21 (voice-local-clips, Kevin: "yes bundle"): the files live in app storage
 * (`filesDir`), not the cache, so Android never clears them under storage pressure (the laptop
 * voice's renders cannot ship in the APK: CC BY-NC). The old cache folder is moved over once
 * ([moveOnce]). Under a key with nothing in memory or on disk, the clip shipped in the APK under the
 * same key answers ([bundled], [BundledLines]: cloud-voice lines only); a render of his own wins.
 */
internal class KeptLineAudio(
    private val dir: () -> File?,
    private val maxFiles: Int = MAX_FILES,
    private val maxBytes: Long = MAX_BYTES,
    private val mem: MutableMap<String, ByteArray> = ConcurrentHashMap(),
    /** The APK's clip under [key], or null ([BundledLines.lookup]); never written to disk. */
    private val bundled: (String) -> ByteArray? = { null },
    private val now: () -> Long = System::currentTimeMillis,
) : MutableMap<String, ByteArray> by mem {

    /** When each key's file was last marked used, so a line read from memory is not evicted as unused. */
    private val usedAt = ConcurrentHashMap<String, Long>()

    override fun get(key: String): ByteArray? {
        val hit = mem[key]
        if (hit != null) {
            used(key)
            return hit
        }
        return (fromDisk(key) ?: bundled(key))?.also { mem[key] = it }
    }

    override fun put(key: String, value: ByteArray): ByteArray? {
        val before = mem.put(key, value)
        toDisk(key, value)
        return before
    }

    /**
     * A read from memory counts as use for eviction ([prune] goes oldest-modified first): the file's
     * time is moved to now, at most once per [USE_MARK_EVERY_MS] per key, since every probe of a line
     * ([GeminiTts.inHand], the warm-up's due check) reads through here.
     */
    private fun used(key: String) {
        val t = now()
        val last = usedAt[key]
        if (last != null && t - last in 0 until USE_MARK_EVERY_MS) return
        usedAt[key] = t
        runCatching { fileOf(key)?.takeIf { it.isFile }?.setLastModified(t) }
    }

    private fun fileOf(key: String): File? = dir()?.let { File(it, name(key)) }

    private fun fromDisk(key: String): ByteArray? = runCatching {
        val f = fileOf(key)?.takeIf { it.isFile } ?: return null
        f.setLastModified(now().also { usedAt[key] = it })
        f.readBytes().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun toDisk(key: String, value: ByteArray) {
        if (value.isEmpty() || value.size > maxBytes) return
        runCatching {
            val d = dir() ?: return
            d.mkdirs()
            val f = File(d, name(key))
            val tmp = File(d, f.name + ".tmp")
            tmp.writeBytes(value)
            usedAt[key] = now()
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
            prune(d)
        }
    }

    /** Oldest-played first, until both bounds hold. */
    private fun prune(d: File) {
        val files = d.listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) }?.sortedBy { it.lastModified() }
            ?: return
        var count = files.size
        var bytes = files.sumOf { it.length() }
        for (f in files) {
            if (count <= maxFiles && bytes <= maxBytes) break
            val len = f.length()
            if (f.delete()) {
                count--
                bytes -= len
            }
        }
    }

    companion object {
        /**
         * Every line one voice may keep is [ScriptedLines.KEEP] (about 170 lines on 12-05: acks, fillers,
         * ~80 tool lines, wait lines, closers, done lines, pickups) plus the second render of the 21
         * backchannels and wait lines ([Backchannel.TAKES]): about 190 files for one model in one voice.
         * The cap holds three such sets: his voice on Standard and on Lighter ([CloudTtsModel], kept
         * apart by model), and the fallback voice, so switching models evicts neither. Only lines
         * warmed or said ever land here; the APK's clips are not counted (they are never written here).
         * `KeptLineAudioTest` fails when the keep set outgrows it.
         */
        const val MAX_FILES = 600

        /** [MAX_FILES] lines at ~1.3 s a line of 24 kHz PCM16 (62.4 KB) is 37.4 MB; 40 MB holds them. */
        const val MAX_BYTES = 40L * 1024 * 1024

        /** A line used again within this long does not touch its file again ([used]). */
        const val USE_MARK_EVERY_MS = 60L * 60 * 1000
        private const val SUFFIX = ".pcm"
        private const val DIR_NAME = "scripted-tts"

        fun name(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(HASH_CHARS) + SUFFIX
        }

        private const val HASH_CHARS = 32

        @Volatile private var dir: File? = null

        /**
         * Where the process's kept lines live, set once at start ([CascadeWarmup.install]): app
         * storage, with the old cache folder's files moved in first. Also opens the APK's clips.
         */
        fun install(context: Context) {
            val app = context.applicationContext
            val store = File(app.filesDir, DIR_NAME)
            moveOnce(File(app.cacheDir, DIR_NAME), store)
            dir = store
            BundledLines.install(app)
        }

        /**
         * The kept lines in [from] (the old cache folder) moved into [to], once: a file already in
         * [to] is kept, [from] is deleted after. Nothing here can fail the start.
         */
        fun moveOnce(from: File, to: File) {
            if (!from.isDirectory) return
            runCatching {
                to.mkdirs()
                from.listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) }?.forEach { f ->
                    val target = File(to, f.name)
                    if (!target.exists() && !f.renameTo(target)) f.copyTo(target)
                }
            }
            runCatching { from.deleteRecursively() }
        }

        /** The process's one store, shared by both voices (their keys never collide: each names its engine). */
        val SHARED: MutableMap<String, ByteArray> = KeptLineAudio({ dir }, bundled = BundledLines::lookup)
    }
}
