package com.kevin.legion.sync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.PreMigrationBackup
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Puts a before-update copy ([PreMigrationBackup]) back as the live database (ticket 480).
 *
 * The everyday `fast` build is not debuggable, so `run-as` cannot reach the copy and a debug install is
 * a downgrade; a button on the Drive sync screen is the only way back. The install itself is
 * [DatabaseSnapshot.installDatabaseFile], the path the Drive and local-recovery restores use: it takes a
 * safety copy of the current database first (listed under "Recover locally"), closes Room under the
 * database lock before replacing files, and the caller restarts the app afterwards.
 *
 * What this adds: the copy is staged into the cache directory with its `-wal` folded in, and it is
 * refused in words if it cannot be read, fails SQLite's quick check, or holds a `user_version` newer
 * than [CarDatabase.SCHEMA_VERSION] (this build cannot open it). A restored older copy is migrated
 * again the next time the app opens it.
 */
object PreMigrationRestore {
    private const val TAG = "PreMigrationRestore"
    private val SIDECARS = listOf("", "-wal", "-shm", "-journal")
    private val OUTBOX_TABLES = listOf("sync_outbox", "book_sync_outbox")

    /** What staging found: a copy this build may install, or the reason it may not. */
    internal sealed interface Staged {
        data class Ready(val version: Int) : Staged
        data class Refused(val reason: String) : Staged
    }

    suspend fun restore(context: Context, backup: PreMigrationBackup.Backup): DatabaseSnapshot.RestoreResult =
        withContext(Dispatchers.IO) {
            val staged = File(context.cacheDir, "premig_restore_${backup.takenAtMs}.db")
            try {
                stage(backup.dir, staged)
                when (val check = inspect(staged, CarDatabase.SCHEMA_VERSION)) {
                    is Staged.Refused -> DatabaseSnapshot.RestoreResult.Refused(check.reason)
                    is Staged.Ready -> {
                        clearOutboxes(staged)
                        DatabaseSnapshot.fsync(staged)
                        DatabaseSnapshot.installDatabaseFile(context, staged)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // any failure must come back as words
                // Any failure, not only IOException: this runs in a launched coroutine on a screen, where an
                // escape is a crash with no words (#480 review).
                Log.e(TAG, "restore of ${backup.dir.name} failed", e)
                DatabaseSnapshot.RestoreResult.Failed(
                    "The restore could not finish: ${e.message ?: e.javaClass.simpleName}. " +
                        "If your data looks wrong, check \"Recover locally\" in Drive sync.",
                )
            } finally {
                clear(staged)
            }
        }

    /** Copies the main file and its sidecars out of the kept directory, so the kept copy is never opened. */
    private fun stage(dir: File, staged: File) {
        clear(staged)
        val main = dir.listFiles().orEmpty().firstOrNull { it.isFile && !it.name.contains('-') }
            ?: throw java.io.FileNotFoundException("the kept copy has no database file")
        for (suffix in SIDECARS) {
            val source = File(main.path + suffix)
            if (source.exists()) source.copyTo(File(staged.path + suffix), overwrite = true)
        }
    }

    /**
     * Empties the staged copy's write queues. The outbox has no idempotency key and a drained row is
     * deleted, so a copy still holding a row that was queued at copy time and sent since would send it
     * again once restored (#480 review). Anything queued and unsent is lost with them; the confirm text
     * says so, and the current database, queue included, is kept under "Recover locally".
     */
    internal fun clearOutboxes(staged: File) {
        SQLiteDatabase.openDatabase(
            staged.path,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { db ->
            for (table in OUTBOX_TABLES) {
                val present = db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                    arrayOf(table),
                ).use { it.moveToFirst() }
                if (present) db.execSQL("DELETE FROM $table")
            }
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
    }

    private fun clear(staged: File) {
        for (suffix in SIDECARS) File(staged.path + suffix).delete()
    }

    /** Opens [staged] read-write only to fold in its WAL, then reads its version and checks it. */
    internal fun inspect(staged: File, runningVersion: Int): Staged {
        val opened = runCatching {
            SQLiteDatabase.openDatabase(
                staged.path,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ) { }.use { db ->
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                val ok = db.rawQuery("PRAGMA quick_check", null).use { it.moveToFirst() && it.getString(0) == "ok" }
                if (ok) db.version else null
            }
        }
        val version = opened.getOrNull()
        return when {
            version == null ->
                Staged.Refused("That copy cannot be read as a database, so it was not restored. Nothing was touched.")
            version < 1 ->
                Staged.Refused("That copy holds no database version, so it was not restored. Nothing was touched.")
            version > runningVersion ->
                Staged.Refused(
                    "That copy is database version $version, newer than the version $runningVersion this app " +
                        "opens. Update the app first. Nothing was touched.",
                )
            else -> Staged.Ready(version)
        }
    }
}
