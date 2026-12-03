package com.goblinengine

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.core.StreamReadConstraints
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipInputStream

sealed interface BackupValidation {
    data class Valid(val manifest: BackupManifest) : BackupValidation
    data class Invalid(val reason: String) : BackupValidation
}

/** Read-only verification; does not extract files or authorize a later restore. */
object BackupValidator {
    private val factory = JsonFactory.builder()
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8).maxStringLength(2048).build())
        .build().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
    private val appPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,199}")
    private val segment = Regex("[A-Za-z0-9._-]+")
    private val hashPattern = Regex("[0-9a-f]{64}")

    fun validate(archive: Path, expectedAppId: String, supportedSchemas: IntRange,
                 limits: BackupLimits = BackupLimits()): BackupValidation {
        require(appPattern.matches(expectedAppId) && !supportedSchemas.isEmpty() && supportedSchemas.first > 0)
        return try {
            BackupValidation.Valid(inspect(archive, expectedAppId, supportedSchemas, limits))
        } catch (e: java.io.IOException) {
            BackupValidation.Invalid("Unreadable or malformed archive: " + (e.message ?: "I/O error"))
        } catch (e: IllegalArgumentException) {
            BackupValidation.Invalid(e.message ?: "Invalid archive")
        } catch (e: java.time.DateTimeException) {
            BackupValidation.Invalid("Invalid creation timestamp")
        }
    }

    private fun inspect(archive: Path, appId: String, schemas: IntRange, limits: BackupLimits): BackupManifest {
        val actual = linkedMapOf<String, BackupEntry>()
        val names = HashSet<String>()
        val parents = HashSet<String>()
        var manifest: BackupManifest? = null
        var total = 0L
        // ZipFile checks central directory existence; streaming pass bounds actual inflated bytes.
        // Compare both views to reject missing, duplicate or inconsistent entry metadata.
        java.util.zip.ZipFile(archive.toFile()).use { central ->
            require(central.size().toLong() <= limits.maxEntries.toLong() + 1)
            val index = central.entries().asSequence().toList()
            require(index.map { it.name }.toSet().size == index.size) { "Duplicate ZIP entry" }
            val byName = index.associateBy { it.name }
            val seen = HashSet<String>()
            ZipInputStream(Files.newInputStream(archive)).use { zip ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(!entry.isDirectory && seen.add(entry.name)) { "Duplicate or directory entry" }
                    val indexed = requireNotNull(byName[entry.name]) { "Entry missing from central directory" }
                    require(!indexed.isDirectory && indexed.method == entry.method)
                    if (entry.name == "manifest.json") {
                        val bytes = Storage.readBounded(zip, limits.maxManifestBytes)
                        val crc = CRC32().apply { update(bytes) }
                        require(indexed.size == bytes.size.toLong() && indexed.crc == crc.value)
                        manifest = parse(bytes, limits)
                    } else {
                        require(actual.size < limits.maxEntries)
                        checkPath(entry.name, names, parents)
                        val digest = MessageDigest.getInstance("SHA-256")
                        val crc = CRC32()
                        var size = 0L
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            require(n.toLong() <= limits.maxFileBytes - size && n.toLong() <= limits.maxTotalBytes - total) { "Inflated payload exceeds limit" }
                            digest.update(buffer, 0, n)
                            crc.update(buffer, 0, n)
                            size += n
                            total += n
                        }
                        require(indexed.size == size && indexed.crc == crc.value) { "ZIP metadata mismatch" }
                        actual[entry.name] = BackupEntry(entry.name, size, digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
                    }
                    zip.closeEntry()
                }
            }
            require(seen == byName.keys) { "ZIP entry mismatch" }
        }
        val declared = requireNotNull(manifest) { "Missing manifest" }
        require(declared.appId == appId) { "Backup belongs to another app" }
        require(declared.schemaVersion in schemas) { "Unsupported schema version" }
        require(declared.entries.associateBy { it.path } == actual) { "Payload missing, unexpected or checksum mismatch" }
        return declared
    }

    private fun checkPath(path: String, names: MutableSet<String>, parents: MutableSet<String>) {
        val parts = path.split('/')
        require(path.length <= 1024 && parts.size >= 2 && parts.first() == "data")
        require(parts.all { segment.matches(it) && it != "." && it != ".." }) { "Unsafe path" }
        val name = path.lowercase(Locale.ROOT)
        require(names.add(name) && name !in parents) { "Conflicting path" }
        for (i in 1 until parts.size) {
            val parent = parts.take(i).joinToString("/").lowercase(Locale.ROOT)
            require(parent !in names) { "Conflicting path" }
            parents.add(parent)
        }
    }

    private fun parse(bytes: ByteArray, limits: BackupLimits): BackupManifest = factory.createParser(bytes).use { p ->
        fun expect(token: JsonToken) { require(p.currentToken() == token) { "Invalid manifest structure" } }
        fun string(): String { expect(JsonToken.VALUE_STRING); return p.text }
        fun number(): Long { expect(JsonToken.VALUE_NUMBER_INT); return p.longValue }
        require(p.nextToken() == JsonToken.START_OBJECT)
        var version: Long? = null
        var app: String? = null
        var schema: Long? = null
        var created: Instant? = null
        var entries: List<BackupEntry>? = null
        while (p.nextToken() != JsonToken.END_OBJECT) {
            expect(JsonToken.FIELD_NAME)
            val field = p.currentName()
            p.nextToken()
            when (field) {
                "formatVersion" -> version = number()
                "appId" -> app = string()
                "schemaVersion" -> schema = number()
                "createdAt" -> created = Instant.parse(string())
                "entries" -> {
                    expect(JsonToken.START_ARRAY)
                    val list = mutableListOf<BackupEntry>()
                    val names = HashSet<String>()
                    val parents = HashSet<String>()
                    var total = 0L
                    while (p.nextToken() != JsonToken.END_ARRAY) {
                        expect(JsonToken.START_OBJECT)
                        require(list.size < limits.maxEntries)
                        var path: String? = null
                        var size: Long? = null
                        var hash: String? = null
                        while (p.nextToken() != JsonToken.END_OBJECT) {
                            expect(JsonToken.FIELD_NAME)
                            val key = p.currentName()
                            p.nextToken()
                            when (key) {
                                "path" -> path = string()
                                "size" -> size = number()
                                "sha256" -> hash = string()
                                else -> throw IllegalArgumentException("Unknown entry field")
                            }
                        }
                        val name = requireNotNull(path)
                        val length = requireNotNull(size)
                        val digest = requireNotNull(hash)
                        checkPath(name, names, parents)
                        require(length >= 0 && length <= limits.maxFileBytes && length <= limits.maxTotalBytes - total)
                        require(hashPattern.matches(digest))
                        total += length
                        list.add(BackupEntry(name, length, digest))
                    }
                    entries = list
                }
                else -> throw IllegalArgumentException("Unknown manifest field")
            }
        }
        require(p.nextToken() == null) { "Trailing manifest content" }
        require(version == 1L) { "Unsupported backup format" }
        val id = requireNotNull(app)
        val s = requireNotNull(schema)
        require(appPattern.matches(id) && s in 1L..Int.MAX_VALUE.toLong())
        val payload = requireNotNull(entries)
        require(payload.isNotEmpty())
        BackupManifest(id, s.toInt(), requireNotNull(created), payload)
    }
}
