package com.goblinengine

import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

object Storage {
    fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        require(maxBytes >= 0)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            require(n <= maxBytes - out.size()) { "Input exceeds limit" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    // Only for app-private roots not concurrently modified by untrusted processes.
    fun assetPath(root: Path, relative: String): Path {
        require(relative.isNotBlank() && !relative.contains('\\') && !relative.contains(':'))
        val segments = relative.split('/')
        require(segments.all { it.isNotBlank() && it != "." && it != ".." })
        val base = root.toRealPath()
        var path = base
        for (segment in segments) {
            path = path.resolve(segment)
            require(!Files.isSymbolicLink(path)) { "Symbolic links are not allowed" }
        }
        require(path.startsWith(base))
        return path
    }

    // Fail rather than silently fall back to a non-atomic replacement.
    fun writeAtomic(target: Path, bytes: ByteArray) {
        val absolute = target.toAbsolutePath()
        val parent = absolute.parent
        val temp = Files.createTempFile(parent, ".goblin-", ".tmp")
        try {
            java.io.FileOutputStream(temp.toFile()).use { it.write(bytes); it.fd.sync() }
            Files.move(temp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
