package maryk.rocksdb

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransactionLogIteratorNativeTest {
    @Test
    fun eachWalPositionCanBeRetrievedOnce() {
        val path = createTestDBFolder("TransactionLogIteratorNativeTest_batch_retrieval")
        openRocksDB(path).use { db ->
            db.put(byteArrayOf(1), byteArrayOf(11))
            db.put(byteArrayOf(2), byteArrayOf(22))

            db.getUpdatesSince(0).use { iterator ->
                assertTrue(iterator.isValid())
                val first = iterator.getBatch()
                first.writeBatch().use { assertEquals(1, it.count()) }
                assertFailsWith<IllegalStateException> { iterator.getBatch() }

                iterator.next()
                assertTrue(iterator.isValid())
                val second = iterator.getBatch()
                second.writeBatch().use { assertEquals(1, it.count()) }
                assertEquals(first.sequenceNumber() + 1, second.sequenceNumber())
                assertFailsWith<IllegalStateException> { iterator.getBatch() }
            }
        }
    }

    @Test
    fun walAccessWaitsForTheDatabaseLifecycleLock() = runBlocking {
        val path = createTestDBFolder("TransactionLogIteratorNativeTest_lifecycle_lock")
        openRocksDB(path).use { db ->
            db.put(byteArrayOf(1), byteArrayOf(11))
            db.getUpdatesSince(0).use { iterator ->
                val started = CompletableDeferred<Unit>()
                val valid = CompletableDeferred<Boolean>()
                db.withLifecycleLock {
                    launch(Dispatchers.Default) {
                        started.complete(Unit)
                        valid.complete(iterator.isValid())
                    }
                    runBlocking {
                        withTimeout(5_000) { started.await() }
                        assertNull(withTimeoutOrNull(150) { valid.await() })
                    }
                }
                assertTrue(withTimeout(5_000) { valid.await() })
            }
        }
    }

    @Test
    fun databaseCloseInvalidatesTransactionLogIterator() {
        val dbPath = createTestDBFolder("TransactionLogIteratorNativeTest_owner")

        Options().setCreateIfMissing(true).use { options ->
            val db = openRocksDB(options, dbPath)
            db.put("key".encodeToByteArray(), "value".encodeToByteArray())

            val iterator = db.getUpdatesSince(0)
            db.close()

            assertFailsWith<IllegalStateException> { iterator.isValid() }
            assertFailsWith<IllegalStateException> { iterator.next() }
            assertFailsWith<IllegalStateException> { iterator.status() }
            assertFailsWith<IllegalStateException> { iterator.getBatch() }
            iterator.close()
        }
    }
}
