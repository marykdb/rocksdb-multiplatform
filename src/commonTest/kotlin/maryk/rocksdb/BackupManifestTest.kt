package maryk.rocksdb

import maryk.createFolder
import maryk.rocksdb.util.IntComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupManifestTest {
    init { loadRocksDBLibrary() }

    private val defaultFamily = BackupColumnFamily("default".encodeToByteArray())
    private val defaultManifest = BackupManifest(listOf(defaultFamily))

    @Test
    fun persistsBinaryFamilyNamesAndOperatorIdentitiesAndRestores() = withRepository { options ->
        val name = byteArrayOf(65, 0, -4)
        val delimiter = ":é\n"
        val mergeIdentity = "append-v1$delimiter"
        val key = byteArrayOf(0, 0, 0, 1)
        IntComparator(null).use { comparator ->
            portableStringAppendOperator(delimiter).use { mergeOperator ->
                ColumnFamilyOptions().use { defaultOptions ->
                    ColumnFamilyOptions().setComparator(comparator).setMergeOperator(mergeOperator).use { familyOptions ->
                        val default = ColumnFamilyDescriptor(defaultFamily.name, defaultOptions)
                        val family = ColumnFamilyDescriptor(name, familyOptions)
                        val manifestFamily = BackupColumnFamily(name, comparator.name(), mergeIdentity)
                        val manifest = BackupManifest(listOf(manifestFamily, defaultFamily))
                        val id = openBackupEngine(getDefaultEnv(), options).use { backup ->
                            openRocksDB(createTestDBFolder("manifest-source")).use { db ->
                                db.createColumnFamily(family).use { handle ->
                                    db.put(handle, key, "first".encodeToByteArray())
                                    db.merge(handle, key, "second".encodeToByteArray())
                                    assertFailsWith<IllegalArgumentException> {
                                        backup.createNewBackupWithManifest(db, defaultManifest)
                                    }
                                    assertTrue(backup.getBackupInfo().isEmpty())
                                    backup.createNewBackupWithManifest(db, manifest)
                                    val id = backup.getBackupInfo().single().backupId()
                                    backup.createNewBackup(db, true)
                                    id
                                }
                            }
                        }
                        openBackupEngine(getDefaultEnv(), options).use { backup ->
                            val info = backup.getBackupInfo().first { it.backupId() == id }
                            assertEquals(manifest, info.backupManifest())
                            assertContentEquals(name, info.backupManifest()?.columnFamilies?.first()?.name)
                            val expected = BackupManifest(listOf(defaultFamily, manifestFamily))
                            backup.preflightBackupRestore(id, expected)
                            backup.verifyBackupRestore(id, expected, listOf(default, family), "build/test-database")
                            assertFailsWith<IllegalArgumentException> {
                                backup.verifyBackupRestore(id, expected, listOf(default), "build/test-database")
                            }

                            val restored = createTestDBFolder("manifest-restored")
                            RestoreOptions(false).use { restore ->
                                backup.restoreDbFromBackup(id, restored, restored, restore, expected)
                            }
                            DBOptions().use { dbOptions ->
                                val handles = mutableListOf<ColumnFamilyHandle>()
                                openReadOnlyRocksDB(dbOptions, restored, listOf(default, family), handles).use { db ->
                                    assertContentEquals("first${delimiter}second".encodeToByteArray(), db.get(handles[1], key))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun rejectsConfigurationMismatchesBeforeWritingToEitherRestoreDestination() = withRepository { options ->
        val otherFamily = BackupColumnFamily(byteArrayOf(-1, 0))
        val wrongDefault = BackupColumnFamily(defaultFamily.name, "wrong-comparator", "wrong-merge")
        val expected = BackupManifest(listOf(wrongDefault, otherFamily))
        openBackupEngine(getDefaultEnv(), options).use { backup ->
            openRocksDB(createTestDBFolder("manifest-mismatch-source")).use { db ->
                backup.createNewBackupWithManifest(db, defaultManifest)
            }
            val id = backup.getBackupInfo().single().backupId()
            val preserved = createTestDBFolder("manifest-preserve-destination")
            val key = byteArrayOf(1)
            val value = byteArrayOf(2)
            openRocksDB(preserved).use { it.put(key, value) }
            val closedRestoreOptions = RestoreOptions(false).apply { close() }
            assertFailsWith<IllegalStateException> {
                backup.restoreDbFromBackup(id, preserved, preserved, closedRestoreOptions, defaultManifest)
            }
            RestoreOptions(false).use { restore ->
                val failure = assertFailsWith<RocksDBException> {
                    backup.restoreDbFromBackup(id, preserved, preserved, restore, expected)
                }
                val message = failure.message.orEmpty()
                assertTrue("ff00" in message, message)
                assertTrue("wrong-comparator" in message, message)
                assertTrue("wrong-merge" in message, message)
            }
            openRocksDB(preserved).use { assertContentEquals(value, it.get(key)) }

            ColumnFamilyOptions().use { defaultOptions ->
                val descriptor = ColumnFamilyDescriptor(defaultFamily.name, defaultOptions)
                val wrongMerge = BackupManifest(listOf(BackupColumnFamily(defaultFamily.name, mergeOperatorName = "wrong-merge")))
                val absentParent = createTestDBFolder("manifest-absent-temp-parent")
                val failure = assertFailsWith<RocksDBException> {
                    backup.verifyBackupRestore(id, wrongMerge, listOf(descriptor), absentParent)
                }
                assertTrue("expected merge operator 'wrong-merge'" in failure.message.orEmpty(), failure.message)
            }
        }
    }

    @Test
    fun rejectsMissingMalformedAndUnsupportedMetadataForTheSelectedBackup() = withRepository { options ->
        val header = "maryk.rocksdb.backup-manifest/1"
        val name = defaultFamily.name.toHexString()
        val comparator = defaultFamily.comparatorName.encodeToByteArray().toHexString()
        val record = "$name:$comparator:"
        val metadata = listOf(
            "legacy application metadata" to "no recovery manifest",
            "maryk.rocksdb.backup-manifest/2\n$record" to "unsupported manifest version",
            "$header\n$name:zz:" to "malformed manifest",
            "$header\n$name:ff:" to "invalid UTF-8 identity",
            "$header\n$record\n$record" to "names must be unique",
            "$header\nff:$comparator:" to "must include the default column family",
        )
        openBackupEngine(getDefaultEnv(), options).use { backup ->
            openRocksDB(createTestDBFolder("manifest-invalid-source")).use { db ->
                for ((value, _) in metadata) backup.createNewBackupWithMetadata(db, value, false)
                backup.createNewBackupWithManifest(db, defaultManifest, flushBeforeBackup = false)
            }
            val backups = backup.getBackupInfo().sortedBy { it.backupId() }
            assertNull(backups.first().backupManifest())
            for ((info, entry) in backups.zip(metadata)) {
                val failure = assertFailsWith<RocksDBException> {
                    backup.preflightBackupRestore(info.backupId(), defaultManifest)
                }
                assertTrue(entry.second in failure.message.orEmpty(), failure.message)
            }
            val lastId = backups.last().backupId()
            backup.preflightBackupRestore(lastId, defaultManifest)
            assertFailsWith<RocksDBException> { backup.preflightBackupRestore(lastId + 1, defaultManifest) }
            assertFailsWith<IllegalArgumentException> { backup.preflightBackupRestore(0, defaultManifest) }
        }
    }

    @Test
    fun manifestsOwnTheirBinaryNamesAndRequireUniqueFamiliesIncludingDefault() {
        val name = byteArrayOf(-1, 0)
        val family = BackupColumnFamily(name)
        val families = mutableListOf(defaultFamily, family)
        val manifest = BackupManifest(families)
        name.fill(0)
        family.name.fill(0)
        families.clear()
        assertContentEquals(byteArrayOf(-1, 0), manifest.columnFamilies.last().name)
        assertFailsWith<IllegalArgumentException> { BackupManifest(listOf(family)) }
        assertFailsWith<IllegalArgumentException> { BackupManifest(listOf(defaultFamily, defaultFamily)) }
        assertFailsWith<IllegalArgumentException> { BackupColumnFamily(name, comparatorName = "") }
        assertFailsWith<IllegalArgumentException> { BackupColumnFamily(name, mergeOperatorName = "\u0000") }
    }

    private fun withRepository(block: (BackupEngineOptions) -> Unit) {
        val path = createTestDBFolder("manifest-backups")
        assertTrue(createFolder(path))
        BackupEngineOptions(path).use(block)
    }
}
