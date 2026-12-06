package maryk.rocksdb

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BackupRestoreCheckJvmTest {
    init { loadRocksDBLibrary() }

    @Test
    fun refusesToOpenARawBackupEngineWithoutWorkers() {
        val directory = createTempDirectory(prefix = "rocksdb-backup-without-workers-")
        try {
            org.rocksdb.BackupEngineOptions(directory.toString()).setMaxBackgroundOperations(0).use { options ->
                assertFailsWith<IllegalArgumentException> { openBackupEngine(getDefaultEnv(), options).close() }
            }
        } finally {
            deleteBackupRestoreDirectory(directory.toString())
        }
    }

    @Test
    fun temporaryRestoreRejectsPathsRocksJavaCannotAddressBeforeCreatingFiles() {
        val root = createTempDirectory(prefix = "rocksdb-backup-unicode-")
        try {
            val parent = Files.createDirectory(root.resolve("restore-\uD83C\uDF0D"))
            assertFailsWith<IllegalArgumentException> { createBackupRestoreDirectory(parent.toString()) }
            Files.list(parent).use { assertEquals(0L, it.count()) }
        } finally {
            deleteBackupRestoreDirectory(root.toString())
        }
    }

    @Test
    fun detectsCorruptSstAndRemovesTheTemporaryRestore() {
        val root = createTempDirectory(prefix = "rocksdb-backup-corruption-")
        try {
            val source = root.resolve("source").toString()
            val repository = Files.createDirectory(root.resolve("backup")).toString()
            val scratch = Files.createDirectory(root.resolve("scratch"))
            Options().setCreateIfMissing(true).setCompressionType(CompressionType.NO_COMPRESSION).use { options ->
                val sst = openRocksDB(options, source).use { db ->
                    db.put(byteArrayOf(1), ByteArray(16384) { 0x5a })
                    FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                    Paths.get(source, db.getLiveFilesMetaData().single().fileName().trimStart('/'))
                }
                BackupEngineOptions(repository).setShareTableFiles(false).use { backupOptions ->
                    openBackupEngine(getDefaultEnv(), backupOptions).use { backup ->
                        openReadOnlyRocksDB(options, source).use { db -> backup.createNewBackup(db) }
                        ColumnFamilyOptions().use { cf ->
                            val expected = listOf(ColumnFamilyDescriptor("default".encodeToByteArray(), cf))
                            val goodId = backup.getBackupInfo().single().backupId()
                            backup.verifyBackupRestore(goodId, expected, scratch.toString())
                            Files.list(scratch).use { assertEquals(0L, it.count()) }

                            RandomAccessFile(sst.toFile(), "rw").use { file ->
                                file.seek(128)
                                val old = file.readUnsignedByte()
                                assertEquals(0x5a, old)
                                file.seek(128)
                                file.write(old xor 1)
                            }
                            openReadOnlyRocksDB(options, source).use { db -> backup.createNewBackup(db) }
                            val corruptId = backup.getBackupInfo().maxOf { it.backupId() }
                            val unverified = root.resolve("unverified").toString()
                            RestoreOptions(false).use { restore ->
                                backup.restoreDbFromBackup(corruptId, unverified, unverified, restore)
                            }
                            val failure = assertFailsWith<RocksDBException> {
                                backup.verifyBackupRestore(corruptId, expected, scratch.toString())
                            }
                            assertTrue(failure.message.orEmpty().contains("checksum", ignoreCase = true), failure.message)
                            Files.list(scratch).use { assertEquals(0L, it.count()) }
                        }
                    }
                }
            }
        } finally {
            deleteBackupRestoreDirectory(root.toString())
        }
    }
}
