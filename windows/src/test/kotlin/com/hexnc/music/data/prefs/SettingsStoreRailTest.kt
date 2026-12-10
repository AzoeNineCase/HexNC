package com.hexnc.music.data.prefs

import android.content.Context
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The side rail used to remember its shape inside composition, so a collapse was forgotten the
 * moment the shell was rebuilt. The store is the durable half of the fix: whatever the rail ends up
 * showing has to be readable again by a fresh store, which is what a relaunch does.
 */
class SettingsStoreRailTest {

    private fun tempDir(): File = Files.createTempDirectory("hexnc-settings-rail").toFile()

    @Test
    fun railStartsExpanded() {
        val dir = tempDir()
        try {
            assertTrue(SettingsStore(Context(dir)).current.railExpanded)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun collapsedRailIsRememberedByTheNextStore() {
        val dir = tempDir()
        try {
            SettingsStore(Context(dir)).setRailExpanded(false)
            assertFalse(SettingsStore(Context(dir)).current.railExpanded)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun expandingAgainIsRememberedToo() {
        val dir = tempDir()
        try {
            SettingsStore(Context(dir)).setRailExpanded(false)
            SettingsStore(Context(dir)).setRailExpanded(true)
            assertTrue(SettingsStore(Context(dir)).current.railExpanded)
        } finally {
            dir.deleteRecursively()
        }
    }
}