package maryk.rocksdb

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class MultiGetConsistencyNativeTest {
    @Test fun defaultFamilyReadsOneDatabaseState() = assertConsistent(false)
    @Test fun explicitFamilyReadsOneDatabaseState() = assertConsistent(true)

    @Test
    fun explicitFamilyListMustMatchEmptyKeyList() {
        openRocksDB(createTestDBFolder("empty-multi-get")).use { db ->
            db.getDefaultColumnFamily().use { family ->
                assertEquals(emptyList(), db.multiGetAsList(emptyList(), emptyList()))
                assertFailsWith<IllegalArgumentException> {
                    db.multiGetAsList(listOf(family), emptyList())
                }
            }
        }
    }

    @Test
    fun nativeMultiGetForUpdateExposesTheLockTimeoutStatus() {
        val path = createTestDBFolder("MultiGetConsistencyNativeTest_lock_status")
        val key = "locked".encodeToByteArray()
        Options().setCreateIfMissing(true).use { options ->
            TransactionDBOptions().setTransactionLockTimeout(0).use { transactionOptions ->
                openTransactionDB(options, transactionOptions, path).use { db ->
                    WriteOptions().use { writes ->
                        ReadOptions().use { reads ->
                            db.getDefaultColumnFamily().use { family ->
                                db.beginTransaction(writes).use { holder ->
                                    holder.put(key, byteArrayOf(1))
                                    db.beginTransaction(writes).use { waiter ->
                                        val defaultError = assertFailsWith<RocksDBException> {
                                            waiter.multiGetForUpdateAsList(reads, listOf(key))
                                        }
                                        assertEquals(StatusCode.TimedOut, defaultError.getStatus()?.getCode())
                                        val explicitError = assertFailsWith<RocksDBException> {
                                            waiter.multiGetForUpdateAsList(reads, listOf(family), listOf(key))
                                        }
                                        assertEquals(StatusCode.TimedOut, explicitError.getStatus()?.getCode())
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun assertConsistent(explicitFamily: Boolean) = runBlocking {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("MultiGetConsistencyNativeTest")).use { db ->
                db.getDefaultColumnFamily().use { cf ->
                    val keys = listOf("a".encodeToByteArray(), "b".encodeToByteArray())
                    val value = byteArrayOf(1)
                    db.put(cf, keys[0], value)
                    val start = CompletableDeferred<Unit>()
                    val writer = launch(Dispatchers.Default) {
                        WriteOptions().use { writeOptions ->
                            WriteBatch().use { batch ->
                                start.await()
                                var index = 0
                                while (true) {
                                    coroutineContext.ensureActive()
                                    batch.clear()
                                    batch.put(cf, keys[index % 2], value)
                                    batch.delete(cf, keys[(index + 1) % 2])
                                    db.write(writeOptions, batch)
                                    index++
                                }
                            }
                        }
                    }
                    start.complete(Unit)
                    try {
                        repeat(10_000) {
                            val values = if (explicitFamily) db.multiGetAsList(listOf(cf, cf), keys)
                            else db.multiGetAsList(keys)
                            // Every committed batch contains exactly one of these two keys.
                            assertFalse(values.all { it != null }, "MultiGet combined values from different database states")
                        }
                    } finally {
                        writer.cancelAndJoin()
                    }
                }
            }
        }
    }
}
