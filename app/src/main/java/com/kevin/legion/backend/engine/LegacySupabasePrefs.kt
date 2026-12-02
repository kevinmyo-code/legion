package com.kevin.legion.backend.engine

import android.content.Context

/**
 * One-time cleanup of what the deleted Supabase client left on an upgraded phone (#516 review).
 *
 * The client wrote two preference files: `supabase_config` (project URL and anon key) and
 * `supabase_session` (`session_enc`, the KeyVault-encrypted user session, which holds a REFRESH
 * token). With the client gone nothing reads or rewrites them, so without this a phone that
 * upgraded keeps a live refresh token on disk for as long as it lives. The server-side token cannot
 * be revoked from here (the client that could is deleted); this removes the local copy.
 *
 * `engine_transport` is the retired per-aspect switch's file; it holds no secret, it is just dead.
 *
 * Idempotent and cheap (three file deletes), so it simply runs on every start rather than behind a
 * flag that could itself be lost. The same files are in the backup exclusion rules, in case a
 * restore from an older backup brings them back before the next start.
 */
object LegacySupabasePrefs {
    internal val FILES = listOf("supabase_config", "supabase_session", "engine_transport")

    fun purge(context: Context) {
        val app = context.applicationContext
        for (name in FILES) {
            // clear() first: if the file delete fails (a held lock, a read-only edge case) the keys
            // are still gone from disk.
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            app.deleteSharedPreferences(name)
        }
    }
}
