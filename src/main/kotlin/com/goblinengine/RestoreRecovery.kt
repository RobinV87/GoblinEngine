package com.goblinengine

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID

enum class RecoveryOutcome { NONE, ORIGINAL_RESTORED, ORIGINAL_UNCHANGED, ACTIVATED_DATA_RETAINED }

/** Process-interruption recovery, under the same exclusive offline access as restore. */
object RestoreRecovery {
    fun recover(destination: Path): RecoveryOutcome = RestoreJournal(destination.toAbsolutePath().normalize()).recover()
}

internal class RestoreJournal(private val target: Path) {
    private val parent = requireNotNull(target.parent)
    val path: Path = parent.resolve(".goblin-journal-" + Storage.sha256(target.fileName.toString().toByteArray(Charsets.UTF_8)))
    init {
        require(parent == parent.toRealPath())
        require(!Files.isSymbolicLink(target))
        require(!target.fileName.toString().startsWith(".goblin-"))
    }
    fun pending() = Files.exists(path, LinkOption.NOFOLLOW_LINKS)
    fun begin(old: Path?) {
        require(!pending())
        Storage.writeAtomic(path, ("v1\n" + (old?.fileName?.toString() ?: "none") + "\n").toByteArray(Charsets.UTF_8))
    }
    fun finish() { Files.delete(path) }
    fun recover(): RecoveryOutcome {
        if (!pending()) return RecoveryOutcome.NONE
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
        val lines = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use {
            Storage.readBounded(it, 256).toString(Charsets.UTF_8).split('\n')
        }
        require(lines.size == 3 && lines[0] == "v1" && lines[2].isEmpty()) { "Invalid recovery journal" }
        val name = lines[1]
        val old = if (name == "none") null else {
            require(name.startsWith(".goblin-recovery-"))
            val id = name.removePrefix(".goblin-recovery-")
            require(UUID.fromString(id).toString() == id)
            parent.resolve(name)
        }
        fun exists(p: Path): Boolean {
            if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return false
            require(Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) { "Unexpected recovery path" }
            return true
        }
        val live = exists(target)
        val saved = old != null && exists(old)
        val result = when {
            saved && !live -> {
                Files.move(requireNotNull(old), target, StandardCopyOption.ATOMIC_MOVE)
                RecoveryOutcome.ORIGINAL_RESTORED
            }
            saved && live -> RecoveryOutcome.ACTIVATED_DATA_RETAINED
            old != null && live -> RecoveryOutcome.ORIGINAL_UNCHANGED
            old == null && live -> RecoveryOutcome.ACTIVATED_DATA_RETAINED
            old == null -> RecoveryOutcome.ORIGINAL_UNCHANGED
            else -> throw IllegalStateException("Both original and live data missing; journal retained")
        }
        finish()
        return result
    }
}
