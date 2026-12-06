package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveFilesTest {
    init { loadRocksDBLibrary() }

    @Test
    fun liveFilesCapturesBothFamiliesOnlyAfterFlushing() {
        val path = createTestDBFolder("live-file-inventory")
        val (unflushed, flushed, expectedTables) = Options().setCreateIfMissing(true)
            .setDisableAutoCompactions(true).use { options ->
                openRocksDB(options, path).use { db ->
                    ColumnFamilyOptions().setDisableAutoCompactions(true).use { familyOptions ->
                        db.createColumnFamily(ColumnFamilyDescriptor("other".encodeToByteArray(), familyOptions)).use { family ->
                            db.put(byteArrayOf(1), byteArrayOf(2))
                            db.put(family, byteArrayOf(3), byteArrayOf(4))

                            val before = db.getLiveFiles(false)
                            val after = db.getLiveFiles()
                            val manifest = after.files.single { fileName(it).startsWith("MANIFEST-") }
                            assertTrue(after.manifestFileSize in 1..traceFileSize("$path/${fileName(manifest)}"))

                            val tableFiles = db.getLiveFilesMetaData().map { fileName(it.fileName()) }.toSet()
                            Triple(before, after, tableFiles)
                        }
                    }
                }
            }

        // Inspect both snapshots after the database and column family have closed.
        assertEquals(2, expectedTables.size)
        assertTrue(unflushed.files.none { it.endsWith(".sst") })
        assertTrue(unflushed.manifestFileSize > 0)
        assertEquals(expectedTables, flushed.files.filter { it.endsWith(".sst") }.map(::fileName).toSet())
        for (snapshot in listOf(unflushed, flushed)) {
            assertTrue(snapshot.files.any { fileName(it) == "CURRENT" })
            assertTrue(snapshot.files.any { fileName(it).startsWith("MANIFEST-") })
            assertTrue(snapshot.files.none { it.endsWith(".log") })
        }
    }

    private fun fileName(path: String): String = path.substringAfterLast('/').substringAfterLast('\\')
}
