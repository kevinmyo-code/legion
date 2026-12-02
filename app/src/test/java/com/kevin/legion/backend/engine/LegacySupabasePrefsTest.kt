package com.kevin.legion.backend.engine

import android.content.Context
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The deleted Supabase client's credential files must not survive an upgrade (#516 review). */
@RunWith(RobolectricTestRunner::class)
class LegacySupabasePrefsTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun seed(name: String, key: String) {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString(key, "x").commit()
    }

    private fun prefsFile(name: String) = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")

    @Test
    fun `purge removes the url, anon key and session token a Supabase build left`() {
        seed("supabase_config", "url")
        seed("supabase_config", "anon_key")
        seed("supabase_session", "session_enc")
        assertTrue(prefsFile("supabase_session").exists())

        LegacySupabasePrefs.purge(context)

        for (name in listOf("supabase_config", "supabase_session")) {
            assertTrue("$name keys gone", context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isEmpty())
            assertFalse("$name file gone", prefsFile(name).exists())
        }
    }

    @Test
    fun `purge is idempotent and leaves the engine's own prefs alone`() {
        val engine = context.getSharedPreferences("engine_config", Context.MODE_PRIVATE)
        engine.edit().putString("keep", "me").commit()

        LegacySupabasePrefs.purge(context)
        LegacySupabasePrefs.purge(context)

        assertTrue(engine.getString("keep", null) == "me")
    }

    @Test
    fun `the backup rules exclude the files in case something recreates them`() {
        val res = File("src/main/res/xml")
        for (rules in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val text = File(res, rules).readText()
            for (name in listOf("supabase_config.xml", "supabase_session.xml")) {
                assertTrue("$rules excludes $name", text.contains("path=\"$name\""))
            }
        }
    }
}
