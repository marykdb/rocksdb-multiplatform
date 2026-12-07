package maryk.rocksdb

import maryk.createFolder
import maryk.rocksdb.util.ReverseBytewiseComparator
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal const val STORAGE_RECOVERY_ROOT = "ROCKSDB_STORAGE_RECOVERY_ROOT"
internal const val STORAGE_RECOVERY_PHASE = "ROCKSDB_STORAGE_RECOVERY_PHASE"
internal const val STORAGE_RECOVERY_MODE = "ROCKSDB_STORAGE_RECOVERY_MODE"

private val upgradeFamilyName = byteArrayOf(-1, 0, 'a'.code.toByte())
private val recoveryFamilyName = "recovery".encodeToByteArray()
private val firstKey = byteArrayOf(0)
private val lastKey = byteArrayOf(-1)

internal fun runStorageRecoveryScenario(root: String, phase: String, mode: String?, awaitKill: () -> Unit) {
    loadRocksDBLibrary()
    when (phase) {
        "upgrade" -> checkReleasedDatabaseAndBackup(root)
        "write" -> writeBeforeProcessExit(root, CrashWriteMode.valueOf(requireNotNull(mode)), awaitKill)
        "reopen" -> checkAfterProcessExit(root, CrashWriteMode.valueOf(requireNotNull(mode)))
        else -> error("Unknown storage recovery phase $phase")
    }
    assertTrue(createFolder("$root/complete"), "Could not report completion for $phase")
}

private fun checkReleasedDatabaseAndBackup(root: String) {
    ReverseBytewiseComparator(null).use { reverse ->
        portableStringAppendOperator(",").use { merge ->
            ColumnFamilyOptions().use { defaults ->
                ColumnFamilyOptions().setComparator(reverse).setMergeOperator(merge).use { named ->
                    val descriptors = listOf(
                        ColumnFamilyDescriptor(defaultColumnFamily, defaults),
                        ColumnFamilyDescriptor(upgradeFamilyName, named),
                    )
                    DBOptions().use { options ->
                        withRecoveryDatabase(options, "$root/db", descriptors, readOnly = false, ::checkReleasedRows)
                        val restored = "$root/restored"
                        BackupEngineOptions("$root/backup").use { backupOptions ->
                            openBackupEngine(getDefaultEnv(), backupOptions).use { backup ->
                                val backupId = backup.getBackupInfo().single().backupId()
                                RestoreOptions(false).use { backup.restoreDbFromBackup(backupId, restored, restored, it) }
                            }
                        }
                        withRecoveryDatabase(options, restored, descriptors, readOnly = true, ::checkReleasedRows)
                    }
                }
            }
        }
    }
}

private fun checkReleasedRows(db: RocksDB, families: List<ColumnFamilyHandle>) {
    db.verifyChecksum()
    assertContentEquals(defaultColumnFamily, families[0].getName())
    assertContentEquals(upgradeFamilyName, families[1].getName())
    assertRows(db, families[0], listOf(firstKey to byteArrayOf(-1, 0), lastKey to byteArrayOf(1)))
    assertRows(db, families[1], listOf(lastKey to byteArrayOf(0, 1), firstKey to byteArrayOf(97, 0, 44, 98, -1)))
}

private enum class CrashWriteMode(val useWal: Boolean, val flush: Boolean) {
    SYNCHRONOUS_WAL(useWal = true, flush = false),
    UNFLUSHED_WITHOUT_WAL(useWal = false, flush = false),
    ATOMIC_FLUSH_WITHOUT_WAL(useWal = false, flush = true),
}

private fun writeBeforeProcessExit(root: String, mode: CrashWriteMode, awaitKill: () -> Unit) {
    withCrashDatabase(root, create = true) { db, families ->
        // Flush the baseline first. The target batch is too small to trigger a background flush.
        for (family in families) db.put(family, firstKey, byteArrayOf(10))
        FlushOptions().setWaitForFlush(true).use { db.flush(it, families) }

        WriteBatch().use { batch ->
            for ((index, family) in families.withIndex()) {
                batch.delete(family, firstKey)
                batch.put(family, lastKey, byteArrayOf(index.toByte(), -1))
            }
            WriteOptions().setSync(mode.useWal).setDisableWAL(!mode.useWal).use { db.write(it, batch) }
        }
        if (mode.flush) FlushOptions().setWaitForFlush(true).use { db.flush(it, families) }

        assertTrue(createFolder("$root/ready"), "Could not acknowledge the completed batch")
        awaitKill()
        error("Writer must be killed while its database is still open")
    }
}

private fun checkAfterProcessExit(root: String, mode: CrashWriteMode) {
    withCrashDatabase(root, create = false) { db, families ->
        db.verifyChecksum()
        for ((index, family) in families.withIndex()) {
            val expected = if (mode.useWal || mode.flush) lastKey to byteArrayOf(index.toByte(), -1)
            else firstKey to byteArrayOf(10)
            assertRows(db, family, listOf(expected))
        }
    }
}

private fun withCrashDatabase(root: String, create: Boolean, block: (RocksDB, List<ColumnFamilyHandle>) -> Unit) {
    DBOptions().setCreateIfMissing(create).setCreateMissingColumnFamilies(create).setAtomicFlush(true).use { options ->
        ColumnFamilyOptions().setWriteBufferSize(1L shl 20).use { columns ->
            val descriptors = listOf(defaultColumnFamily, recoveryFamilyName).map { ColumnFamilyDescriptor(it, columns) }
            withRecoveryDatabase(options, "$root/db", descriptors, readOnly = false, block)
        }
    }
}

private fun withRecoveryDatabase(
    options: DBOptions,
    path: String,
    descriptors: List<ColumnFamilyDescriptor>,
    readOnly: Boolean,
    block: (RocksDB, List<ColumnFamilyHandle>) -> Unit,
) {
    val families = mutableListOf<ColumnFamilyHandle>()
    val db = if (readOnly) openReadOnlyRocksDB(options, path, descriptors, families)
    else openRocksDB(options, path, descriptors, families)
    db.use {
        try {
            block(db, families)
        } finally {
            families.forEach { it.close() }
        }
    }
}

private fun assertRows(db: RocksDB, family: ColumnFamilyHandle, expected: List<Pair<ByteArray, ByteArray>>) {
    val name = family.getName().contentToString()
    db.newIterator(family).use { iterator ->
        iterator.seekToFirst()
        for ((key, value) in expected) {
            assertTrue(iterator.isValid(), "Missing key ${key.contentToString()} in column family $name")
            assertContentEquals(key, iterator.key(), "Scan order in column family $name")
            assertContentEquals(value, iterator.value(), "Iterator value in column family $name")
            assertContentEquals(value, db.get(family, key), "Point read in column family $name")
            iterator.next()
        }
        iterator.status()
        assertFalse(iterator.isValid(), "Unexpected additional data in column family $name")
    }
}
