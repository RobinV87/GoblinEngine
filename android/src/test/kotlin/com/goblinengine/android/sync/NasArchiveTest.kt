package com.goblinengine.android.sync

import com.goblinengine.sync.ArchiveVault
import com.goblinengine.sync.SyncAdapter
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class NasArchiveTest {
    private val app = "goblinreader"
    private val id = "550e8400-e29b-41d4-a716-446655440010"
    private val name = NasNames.name(app, id)
    private val content = "private reading notes".toByteArray()

    private class MemoryTransport : NasTransport {
        val files = linkedMapOf<String, ByteArray>()
        override fun list() = files.map { NasFile(it.key, it.value.size.toLong(), 1) }
        override fun create(name: String, bytes: ByteArray) {
            require(!files.containsKey(name))
            files[name] = bytes.copyOf()
        }
        override fun read(name: String, expected: Long) =
            readNasBytes(files.getValue(name).inputStream(), expected)
    }

    private class Adapter(private val content: ByteArray) : SyncAdapter {
        var restored: ByteArray? = null
        override fun exportSnapshot() = content
        override fun mergeSnapshot(snapshot: ByteArray) { restored = snapshot }
    }

    @Test fun createOnlyVerifiedArchiveAndPreviewRecovery() {
        val transport = MemoryTransport()
        val store = NasArchiveStore(transport)
        val adapter = Adapter(content)
        transport.files[name] = byteArrayOf(1) // incomplete file counts toward cap
        assertEquals(1, store.candidateCount(app))
        assertTrue(store.list(app).isEmpty())
        val entry = ArchiveVault.backupStandardVerified(app, adapter, store)
        assertEquals(2, store.candidateCount(app))
        assertEquals(listOf(entry), ArchiveVault.list(app, store))
        val preview = ArchiveVault.previewStandard(app, entry, adapter, store)
        assertNull(adapter.restored)
        ArchiveVault.recoverPreviewedStandard(app, entry, preview, adapter, store)
        assertArrayEquals(content, adapter.restored)
        assertThrows(IllegalArgumentException::class.java) {
            store.createStandard(app, entry.archiveId, ByteArray(entry.encryptedBytes.toInt()))
        }
        transport.files.getValue(entry.providerId)[32] = 0
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveVault.previewStandard(app, entry, adapter, store)
        }
    }

    @Test fun destinationValidationAndSecretsAreRedacted() {
        val smb = NasDestination(NasProtocol.SMB, "nas.local", "backups/reader", "reader", "secret123")
        assertFalse(smb.toString().contains("secret123"))
        assertFalse(NasBackupState(smb).toString().contains("secret123"))
        assertThrows(IllegalArgumentException::class.java) { smb.copy(directory = "share/../other") }
        assertThrows(IllegalArgumentException::class.java) { smb.copy(endpoint = "nas.local/path") }
        assertThrows(IllegalArgumentException::class.java) { smb.copy(directory = "share/dir\\other") }
        for (invalid in listOf("http://nas.local/backup/", "https://u:p@nas.local/backup/",
            "https://nas.local/backup", "https://nas.local/backup/?secret=x", "https://nas.local/a%2Fb/")) {
            assertThrows(IllegalArgumentException::class.java) {
                NasDestination(NasProtocol.WEBDAV, invalid, "", "reader", "secret123")
            }
        }
        val state = NasBackupState(smb, enabled = true, archiveLimit = 30)
        assertTrue(state.due(1000))
        assertFalse(state.copy(enabled = false).due(1000))
        assertFalse(state.belowCap(30))
        assertTrue(state.belowCap(29))
    }

    private fun response(href: String, props: String, status: String = "200 OK") =
        "<d:response><d:href>$href</d:href><d:propstat><d:prop>$props</d:prop>" +
            "<d:status>HTTP/1.1 $status</d:status></d:propstat></d:response>"
    private fun xml(vararg responses: String) =
        ("<d:multistatus xmlns:d=\"DAV:\">" + responses.joinToString("") + "</d:multistatus>").toByteArray()

    @Test fun webDavListingAcceptsOnlyDirectSameOriginFilesAndSuccessfulProperties() {
        val root = NasDestination.webDavRoot("https://nas.local/backup/")
        val folder = response("/backup/", "<d:resourcetype><d:collection/></d:resourcetype>")
        val props = "<d:getcontentlength>100</d:getcontentlength><d:getlastmodified>Fri, 25 Dec 2026 10:00:00 GMT</d:getlastmodified>"
        val files = DavListing.parse(root, xml(folder,
            response("/backup/$name", props),
            response("https://evil.local/backup/$name", props),
            response("/other/$name", props),
            response("/backup/deeper/$name", props),
            response("/backup/a%2Fb", props),
            response("/backup/denied", props, "403 Forbidden"),
            response("/backup/subdir/", "<d:resourcetype><d:collection/></d:resourcetype>")))
        assertEquals(listOf(name), files.map { it.name })
        assertEquals(100L, files.single().size)
        assertTrue(files.single().modified > 0)
        assertThrows(IllegalArgumentException::class.java) { DavListing.parse(root, xml(response("/backup/$name", props))) }
        assertThrows(IllegalArgumentException::class.java) {
            DavListing.parse(root, ("<!DOCTYPE x [<!ENTITY x SYSTEM 'file:///etc/passwd'>]>" +
                String(xml(folder))).toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            DavListing.parse(root, xml(folder, response("/backup/$name", props), response("/backup/$name", props)))
        }
    }

    @Test fun nasReadRejectsTruncationAndUnexpectedExtraBytes() {
        assertThrows(IllegalArgumentException::class.java) { readNasBytes(ByteArray(40).inputStream(), 41) }
        assertThrows(IllegalArgumentException::class.java) { readNasBytes(ByteArray(41).inputStream(), 40) }
        assertArrayEquals(ByteArray(40), readNasBytes(ByteArray(40).inputStream(), 40))
    }

    /** CI creates a disposable Samba share. No connection to user infrastructure. */
    @Test fun signedSambaArchiveRoundTrip() {
        val host = System.getenv("NAS_TEST_HOST")
        assumeTrue(!host.isNullOrBlank())
        val transport = SmbNasTransport(NasDestination(NasProtocol.SMB, requireNotNull(host),
            "goblin-nas-fixture", "goblinci", "nas-ci-only"))
        val store = NasArchiveStore(transport)
        val adapter = Adapter(content)
        val entry = ArchiveVault.backupStandardVerified(app, adapter, store)
        assertTrue(ArchiveVault.list(app, store).contains(entry))
        assertThrows(Exception::class.java) { transport.create(entry.providerId, ByteArray(entry.encryptedBytes.toInt())) }
        val preview = ArchiveVault.previewStandard(app, entry, adapter, store)
        ArchiveVault.recoverPreviewedStandard(app, entry, preview, adapter, store)
        assertArrayEquals(content, adapter.restored)
    }
}
