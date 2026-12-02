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
    }

    @After
    fun drain() {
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
}
