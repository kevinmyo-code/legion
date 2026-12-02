package com.kevin.legion.backend

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Sprint 3a (#516): the phone talks only to the engine, and the compiler enforces it because the
 * Supabase client library is not in the build. This fails if anything under `app/` imports it
 * again (a dependency re-added to `build.gradle.kts` would otherwise go unnoticed until the egress
 * bill). Supabase stays as the engine's database; only the phone's direct client is gone.
 *
 * It scans source rather than the classpath because a re-added dependency that nothing imports is
 * harmless, and an import with no dependency does not compile; the import is the thing to catch.
 */
class NoSupabaseClientTest {
    // Split so this file's own text never matches the pattern it scans for.
    private val banned = Regex("^import io[.]github[.]jan" + "[.]supabase", RegexOption.MULTILINE)

    private fun appRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "src/main/java/com/kevin/legion").isDirectory) return dir
            val nested = File(dir, "app/src/main/java/com/kevin/legion")
            if (nested.isDirectory) return File(dir, "app")
            dir = dir.parentFile
        }
        fail("Could not locate the app source tree from ${System.getProperty("user.dir")}; " +
            "this test cannot silently pass.")
        error("unreachable")
    }

    @Test
    fun `no file under app imports the Supabase client`() {
        val root = appRoot()
        val sources = File(root, "src").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("found no sources to scan under $root", sources.size > 100)
        val offenders = sources.filter { banned.containsMatchIn(it.readText()) }.map { it.relativeTo(root).path }
        assertTrue("these files import the Supabase client again: $offenders", offenders.isEmpty())
    }
}
