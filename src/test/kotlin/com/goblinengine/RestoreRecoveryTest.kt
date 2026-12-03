package com.goblinengine

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class RestoreRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private fun live(): Path = folder.newFolder("live").toPath().toRealPath().also {
        Files.write(it.resolve("original"), byteArrayOf(42))
    }
    @Test fun interruptedBetweenMovesRestoresOriginal() {
        val target = live()
        val old = target.parent.resolve(".goblin-recovery-" + UUID.randomUUID())
        RestoreJournal(target).begin(old)
        Files.move(target, old)
        assertEquals(RecoveryOutcome.ORIGINAL_RESTORED, RestoreRecovery.recover(target))
        assertArrayEquals(byteArrayOf(42), Files.readAllBytes(target.resolve("original")))
        assertEquals(RecoveryOutcome.NONE, RestoreRecovery.recover(target))
    }
    @Test fun interruptedAfterActivationRetainsBoth() {
        val target = live()
        val old = target.parent.resolve(".goblin-recovery-" + UUID.randomUUID())
        RestoreJournal(target).begin(old)
        Files.move(target, old)
        Files.createDirectory(target)
        Files.write(target.resolve("new"), byteArrayOf(7))
        assertEquals(RecoveryOutcome.ACTIVATED_DATA_RETAINED, RestoreRecovery.recover(target))
        assertArrayEquals(byteArrayOf(42), Files.readAllBytes(old.resolve("original")))
        assertArrayEquals(byteArrayOf(7), Files.readAllBytes(target.resolve("new")))
    }
    @Test fun injectedActivationFailureRollsBack() {
        val target = live()
        val source = folder.newFile().toPath()
        Files.write(source, byteArrayOf(7))
        val archive = target.parent.resolve("backup.zip")
        BackupExporter.export("books",1,listOf(BackupSource("data/new",source)),archive)
        assertThrows(java.io.IOException::class.java) {
            BackupRestore.restoreInternal(archive,target,"books",1..1,BackupLimits(),{true}) {
                if (it == RestoreCheckpoint.ORIGINAL_MOVED) throw java.io.IOException("Injected failure")
            }
        }
        assertArrayEquals(byteArrayOf(42),Files.readAllBytes(target.resolve("original")))
        assertFalse(Files.exists(target.resolve("new")))
        assertEquals(RecoveryOutcome.NONE,RestoreRecovery.recover(target))
    }
    @Test fun beforeMoveLeavesOriginal() {
        val target = live()
        RestoreJournal(target).begin(target.parent.resolve(".goblin-recovery-" + UUID.randomUUID()))
        assertEquals(RecoveryOutcome.ORIGINAL_UNCHANGED,RestoreRecovery.recover(target))
        assertArrayEquals(byteArrayOf(42),Files.readAllBytes(target.resolve("original")))
    }
}
