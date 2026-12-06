package maryk.rocksdb

import maryk.wrapByteBuffer
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TransactionWriteIsolationTest {
    private fun withDatabase(optimistic: Boolean = false, block: (RocksDB, ColumnFamilyHandle) -> Unit) {
        DBOptions().setCreateIfMissing(true).setCreateMissingColumnFamilies(true).use { options ->
            ColumnFamilyOptions().use { cfOptions ->
                val descriptors = listOf(
                    ColumnFamilyDescriptor(defaultColumnFamily, cfOptions),
                    ColumnFamilyDescriptor("other".encodeToByteArray(), cfOptions),
                )
                val handles = mutableListOf<ColumnFamilyHandle>()
                val path = createTestDBFolder("TransactionWriteIsolationTest")
                TransactionDBOptions().setDefaultLockTimeout(0).setTransactionLockTimeout(10_000).use { txOptions ->
                    val db = if (optimistic) openOptimisticTransactionDB(options, path, descriptors, handles)
                    else openTransactionDB(options, txOptions, path, descriptors, handles)
                    db.use {
                        try {
                            block(db, handles[1])
                        } finally {
                            handles.forEach { it.close() }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun singleDeleteOverloadsRespectLocksAndDeleteAfterRollback() = withDatabase { db, cf ->
        val transactionDb = db as TransactionDB
        WriteOptions().use { writeOptions ->
            ReadOptions().use { readOptions ->
                val operations: List<Pair<ColumnFamilyHandle?, (ByteArray) -> Unit>> = listOf(
                    null to { key -> db.singleDelete(key) },
                    null to { key -> db.singleDelete(writeOptions, key) },
                    cf to { key -> db.singleDelete(cf, key) },
                    cf to { key -> db.singleDelete(cf, writeOptions, key) },
                )
                operations.forEachIndexed { index, (family, delete) ->
                    val key = byteArrayOf(index.toByte(), 0, 127, -1)
                    val value = "value".encodeToByteArray()
                    if (family == null) db.put(key, value) else db.put(family, key, value)
                    transactionDb.beginTransaction(writeOptions).use { transaction ->
                        if (family == null) transaction.getForUpdate(readOptions, key, true)
                        else transaction.getForUpdate(readOptions, family, key, true)
                        val error = assertFailsWith<RocksDBException> { delete(key) }
                        assertEquals(StatusCode.TimedOut, error.getStatus()?.getCode())
                        assertEquals(StatusSubCode.LockTimeout, error.getStatus()?.getSubCode())
                        assertContentEquals(value, if (family == null) db.get(key) else db.get(family, key))
                        transaction.rollback()
                    }
                    delete(key)
                    assertNull(if (family == null) db.get(key) else db.get(family, key))
                }
            }
        }
    }

    @Test
    fun batchImportsAndReplayRejectDefaultAndNamedSingleDeletesBeforeAnyWrites() = withDatabase { db, cf ->
        val transactionDb = db as TransactionDB
        val key = byteArrayOf(1)
        val otherKey = byteArrayOf(2)
        val value = byteArrayOf(3)
        db.put(key, value)
        db.put(cf, key, value)
        WriteOptions().use { write ->
            ReadOptions().use { read ->
                transactionDb.beginTransaction(write).use { transaction ->
                    transaction.getForUpdate(read, key, true)
                    transaction.getForUpdate(read, cf, key, true)
                    for (family in listOf(null, cf)) {
                        WriteBatch().use { batch ->
                            batch.put(otherKey, value)
                            if (family == null) batch.singleDelete(key) else batch.singleDelete(family, key)
                            val handles = listOfNotNull(family)
                            val envelope = db.exportPortableWriteBatch(batch, handles)
                            assertFailsWith<IllegalArgumentException> {
                                db.importWriteBatch(batch.data(), handles.associateBy { it.getID() }).close()
                            }
                            assertFailsWith<IllegalArgumentException> {
                                db.importPortableWriteBatch(envelope, handles).close()
                            }
                            assertFailsWith<IllegalArgumentException> {
                                db.replayPortableWriteBatch(envelope, write, handles)
                            }
                            assertContentEquals(value, db[key])
                            assertContentEquals(value, db.get(cf, key))
                            assertNull(db[otherKey])
                        }
                    }
                    transaction.rollback()
                }
            }
            WriteBatch().use { batch ->
                batch.delete(key)
                batch.delete(cf, key)
                db.replayPortableWriteBatch(db.exportPortableWriteBatch(batch, listOf(cf)), write, listOf(cf))
            }
            assertNull(db[key])
            assertNull(db.get(cf, key))
        }
    }

    @Test
    fun indexedBatchRejectsDefaultAndNamedSingleDeletesBeforeAnyWrites() = withDatabase { db, cf ->
        val transactionDb = db as TransactionDB
        val key = byteArrayOf(1)
        val otherKey = byteArrayOf(2)
        val value = byteArrayOf(3)
        db.put(key, value)
        db.put(cf, key, value)
        WriteOptions().use { write ->
            ReadOptions().use { read ->
                transactionDb.beginTransaction(write).use { transaction ->
                    transaction.getForUpdate(read, key, true)
                    transaction.getForUpdate(read, cf, key, true)
                    for (family in listOf(null, cf)) {
                        WriteBatchWithIndex(true).use { batch ->
                            batch.put(otherKey, value)
                            if (family == null) batch.singleDelete(key) else batch.singleDelete(family, key)
                            assertFailsWith<IllegalArgumentException> { db.writeIndexedBatch(write, batch) }
                            assertEquals(2, batch.count())
                            assertContentEquals(value, db[key])
                            assertContentEquals(value, db.get(cf, key))
                            assertNull(db[otherKey])
                        }
                    }
                    transaction.getWriteBatch().use { batch ->
                        assertFailsWith<IllegalStateException> { db.writeIndexedBatch(write, batch) }
                    }
                    transaction.rollback()
                }
            }
        }
    }

    @Test
    fun getForUpdateHonorsSnapshotValidation() = withDatabase { db, cf ->
        val transactionDb = db as TransactionDB
        val key = "key".encodeToByteArray()
        val latest = "latest".encodeToByteArray()
        db.put(cf, key, "before".encodeToByteArray())
        WriteOptions().use { writes ->
            ReadOptions().use { reads ->
                TransactionOptions().setSetSnapshot(true).use { options ->
                    transactionDb.beginTransaction(writes, options).use { transaction ->
                        db.put(cf, key, latest)
                        val conflict = assertFailsWith<RocksDBException> {
                            transaction.getForUpdate(reads, cf, key, true, true)
                        }
                        assertEquals(StatusCode.Busy, conflict.getStatus()?.getCode())
                        val arrayConflict = assertFailsWith<RocksDBException> {
                            transaction.getForUpdate(reads, cf, key, ByteArray(latest.size), true)
                        }
                        assertEquals(StatusCode.Busy, arrayConflict.getStatus()?.getCode())
                        wrapByteBuffer(key) { keyBuffer ->
                            wrapByteBuffer(ByteArray(latest.size)) { valueBuffer ->
                                val bufferConflict = assertFailsWith<RocksDBException> {
                                    transaction.getForUpdate(reads, cf, keyBuffer, valueBuffer, true)
                                }
                                assertEquals(StatusCode.Busy, bufferConflict.getStatus()?.getCode())
                            }
                        }
                        assertContentEquals(latest, transaction.getForUpdate(reads, cf, key, true, false))
                    }
                }
            }
        }
    }

    @Test
    fun getSnapshotReturnsNullWhenInPlaceUpdatesDisableSnapshots() {
        val path = createTestDBFolder("in-place-snapshot")
        Options().setCreateIfMissing(true)
            .setAllowConcurrentMemtableWrite(false)
            .setInplaceUpdateSupport(true).use { options ->
                openRocksDB(options, path).use { db ->
                    assertNull(db.getSnapshot())
                }
            }
    }

    @Test
    fun failedTransactionOperationsPreserveBufferPositionsForRetry() = withDatabase { db, cf ->
        val transactionDb = db as TransactionDB
        val key = "key".encodeToByteArray()
        val value = "value".encodeToByteArray()
        db.put(cf, key, value)
        WriteOptions().use { writes ->
            ReadOptions().use { reads ->
                TransactionOptions().setLockTimeout(0).use { options ->
                    transactionDb.beginTransaction(writes).use { blocker ->
                        blocker.getForUpdate(reads, cf, key, true)
                        transactionDb.beginTransaction(writes, options).use { transaction ->
                            wrapByteBuffer(byteArrayOf(0) + key) { keyBuffer ->
                                keyBuffer[ByteArray(1)]
                                wrapByteBuffer(ByteArray(value.size)) { valueBuffer ->
                                    val conflict = assertFailsWith<RocksDBException> {
                                        transaction.getForUpdate(reads, cf, keyBuffer, valueBuffer, true)
                                    }
                                    assertEquals(StatusCode.TimedOut, conflict.getStatus()?.getCode())
                                    assertEquals(1, keyBuffer.position())
                                    assertEquals(0, valueBuffer.position())
                                    valueBuffer.put(0, 7)
                                    assertFailsWith<RocksDBException> {
                                        transaction.put(cf, keyBuffer, valueBuffer)
                                    }
                                    assertEquals(1, keyBuffer.position())
                                    assertEquals(0, valueBuffer.position())
                                    blocker.rollback()
                                    val status = transaction.getForUpdate(reads, cf, keyBuffer, valueBuffer, true)
                                    assertEquals(StatusCode.Ok, status.getStatus().getCode())
                                    assertContentEquals(value, valueBuffer.array())
                                    assertEquals(0, keyBuffer.remaining())
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun pessimisticRangeDeleteOverloadsAreRejected() = assertRangeDeletesRejected(false)

    @Test
    fun optimisticRangeDeleteOverloadsAreRejected() = assertRangeDeletesRejected(true)

    private fun assertRangeDeletesRejected(optimistic: Boolean) = withDatabase(optimistic) { db, cf ->
        val key = "key".encodeToByteArray()
        val value = "value".encodeToByteArray()
        val begin = "a".encodeToByteArray()
        val end = "z".encodeToByteArray()
        db.put(key, value)
        db.put(cf, key, value)
        WriteOptions().use { options ->
            val operations = listOf<() -> Unit>(
                { db.deleteRange(begin, end) },
                { db.deleteRange(options, begin, end) },
                { db.deleteRange(cf, begin, end) },
                { db.deleteRange(cf, options, begin, end) },
            )
            operations.forEach { operation ->
                val error = assertFailsWith<RocksDBException> { operation() }
                assertEquals(StatusCode.NotSupported, error.getStatus()?.getCode())
                assertContentEquals(value, db.get(key))
                assertContentEquals(value, db.get(cf, key))
            }
        }
    }

    @Test
    fun optimisticRangeDeleteBatchesAreRejectedAtomically() = withDatabase(true) { db, cf ->
        val key = "key".encodeToByteArray()
        val value = "value".encodeToByteArray()
        val added = "new".encodeToByteArray()
        db.put(key, value)
        db.put(cf, key, value)
        WriteOptions().use { options ->
            listOf<ColumnFamilyHandle?>(null, cf).forEach { family ->
                WriteBatch().use { batch ->
                    batch.put(added, value)
                    if (family == null) batch.deleteRange("a".encodeToByteArray(), "z".encodeToByteArray())
                    else batch.deleteRange(family, "a".encodeToByteArray(), "z".encodeToByteArray())
                    val error = assertFailsWith<RocksDBException> { db.write(options, batch) }
                    assertEquals(StatusCode.NotSupported, error.getStatus()?.getCode())
                    assertNull(db.get(added))
                    assertContentEquals(value, db.get(key))
                    assertContentEquals(value, db.get(cf, key))
                }
            }
        }
    }
}
