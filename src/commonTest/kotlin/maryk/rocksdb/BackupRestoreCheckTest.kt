package maryk.rocksdb

import maryk.createFolder
import maryk.rocksdb.util.IntComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BackupRestoreCheckTest {
    init { loadRocksDBLibrary() }

    @Test
    fun verifiesAllExpectedFamiliesWithTheirComparator() {
        val backupPath = createTestDBFolder("backup-restore-check-repository")
        assertTrue(createFolder(backupPath))
        val familyName = byteArrayOf(65, 0, -4)
        IntComparator(null).use { comparator ->
            ColumnFamilyOptions().use { defaultOptions ->
                ColumnFamilyOptions().setComparator(comparator).use { familyOptions ->
                    val default = ColumnFamilyDescriptor("default".encodeToByteArray(), defaultOptions)
                    val family = ColumnFamilyDescriptor(familyName, familyOptions)
                    BackupEngineOptions(backupPath).use { options ->
                        openBackupEngine(getDefaultEnv(), options).use { backup ->
                            openRocksDB(createTestDBFolder("backup-restore-check-source")).use { db ->
                                db.createColumnFamily(family).use { handle ->
                                    db.put(byteArrayOf(1), byteArrayOf(2))
                                    db.put(handle, byteArrayOf(0, 0, 0, 1), byteArrayOf(3))
                                    db.put(handle, byteArrayOf(-1, -1, -1, -1), byteArrayOf(4))
                                    backup.createNewBackup(db, true)
                                }
                            }

                            // This path belongs to the source configuration, not the restored database.
                            familyOptions.configureCfPaths(
                                listOf(DatabasePath(createTestDBFolder("unused-source-sst-path"), 1L shl 20)),
                            )
                            val id = backup.getBackupInfo().single().backupId()
                            backup.verifyBackupRestore(id, listOf(family, default), temporaryParent = "build/test-database")

                            assertFailsWith<RocksDBException> {
                                backup.verifyBackupRestore(id, listOf(default), temporaryParent = "build/test-database")
                            }
                            ColumnFamilyOptions().use { wrongComparator ->
                                assertFailsWith<RocksDBException> {
                                    backup.verifyBackupRestore(
                                        id,
                                        listOf(default, ColumnFamilyDescriptor(familyName, wrongComparator)),
                                        temporaryParent = "build/test-database",
                                    )
                                }
                            }
                            assertFailsWith<RocksDBException> {
                                backup.verifyBackupRestore(id + 1, listOf(default), temporaryParent = "build/test-database")
                            }
                            assertEquals(id, backup.getBackupInfo().single().backupId())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun rejectsMissingDefaultAndDuplicateExpectedFamilies() {
        val backupPath = createTestDBFolder("backup-restore-check-invalid-schema")
        assertTrue(createFolder(backupPath))
        BackupEngineOptions(backupPath).use { options ->
            openBackupEngine(getDefaultEnv(), options).use { backup ->
                ColumnFamilyOptions().use { cf ->
                    val default = ColumnFamilyDescriptor("default".encodeToByteArray(), cf)
                    assertFailsWith<IllegalArgumentException> { backup.verifyBackupRestore(1, emptyList()) }
                    assertFailsWith<IllegalArgumentException> {
                        backup.verifyBackupRestore(1, listOf(default, ColumnFamilyDescriptor(default.getName().copyOf(), cf)))
                    }
                }
            }
        }
    }
}
