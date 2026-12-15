package com.pillreminder.android

import com.pillreminder.android.config.AtomicFile
import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** AND-05 (atomic write with fsync) and AND-06 (corrupt config is backed up). */
class ConfigStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun atomicWriteReplacesWholeFileAndLeavesNoSideFiles() {
        val dir = tmp.newFolder()
        val f = File(dir, "x.json")
        AtomicFile.write(f, "first")
        AtomicFile.write(f, "second")
        assertEquals("second", AtomicFile.read(f))
        assertEquals(listOf("x.json"), dir.list()!!.toList())
    }

    @Test
    fun atomicReadIgnoresLeftoverFromInterruptedWrite() {
        val dir = tmp.newFolder()
        val f = File(dir, "x.json")
        AtomicFile.write(f, "good")
        File(dir, "x.json.new").writeText("half-writ")
        assertEquals("good", AtomicFile.read(f))
    }

    @Test
    fun atomicReadOfMissingFileIsNull() {
        assertNull(AtomicFile.read(File(tmp.newFolder(), "missing.json")))
    }

    @Test
    fun firstRunWritesDefaults() {
        val dir = tmp.newFolder()
        val c = ConfigStore.currentIn(dir)
        assertEquals(Config.androidFirstRun(), c)
        assertTrue(File(dir, ConfigStore.FILE_NAME).exists())
    }

    @Test
    fun corruptConfigIsBackedUpAndLeftInPlace() {
        val dir = tmp.newFolder()
        val f = File(dir, ConfigStore.FILE_NAME)
        f.writeText("{ \"pill_times\": [\"07:00\"")
        val c = ConfigStore.currentIn(dir, nowMs = 1234L)
        assertEquals(Config.androidFirstRun(), c)
        val backup = File(dir, "${ConfigStore.FILE_NAME}.corrupt-1234")
        assertEquals("{ \"pill_times\": [\"07:00\"", backup.readText())
        assertEquals(backup.readText(), f.readText())
        assertEquals(backup.name, ConfigStore.lastCorruptBackup)
        // A second read of the same file does not make another backup.
        ConfigStore.currentIn(dir, nowMs = 5678L)
        assertFalse(File(dir, "${ConfigStore.FILE_NAME}.corrupt-5678").exists())
    }

    @Test
    fun saveThenLoadRoundTrips() {
        val dir = tmp.newFolder()
        val c = Config(pillTimes = listOf("08:00", "20:00"))
        ConfigStore.saveIn(dir, c)
        assertEquals(c, ConfigStore.currentIn(dir))
        assertEquals(c, Config.fromJson(File(dir, ConfigStore.FILE_NAME).readText()))
    }
}
