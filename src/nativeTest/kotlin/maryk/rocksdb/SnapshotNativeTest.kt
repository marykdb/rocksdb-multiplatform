package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SnapshotNativeTest {
    @Test
    fun snapshotReleaseCanRaceWithDatabaseClose() = runBlocking {
        val dbPath = createTestDBFolder("SnapshotNativeTest_concurrent_close")

        Options().setCreateIfMissing(true).use { options ->
            repeat(32) {
                val db = openOptimisticTransactionDB(options, dbPath)
                val snapshots = List(1_024) { requireNotNull(db.getSnapshot()) }
                val start = CompletableDeferred<Unit>()
                val release = launch(Dispatchers.Default) {
                    start.await()
                    snapshots.first().close()
                }

                start.complete(Unit)
                db.close()
                release.join()
            }
        }
    }

    @Test
    fun databaseCloseInvalidatesSnapshot() {
        val dbPath = createTestDBFolder("SnapshotNativeTest_owner")

        Options().setCreateIfMissing(true).use { options ->
            val db = openRocksDB(options, dbPath)
            val snapshot = requireNotNull(db.getSnapshot())

            db.close()

            assertFailsWith<IllegalStateException> {
                snapshot.getSequenceNumber()
            }
            snapshot.close()
        }
    }

    @Test
    fun anotherDatabaseCannotReleaseSnapshot() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("snapshot-owner")).use { owner ->
                openRocksDB(options, createTestDBFolder("snapshot-other")).use { other ->
                    requireNotNull(owner.getSnapshot()).use { snapshot ->
                        val sequence = snapshot.getSequenceNumber()
                        assertFailsWith<IllegalArgumentException> { other.releaseSnapshot(snapshot) }
                        assertEquals(sequence, snapshot.getSequenceNumber())
                        owner.releaseSnapshot(snapshot)
                    }
                }
            }
        }
    }

    @Test
    fun anotherDatabaseCannotReadWithForeignSnapshot() {
        val key = "key".encodeToByteArray()
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("snapshot-origin")).use { owner ->
                openRocksDB(options, createTestDBFolder("snapshot-read")).use { other ->
                    other.put(key, byteArrayOf(1))
                    requireNotNull(owner.getSnapshot()).use { snapshot ->
                        ReadOptions().setSnapshot(snapshot).use { reads ->
                            assertFailsWith<IllegalArgumentException> { other.get(reads, key) }
                            assertFailsWith<IllegalArgumentException> { other.newIterator(reads).close() }
                            WriteBatchWithIndex().use { batch ->
                                assertFailsWith<IllegalArgumentException> { batch.getFromBatchAndDB(other, reads, key) }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun iteratorCannotRefreshWithForeignSnapshot() {
        val key = "key".encodeToByteArray()
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("refresh-snapshot-origin")).use { owner ->
                openRocksDB(options, createTestDBFolder("refresh-snapshot-other")).use { other ->
                    other.put(key, byteArrayOf(1))
                    requireNotNull(owner.getSnapshot()).use { foreignSnapshot ->
                        other.newIterator().use { iterator ->
                            assertFailsWith<IllegalArgumentException> { iterator.refresh(foreignSnapshot) }
                            requireNotNull(other.getSnapshot()).use { snapshot ->
                                iterator.refresh(snapshot)
                                iterator.seek(key)
                                assertEquals(true, iterator.isValid())
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun transactionSnapshotWrapperCanBeClosed() {
        val dbPath = createTestDBFolder("SnapshotNativeTest_transaction_wrapper")

        Options().setCreateIfMissing(true).use { options ->
            TransactionDBOptions().use { transactionDbOptions ->
                openTransactionDB(options, transactionDbOptions, dbPath).use { db ->
                    WriteOptions().use { writeOptions ->
                        db.beginTransaction(writeOptions).use { transaction ->
                            transaction.setSnapshot()

                            val snapshot = requireNotNull(transaction.getSnapshot())
                            snapshot.close()
                        }
                    }
                }
            }
        }
    }
}
