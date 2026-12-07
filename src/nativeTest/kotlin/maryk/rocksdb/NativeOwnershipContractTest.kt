package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeOwnershipContractTest {
    @Test
    fun databaseIteratorCloseOrdersDistinguishCopiedAndBorrowedReadOptions() {
        for (resource in ReadResources.entries) {
            for (order in closeOrders) {
                val path = createTestDBFolder("native-ownership")
                val label = "$resource $order"
                openRocksDB(path).use { db ->
                    db.put(key, value)
                    ReadOptions().use { reads ->
                        if (resource == ReadResources.BOUND) {
                            Slice(byteArrayOf(2)).use { reads.setIterateUpperBound(it) }
                        }
                        db.newIterator(reads).use { iterator ->
                            val closed = mutableSetOf<Handle>()
                            assertIteratorValue(iterator, label)
                            for (next in order) {
                                val handle = when (next) {
                                    Handle.DATABASE -> db
                                    Handle.OPTIONS -> reads
                                    Handle.ITERATOR -> iterator
                                }
                                handle.close()
                                handle.close()
                                closed += next
                                val invalidated = Handle.DATABASE in closed || Handle.ITERATOR in closed ||
                                    (resource == ReadResources.BOUND && Handle.OPTIONS in closed)
                                if (invalidated) {
                                    assertFalse(iterator.isOwningHandle(), "$label after closing $next")
                                    assertFailsWith<IllegalStateException>("$label after closing $next") { iterator.seekToFirst() }
                                } else {
                                    assertIteratorValue(iterator, "$label after closing $next")
                                }
                                if (Handle.DATABASE !in closed) assertContentEquals(value, db[key], label)
                            }
                        }
                    }
                }
                openRocksDB(path).use { reopened -> assertContentEquals(value, reopened[key], label) }
            }
        }
    }

    @Test
    fun transactionDatabaseCloseInvalidatesNestedBorrowedBatchIterators() {
        val path = createTestDBFolder("native-transaction-ownership")
        Options().setCreateIfMissing(true).use { options ->
            TransactionDBOptions().use { transactionOptions ->
                openTransactionDB(options, transactionOptions, path).use { db ->
                    db.put(key, value)
                    WriteOptions().use { write ->
                        db.beginTransaction(write).use { transaction ->
                            transaction.put(key, byteArrayOf(3))
                            transaction.getWriteBatch().use { first ->
                                first.newIterator().use { closedWithFirst ->
                                    transaction.getWriteBatch().use { second ->
                                        second.newIterator().use { closedWithDatabase ->
                                            closedWithFirst.seekToFirst()
                                            closedWithDatabase.seekToFirst()
                                            assertTrue(closedWithFirst.isValid())
                                            assertTrue(closedWithDatabase.isValid())
                                            first.close()
                                            assertFailsWith<IllegalStateException> { closedWithFirst.seekToFirst() }
                                            assertEquals(1, second.count())
                                            assertTrue(closedWithDatabase.isValid())

                                            db.close()
                                            assertFailsWith<IllegalStateException> { transaction.getWriteBatch() }
                                            assertFailsWith<IllegalStateException> { second.count() }
                                            assertFailsWith<IllegalStateException> { closedWithDatabase.seekToFirst() }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // Closing the ownership tree must release the DB lock and discard the uncommitted write.
        openRocksDB(path).use { assertContentEquals(value, it[key]) }
    }

    @Test
    fun readOptionsCopyRetainsItsOwnTableFilterRegistration() {
        val path = createTestDBFolder("native-filter-ownership")
        openRocksDB(path).use { db ->
            db.put(key, value)
            FlushOptions().setWaitForFlush(true).use { db.flush(it) }
            var callbacks = 0
            val filter = object : AbstractTableFilter() {
                override fun filter(tableProperties: TableProperties): Boolean {
                    callbacks++
                    return false
                }
            }
            filter.use {
                ReadOptions().setTableFilter(filter).use { original ->
                    original.copyOptions().use { copy ->
                        db.newIterator(original).use { originalIterator ->
                            filter.close()
                            original.close()
                            assertFailsWith<IllegalStateException> { originalIterator.seekToFirst() }
                            val priorCallbacks = callbacks
                            db.newIterator(copy).use { copyIterator ->
                                copyIterator.seekToFirst()
                                copyIterator.status()
                                assertFalse(copyIterator.isValid())
                                assertTrue(callbacks > priorCallbacks)
                                copy.close()
                                assertFailsWith<IllegalStateException> { copyIterator.seekToFirst() }
                            }
                            assertContentEquals(value, db[key])
                        }
                    }
                }
            }
        }
    }

    private fun assertIteratorValue(iterator: RocksIterator, label: String) {
        iterator.seekToFirst()
        assertTrue(iterator.isValid(), label)
        assertContentEquals(key, iterator.key(), label)
        assertContentEquals(value, iterator.value(), label)
    }

    private enum class Handle { DATABASE, OPTIONS, ITERATOR }
    private enum class ReadResources { COPIED, BOUND }

    companion object {
        private val key = byteArrayOf(1)
        private val value = byteArrayOf(2)
        private val closeOrders = Handle.entries.flatMap { first ->
            val remaining = Handle.entries.filter { it != first }
            listOf(listOf(first) + remaining, listOf(first) + remaining.reversed())
        }
    }
}
