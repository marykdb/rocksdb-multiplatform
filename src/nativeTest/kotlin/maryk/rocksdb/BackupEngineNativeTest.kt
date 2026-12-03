package maryk.rocksdb

import maryk.createFolder
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackupEngineNativeTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun metadataReadsRocksJavaAndLegacyNativeEncodings() {
        val metadata = "prefix\u0000café😀-suffix"
        val rocksJavaBytes = "707265666978c080636166c3a9eda0bdedb8802d737566666978".hexToByteArray()
        assertContentEquals(rocksJavaBytes, metadata.encodeModifiedUtf8())
        assertEquals(metadata, rocksJavaBytes.decodeUtf8OrModifiedUtf8())
        assertEquals(metadata, metadata.encodeToByteArray().decodeUtf8OrModifiedUtf8())
    }

    @Test
    fun metadataThatOnlyFitsInStandardUtf8StillRoundTrips() {
        val dbPath = createTestDBFolder("large-backup-metadata-db")
        val backupPath = createTestDBFolder("large-backup-metadata-repository")
        createFolder(backupPath)
        // 720,000 bytes in standard UTF-8 and 1,080,000 bytes in JNI modified UTF-8.
        val metadata = "😀".repeat(180_000)
        openRocksDB(dbPath).use { db ->
            db.put(byteArrayOf(1), byteArrayOf(2))
            BackupEngineOptions(backupPath).use { options ->
                openBackupEngine(getDefaultEnv(), options).use { engine ->
                    engine.createNewBackupWithMetadata(db, metadata, true)
                    assertTrue(engine.getBackupInfo().single().appMetadata() == metadata)
                }
            }
        }
    }

    @Test
    fun backupInfoCopiesAndFreesMetadata() {
        val dbPath = createTestDBFolder("BackupEngineNativeTest_metadata_db")
        val backupPath = createTestDBFolder("BackupEngineNativeTest_metadata_backup")
        createFolder(backupPath)
        val metadata = "native\u0000backup-\u00e9-\uD83D\uDE00-metadata"

        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { db ->
                db.put("key".encodeToByteArray(), "value".encodeToByteArray())

                BackupEngineOptions(backupPath).use { backupOptions ->
                    openBackupEngine(options.getEnv(), backupOptions).use { backupEngine ->
                        backupEngine.createNewBackupWithMetadata(db, metadata, flushBeforeBackup = true)

                        assertTrue(backupEngine.getCorruptedBackups().isEmpty())
                        val backupInfo = backupEngine.getBackupInfo()
                        assertEquals(1, backupInfo.size)
                        assertEquals(metadata, backupInfo.single().appMetadata())
                    }
                }
            }
        }
    }
}
