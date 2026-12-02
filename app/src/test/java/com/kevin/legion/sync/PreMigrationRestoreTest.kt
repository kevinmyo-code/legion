package com.kevin.legion.sync

import android.database.sqlite.SQLiteDatabase
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.PreMigrationBackup
import com.kevin.legion.testutil.RoomTestReset
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Ticket 480: a before-update copy can be put back on the everyday build. Real Room database and real
 * files under Robolectric, as [DatabaseSnapshotRestoreTest] does for the other restores.
 */
@RunWith(RobolectricTestRunner::class)
class PreMigrationRestoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val liveDb get() = context.getDatabasePath(CarDatabase.DATABASE_FILE_NAME)

    @Before
    fun clearState() {
        RoomTestReset.resetCarDatabaseSingleton()
        PreMigrationBackup.rootDir(context).deleteRecursively()
        File(context.filesDir, "pre_restore_backups").deleteRecursively()
        File(liveDb.path + ".replaced-by-restore").delete()
        DatabaseSnapshot.installRenameOverride = null
        // The real restart ends the JVM; record the request instead.
        restarts = 0
        AppRestart.requester = { restarts++ }
    }

    private var restarts = 0

    @After
    fun drain() {
        AppRestart.requester = AppRestart.defaultRequester
        RoomTestReset.drainArchDiskIoPool()
    }

    /** A kept copy at [version] holding one `probe` row, in the layout [PreMigrationBackup] writes. */
    private fun keptCopy(version: Int, marker: String): PreMigrationBackup.Backup {
        val dir = File(PreMigrationBackup.rootDir(context), "1000_v${version}_to_v80").apply { mkdirs() }
        val file = File(dir, CarDatabase.DATABASE_FILE_NAME)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE probe (value TEXT NOT NULL)")
            db.execSQL("INSERT INTO probe (value) VALUES (?)", arrayOf(marker))
            db.version = version
        }
        return PreMigrationBackup.Backup(1000, version, 80, dir)
    }

    /** Adds a `sync_outbox` table with two queued rows to the kept copy, optionally refusing deletes. */
    private fun addOutbox(backup: PreMigrationBackup.Backup, blockDeletes: Boolean = false) {
        val file = File(backup.dir, CarDatabase.DATABASE_FILE_NAME)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("CREATE TABLE sync_outbox (id INTEGER PRIMARY KEY, payload TEXT NOT NULL)")
            db.execSQL("INSERT INTO sync_outbox (payload) VALUES ('a'), ('b')")
            if (blockDeletes) {
                db.execSQL(
                    "CREATE TRIGGER no_delete BEFORE DELETE ON sync_outbox BEGIN SELECT RAISE(ABORT, 'locked'); END",
                )
            }
        }
    }

    private fun count(file: File, table: String): Long =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getLong(0) }
        }

    private fun probe(file: File): String? =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT value FROM probe LIMIT 1", null).use { if (it.moveToFirst()) it.getString(0) else null }
        }

    @Test
    fun `an older copy replaces the live file, the current database is kept first, the copy stays`() = runBlocking {
        CarDatabase.getDatabase(context).categoryDao().allNames()
        val backup = keptCopy(version = 79, marker = "from-the-copy")

        val result = PreMigrationRestore.restore(context, backup)

        assertEquals(DatabaseSnapshot.RestoreResult.Ok, result)
        assertEquals("the app restart is requested once, right after the install", 1, restarts)
        assertEquals("from-the-copy", probe(liveDb))
        val safety = File(context.filesDir, "pre_restore_backups").listFiles().orEmpty()
        assertEquals("the database it replaced is kept for Recover locally", 1, safety.size)
        assertTrue("the kept copy is not consumed", File(backup.dir, CarDatabase.DATABASE_FILE_NAME).exists())
        assertFalse(File(context.cacheDir, "premig_restore_1000.db").exists())
    }

    @Test
    fun `a copy newer than this build is refused in words and nothing is touched`() = runBlocking {
        CarDatabase.getDatabase(context).categoryDao().allNames()
        val before = liveDb.length()
        val backup = keptCopy(version = CarDatabase.SCHEMA_VERSION + 1, marker = "too-new")

        val result = PreMigrationRestore.restore(context, backup)

        val refused = result as DatabaseSnapshot.RestoreResult.Refused
        assertTrue(refused.reason, refused.reason.contains("newer") && refused.reason.contains("Nothing was touched"))
        assertTrue(liveDb.exists() && liveDb.length() > 0 && before > 0)
        assertTrue(File(context.filesDir, "pre_restore_backups").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a copy that cannot be read is refused, never installed`() = runBlocking {
        CarDatabase.getDatabase(context).categoryDao().allNames()
        val dir = File(PreMigrationBackup.rootDir(context), "1000_vunknown_to_v80").apply { mkdirs() }
        File(dir, CarDatabase.DATABASE_FILE_NAME).writeText("this is not a database at all, just text")

        val result = PreMigrationRestore.restore(
            context,
            PreMigrationBackup.Backup(1000, null, 80, dir),
        )

        assertTrue(result is DatabaseSnapshot.RestoreResult.Refused)
        assertEquals("a refusal restarts nothing", 0, restarts)
        assertTrue(liveDb.exists())
    }

    @Test
    fun `a restore leaves no moved-aside original and no stale write-ahead log`() = runBlocking {
        CarDatabase.getDatabase(context).categoryDao().allNames()
        val backup = keptCopy(version = 79, marker = "x")

        PreMigrationRestore.restore(context, backup)

        assertFalse(File(liveDb.path + ".replaced-by-restore").exists())
        assertFalse(File(liveDb.path + "-wal").exists())
    }

    @Test
    fun `a live file Room cannot open keeps its uncheckpointed WAL data in the safety copy`() = runBlocking {
        // A live file Room refuses (a version above this build, as a broken migration leaves it) holding a
        // commit that exists only in its -wal: the connection stays open so nothing checkpoints it.
        liveDb.parentFile?.mkdirs()
        val live = SQLiteDatabase.openOrCreateDatabase(liveDb, null)
        try {
            live.enableWriteAheadLogging()
            live.execSQL("CREATE TABLE walprobe (value TEXT NOT NULL)")
            live.execSQL("INSERT INTO walprobe (value) VALUES ('only-in-the-wal')")
            live.version = CarDatabase.SCHEMA_VERSION + 50
            val backup = keptCopy(version = 79, marker = "from-the-copy")

            val result = PreMigrationRestore.restore(context, backup)

            assertEquals(DatabaseSnapshot.RestoreResult.Ok, result)
            val safety = File(context.filesDir, "pre_restore_backups").listFiles().orEmpty()
                .filter { it.name.endsWith(".db") }
            assertEquals(1, safety.size)
            val kept = SQLiteDatabase.openDatabase(safety.single().path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT value FROM walprobe", null).use { if (it.moveToFirst()) it.getString(0) else null }
            }
            assertEquals("the WAL-only commit is in the safety copy", "only-in-the-wal", kept)
            assertEquals("from-the-copy", probe(liveDb))
        } finally {
            runCatching { live.close() }
        }
    }

    @Test
    fun `a failure that is not an IOException comes back as Failed in words, not as a crash`() = runBlocking {
        CarDatabase.getDatabase(context).categoryDao().allNames()
        val backup = keptCopy(version = 79, marker = "x")
        addOutbox(backup, blockDeletes = true)

        val result = PreMigrationRestore.restore(context, backup)

        val failed = result as DatabaseSnapshot.RestoreResult.Failed
        assertTrue(failed.reason, failed.reason.contains("could not finish"))
        val safetyDir = File(context.filesDir, "pre_restore_backups")
        assertTrue("nothing was replaced", safetyDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `queued writes in the restored copy are cleared so already-sent ones are not sent again`() = runBlocking {
        CarDatabase.getDatabase(context).categoryDao().allNames()
        val backup = keptCopy(version = 79, marker = "kept")
        addOutbox(backup)

        val result = PreMigrationRestore.restore(context, backup)

        assertEquals(DatabaseSnapshot.RestoreResult.Ok, result)
        assertEquals("kept", probe(liveDb))
        assertEquals(0L, count(liveDb, "sync_outbox"))
        val keptFile = File(backup.dir, CarDatabase.DATABASE_FILE_NAME)
        assertEquals("the kept copy itself is untouched", 2L, count(keptFile, "sync_outbox"))
    }

    @Test
    fun `restoring the oldest safety copy does not prune it away before it is installed`() = runBlocking {
        CarDatabase.getDatabase(context).categoryDao().allNames()
        val dir = File(context.filesDir, "pre_restore_backups").apply { mkdirs() }
        for (i in 1..3) {
            val f = File(dir, "pre_restore_$i.db")
            SQLiteDatabase.openOrCreateDatabase(f, null).use { db ->
                db.execSQL("CREATE TABLE probe (value TEXT NOT NULL)")
                db.execSQL("INSERT INTO probe (value) VALUES (?)", arrayOf("copy-$i"))
            }
            f.setLastModified(1_000L * i)
        }
        val oldest = File(dir, "pre_restore_1.db")

        val result = DatabaseSnapshot.restoreFromLocal(
            context,
            DatabaseSnapshot.LocalRecovery(
                oldest, 1L, DatabaseSnapshot.LocalRecoveryKind.PRE_RESTORE_COPY, "test",
            ),
        )

        assertEquals(DatabaseSnapshot.RestoreResult.Ok, result)
        assertEquals("copy-1", probe(liveDb))
    }
}
