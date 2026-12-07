package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransactionModelTest {
    @Test
    fun pessimisticTransactionsMatchTheModel() = runSequences(optimistic = false)

    @Test
    fun optimisticTransactionsMatchTheModel() = runSequences(optimistic = true)

    private fun runSequences(optimistic: Boolean) {
        loadRocksDBLibrary()
        for (seed in listOf(0, 41, 721, 104729)) {
            val trace = mutableListOf<String>()
            try {
                withDatabase(optimistic) { db, handles, begin ->
                    runSequence(seed, db, handles, begin, trace)
                }
            } catch (failure: Throwable) {
                throw AssertionError("optimistic=$optimistic seed=$seed\n${trace.joinToString("\n")}", failure)
            }
        }
    }

    private fun runSequence(
        seed: Int,
        db: RocksDB,
        handles: List<ColumnFamilyHandle>,
        begin: (WriteOptions) -> Transaction,
        trace: MutableList<String>,
    ) {
        val random = Random(seed)
        val model = List(handles.size) { mutableMapOf<Int, Int>() }
        val actions = List(6) { Action.entries.shuffled(random) }.flatten()
        ReadOptions().use { current ->
            WriteOptions().use { writes ->
                for ((step, action) in actions.withIndex()) {
                    val changes = handles.indices.flatMap { family ->
                        List(random.nextInt(1, 5)) {
                            val value = if (random.nextBoolean()) random.nextInt(65536) else null
                            Change(family, random.nextInt(keys.size), value)
                        }
                    }.shuffled(random)
                    val target = random.nextInt(handles.size)
                    trace += "$step $action targetFamily=$target $changes"
                    val previous = model.map { it.toMap() }
                    db.withSnapshot { snapshot ->
                        when (action) {
                            Action.COMMIT, Action.ROLLBACK -> {
                                begin(writes).use { transaction ->
                                    val pending = previous.map { it.toMutableMap() }
                                    for (change in changes) {
                                        change.applyTo(transaction, handles)
                                        change.applyTo(pending)
                                    }
                                    assertTransactionView(transaction, handles, current, pending)
                                    assertView(db, handles, current, previous)
                                    if (action == Action.COMMIT) transaction.commit() else transaction.rollback()
                                }
                                if (action == Action.COMMIT) changes.forEach { it.applyTo(model) }
                            }
                            Action.REPLAY -> {
                                WriteBatch().use { batch ->
                                    changes.forEach { it.applyTo(batch, handles) }
                                    val envelope = db.exportPortableWriteBatch(batch, handles)
                                    db.replayPortableWriteBatch(envelope, writes, handles)
                                }
                                changes.forEach { it.applyTo(model) }
                            }
                            Action.REJECT -> rejectMixedBatch(db, writes, handles, changes, target)
                            Action.CONFLICT -> {
                                val competing = Change(target, 0, (model[target][0] ?: 0) xor 0xffff)
                                trace += "   competing write $competing"
                                begin(writes).use { transaction ->
                                    val family = handles[target]
                                    transaction.getForUpdate(current, family, keys.first(), true)
                                    if (db is TransactionDB) {
                                        WriteBatch().use { batch ->
                                            changes.forEach { it.applyTo(batch, handles) }
                                            competing.applyTo(batch, handles)
                                            val failure = assertFailsWith<RocksDBException> { db.write(writes, batch) }
                                            assertEquals(StatusCode.TimedOut, failure.getStatus()?.getCode())
                                        }
                                    } else {
                                        changes.forEach { it.applyTo(transaction, handles) }
                                        db.put(family, keys.first(), bytes(requireNotNull(competing.value)))
                                        competing.applyTo(model)
                                        val failure = assertFailsWith<RocksDBException> { transaction.commit() }
                                        assertEquals(StatusCode.Busy, failure.getStatus()?.getCode())
                                    }
                                    transaction.rollback()
                                }
                            }
                        }
                        assertView(db, handles, current, model)
                        assertView(db, handles, snapshot, previous)
                    }
                }
            }
        }
    }

    private fun rejectMixedBatch(
        db: RocksDB,
        writes: WriteOptions,
        handles: List<ColumnFamilyHandle>,
        changes: List<Change>,
        family: Int,
    ) = WriteBatch().use { batch ->
        changes.forEach { it.applyTo(batch, handles) }
        // Put a key outside the model's domain so even a partial write of a no-op batch is visible in the scan.
        batch.put(handles[1 - family], byteArrayOf(42), bytes(0))
        if (db is TransactionDB) {
            batch.singleDelete(handles[family], keys.first())
            val envelope = db.exportPortableWriteBatch(batch, handles)
            assertFailsWith<IllegalArgumentException> { db.replayPortableWriteBatch(envelope, writes, handles) }
        } else {
            batch.deleteRange(handles[family], keys.first(), keys.last())
            val failure = assertFailsWith<RocksDBException> { db.write(writes, batch) }
            assertEquals(StatusCode.NotSupported, failure.getStatus()?.getCode())
        }
    }

    private fun assertTransactionView(
        transaction: Transaction,
        handles: List<ColumnFamilyHandle>,
        reads: ReadOptions,
        expected: List<Map<Int, Int>>,
    ) {
        for ((family, handle) in handles.withIndex()) {
            for ((index, key) in keys.withIndex()) {
                assertContentEquals(expected[family][index]?.let(::bytes), transaction.get(reads, handle, key))
            }
        }
    }

    private fun assertView(
        db: RocksDB,
        handles: List<ColumnFamilyHandle>,
        reads: ReadOptions,
        expected: List<Map<Int, Int>>,
    ) {
        for ((family, handle) in handles.withIndex()) {
            db.newIterator(handle, reads).use { iterator ->
                iterator.seekToFirst()
                for ((index, key) in keys.withIndex()) {
                    val value = expected[family][index]?.let(::bytes)
                    assertContentEquals(value, db.get(handle, reads, key), "Point read in family $family for key $index")
                    if (value != null) {
                        assertTrue(iterator.isValid(), "Missing row in family $family for key $index")
                        assertContentEquals(key, iterator.key(), "Scan key in family $family for key $index")
                        assertContentEquals(value, iterator.value(), "Scan value in family $family for key $index")
                        iterator.next()
                    }
                }
                iterator.status()
                assertFalse(iterator.isValid(), "Extra row in family $family")
            }
        }
    }

    private fun withDatabase(
        optimistic: Boolean,
        block: (RocksDB, List<ColumnFamilyHandle>, (WriteOptions) -> Transaction) -> Unit,
    ) {
        val path = createTestDBFolder("transaction-model")
        DBOptions().setCreateIfMissing(true).setCreateMissingColumnFamilies(true).use { options ->
            ColumnFamilyOptions().use { familyOptions ->
                val descriptors = listOf(defaultColumnFamily, byteArrayOf(-1, 0)).map {
                    ColumnFamilyDescriptor(it, familyOptions)
                }
                val handles = mutableListOf<ColumnFamilyHandle>()
                TransactionDBOptions().setDefaultLockTimeout(0).use { transactionOptions ->
                    val db = if (optimistic) openOptimisticTransactionDB(options, path, descriptors, handles)
                    else openTransactionDB(options, transactionOptions, path, descriptors, handles)
                    db.use {
                        try {
                            val begin: (WriteOptions) -> Transaction = when (db) {
                                is OptimisticTransactionDB -> db::beginTransaction
                                is TransactionDB -> db::beginTransaction
                                else -> error("Expected a transaction database")
                            }
                            block(db, handles, begin)
                        } finally {
                            handles.forEach { it.close() }
                        }
                    }
                }
            }
        }
    }

    private enum class Action { COMMIT, ROLLBACK, REPLAY, REJECT, CONFLICT }

    private data class Change(val family: Int, val key: Int, val value: Int?) {
        fun applyTo(model: List<MutableMap<Int, Int>>) {
            if (value == null) model[family].remove(key) else model[family][key] = value
        }

        fun applyTo(transaction: Transaction, handles: List<ColumnFamilyHandle>) {
            if (value == null) transaction.delete(handles[family], keys[key])
            else transaction.put(handles[family], keys[key], bytes(value))
        }

        fun applyTo(batch: WriteBatch, handles: List<ColumnFamilyHandle>) {
            if (value == null) batch.delete(handles[family], keys[key])
            else batch.put(handles[family], keys[key], bytes(value))
        }
    }

    companion object {
        private val keys = listOf(byteArrayOf(), byteArrayOf(0), byteArrayOf(0, -1), byteArrayOf(127), byteArrayOf(-1))
        private fun bytes(value: Int) = byteArrayOf(value.toByte(), 0, (value shr 8).toByte())
    }
}
