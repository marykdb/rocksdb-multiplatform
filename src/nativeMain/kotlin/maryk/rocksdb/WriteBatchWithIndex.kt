@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_comparator_t
import cnames.structs.rocksdb_writebatch_wi_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import maryk.asSizeT
import maryk.toByteArray
import maryk.usePointer
import maryk.usePointers
import maryk.wrapWithErrorThrower
import platform.posix.size_tVar
import rocksdb.rocksdb_free
import rocksdb.rocksdb_write_writebatch_wi
import rocksdb.rocksdb_writebatch_wi_create

actual fun RocksDB.writeIndexedBatch(writeOptions: WriteOptions, updates: WriteBatchWithIndex) = withLifecycleLock {
    checkIndexedBatchWrite(writeOptions, updates)
    wrapWithErrorThrower { error ->
        // The transaction DB view points to TransactionDB, preserving its virtual Write.
        rocksdb_write_writebatch_wi(native, writeOptions.native, updates.native, error)
    }
}

actual class WriteBatchWithIndex(
    internal val native: CPointer<rocksdb_writebatch_wi_t>,
    private var ownedComparator: AbstractComparator? = null,
    private val ownsNative: Boolean = true,
    private val freeBorrowedWrapper: Boolean = false,
    private val supportsBorrowedWriteBatch: Boolean = true,
    private var transactionOwner: Transaction? = null,
) : AbstractWriteBatch() {
    private val borrowedIterators = mutableSetOf<RocksIterator>()
    private val iteratorRegistryGuard = NativeLifecycleGuard()
    private val borrowedWBWIIterators = mutableSetOf<WBWIRocksIterator>()
    private val borrowedWriteBatches = mutableSetOf<WriteBatch>()
    private val retainedColumnFamilyComparators = mutableMapOf<CPointer<rocksdb_comparator_t>, AbstractComparator>()

    init {
        if (!ownsNative) {
            borrowHandle()
        }
        transactionOwner?.registerBorrowedWriteBatchWithIndex(this)
    }

    actual constructor() : this(false)

    actual constructor(overwriteKey: Boolean) : this(
        requireNotNull(rocksdb_writebatch_wi_create(0.asSizeT(), if (overwriteKey) 1.convert() else 0.convert())) {
            "Unable to allocate RocksDB write batch with index"
        }
    )

    actual constructor(fallbackIndexComparator: AbstractComparator, reservedBytes: Int, overwriteKey: Boolean) : this(
        createWithComparator(fallbackIndexComparator, reservedBytes, overwriteKey),
        fallbackIndexComparator,
    )

    actual fun newIterator(columnFamilyHandle: ColumnFamilyHandle): WBWIRocksIterator =
        columnFamilyHandle.withOwningDatabase(transactionOwner?.database) {
            checkOpenHandle()
            val iterator = rocksdb.rocksdb_writebatch_wi_create_iterator_cf(native, columnFamilyHandle.native)
            borrowWBWIIterator(WBWIRocksIterator(
                requireNotNull(iterator) {
                    "RocksDB returned null write-batch-with-index column-family iterator"
                },
                this,
            ))
        }

    actual fun newIterator(): WBWIRocksIterator {
        checkOpenHandle()
        val iterator = rocksdb.rocksdb_writebatch_wi_create_iterator(native)
        return borrowWBWIIterator(WBWIRocksIterator(
            requireNotNull(iterator) {
                "RocksDB returned null write-batch-with-index iterator"
            },
            this,
        ))
    }

    actual fun newIteratorWithBase(columnFamilyHandle: ColumnFamilyHandle, baseIterator: RocksIterator): RocksIterator =
        newIteratorWithBase(columnFamilyHandle, baseIterator, null)

    actual fun newIteratorWithBase(
        columnFamilyHandle: ColumnFamilyHandle,
        baseIterator: RocksIterator,
        readOptions: ReadOptions?
    ): RocksIterator = baseIterator.withDatabaseLifecycleLock {
        checkOpenHandle()
        columnFamilyHandle.checkOpenForDatabase(baseIterator.database)
        readOptions?.checkOpenForRead(baseIterator.database)
        check(baseIterator.isOwningHandle()) { "Base iterator is already closed or transferred." }
        val baseOwners = baseIterator.transferWrapperOwnershipToNativeAndDetachOwners()
        val iterator = if (readOptions == null) {
            rocksdb.rocksdb_writebatch_wi_create_iterator_with_base_cf(native, baseIterator.native, columnFamilyHandle.native)
        } else {
            rocksdb.rocksdb_writebatch_wi_create_iterator_with_base_cf_readopts(
                native, baseIterator.native, columnFamilyHandle.native, readOptions.native,
            )
        }
        borrowIterator(RocksIterator(
            requireNotNull(iterator) {
                "RocksDB returned null write-batch-with-index column-family iterator"
            },
            dbOwner = baseOwners.dbOwner,
            transactionOwner = baseOwners.transactionOwner,
            writeBatchWithIndexOwner = this,
            inheritedWriteBatchWithIndexOwners = baseOwners.writeBatchWithIndexOwners,
            readOptionsDependencies = readOptions?.let { baseOwners.readOptionsOwners + it } ?: baseOwners.readOptionsOwners,
            columnFamilyOwners = if (columnFamilyHandle.ownsNativeColumnFamily) {
                baseOwners.columnFamilyOwners + columnFamilyHandle
            } else {
                baseOwners.columnFamilyOwners
            },
        ))
    }

    actual fun newIteratorWithBase(baseIterator: RocksIterator): RocksIterator =
        newIteratorWithBase(baseIterator, null)

    actual fun newIteratorWithBase(baseIterator: RocksIterator, readOptions: ReadOptions?): RocksIterator =
        baseIterator.withDatabaseLifecycleLock {
            checkOpenHandle()
            check(baseIterator.isOwningHandle()) { "Base iterator is already closed or transferred." }
            val db = checkNotNull(baseIterator.database) { "Base iterator has no owning database." }
            // The default-family C factory omits the handle needed to resolve merge operands.
            // Closing this wrapper leaves the DB-owned default family handle alive.
            db.getDefaultColumnFamily().use { family ->
                newIteratorWithBase(family, baseIterator, readOptions)
            }
        }

    actual fun getFromBatch(columnFamilyHandle: ColumnFamilyHandle, options: DBOptions, key: ByteArray): ByteArray? {
        checkOpenHandle()
        columnFamilyHandle.checkOwningHandle()
        options.checkOwningHandle()
        var a: ByteArray? = null
        wrapWithErrorThrower { error ->
            memScoped {
                val length = alloc<size_tVar>()
                val value = key.usePointer { keyPointer ->
                    rocksdb.rocksdb_writebatch_wi_get_from_batch_cf(
                        native,
                        options.native,
                        columnFamilyHandle.native,
                        keyPointer,
                        key.size.asSizeT(),
                        length.ptr,
                        error
                    )
                }
                a = value?.let {
                    try {
                        it.toByteArray(length.value)
                    } finally {
                        rocksdb_free(it)
                    }
                }
            }
        }
        return a
    }

    actual fun getFromBatch(options: DBOptions, key: ByteArray): ByteArray? {
        checkOpenHandle()
        options.checkOwningHandle()
        var a: ByteArray? = null
        memScoped {
            wrapWithErrorThrower { error ->
                val length = alloc<size_tVar>()
                val value = key.usePointer { keyPointer ->
                    rocksdb.rocksdb_writebatch_wi_get_from_batch(
                        native,
                        options.native,
                        keyPointer,
                        key.size.asSizeT(),
                        length.ptr,
                        error
                    )
                }
                a = value?.let {
                    try {
                        it.toByteArray(length.value)
                    } finally {
                        rocksdb_free(it)
                    }
                }
            }
        }
        return a
    }

    actual fun getFromBatchAndDB(
        db: RocksDB,
        columnFamilyHandle: ColumnFamilyHandle,
        options: ReadOptions,
        key: ByteArray
    ): ByteArray? {
        checkOpenHandle()
        db.checkOpenForRead(options)
        db.checkOpenColumnFamily(columnFamilyHandle)
        return memScoped {
            var result: ByteArray? = null
            wrapWithErrorThrower { error ->
                val length = alloc<size_tVar>()
                val value = key.usePointer { keyPointer ->
                    rocksdb.rocksdb_writebatch_wi_get_from_batch_and_db_cf(
                        native,
                        db.native,
                        options.native,
                        columnFamilyHandle.native,
                        keyPointer,
                        key.size.asSizeT(),
                        length.ptr,
                        error,
                    )
                }
                result = value?.let {
                    try {
                        it.toByteArray(length.value)
                    } finally {
                        rocksdb_free(it)
                    }
                }
            }
            result
        }
    }

    actual fun getFromBatchAndDB(db: RocksDB, options: ReadOptions, key: ByteArray): ByteArray? {
        checkOpenHandle()
        db.checkOpenForRead(options)
        return memScoped {
            var result: ByteArray? = null
            wrapWithErrorThrower { error ->
                val length = alloc<size_tVar>()
                val value = key.usePointer { keyPointer ->
                    rocksdb.rocksdb_writebatch_wi_get_from_batch_and_db(
                        native,
                        db.native,
                        options.native,
                        keyPointer,
                        key.size.asSizeT(),
                        length.ptr,
                        error,
                    )
                }
                result = value?.let {
                    try {
                        it.toByteArray(length.value)
                    } finally {
                        rocksdb_free(it)
                    }
                }
            }
            result
        }
    }

    override fun close() {
        transactionOwner?.unregisterBorrowedWriteBatchWithIndex(this)
        transactionOwner = null
        if (ownsNative && tryClose()) {
            invalidateBorrowedWriteBatches()
            invalidateBorrowedIterators()
            invalidateBorrowedWBWIIterators()
            rocksdb.rocksdb_writebatch_wi_destroy(native)
            ownedComparator?.closeFromOptions()
            ownedComparator = null
            retainedColumnFamilyComparators.values.forEach { it.closeFromOptions() }
            retainedColumnFamilyComparators.clear()
            super.close()
        } else if (!ownsNative && tryCloseBorrowed()) {
            invalidateBorrowedWriteBatches()
            invalidateBorrowedIterators()
            invalidateBorrowedWBWIIterators()
            if (freeBorrowedWrapper) {
                rocksdb_free(native)
            }
            super.close()
        }
    }

    internal fun invalidateFromOwner() = close()

    internal fun invalidateIteratorsFromTransaction() {
        invalidateBorrowedIterators()
        invalidateBorrowedWBWIIterators()
    }

    internal fun registerBorrowedWriteBatch(batch: WriteBatch) { borrowedWriteBatches += batch }
    internal fun unregisterBorrowedWriteBatch(batch: WriteBatch) { borrowedWriteBatches -= batch }

    private fun invalidateBorrowedWriteBatches() {
        val batches = borrowedWriteBatches.toList()
        borrowedWriteBatches.clear()
        batches.forEach { it.invalidateFromOwner() }
    }

    internal fun unregisterBorrowedIterator(iterator: RocksIterator) {
        iteratorRegistryGuard.withLock { borrowedIterators.remove(iterator) }
    }

    internal fun registerBorrowedIterator(iterator: RocksIterator) {
        iteratorRegistryGuard.withLock { borrowedIterators.add(iterator) }
    }

    internal fun unregisterBorrowedWBWIIterator(iterator: WBWIRocksIterator) {
        borrowedWBWIIterators.remove(iterator)
    }

    private fun borrowIterator(iterator: RocksIterator): RocksIterator =
        iterator.also(::registerBorrowedIterator)

    private fun borrowWBWIIterator(iterator: WBWIRocksIterator): WBWIRocksIterator =
        iterator.also(borrowedWBWIIterators::add)

    private fun invalidateBorrowedIterators() {
        // Never hold the registry lock while acquiring an iterator's DB lock.
        val iterators = iteratorRegistryGuard.withLock {
            borrowedIterators.toList().also { borrowedIterators.clear() }
        }
        iterators.forEach { it.invalidateFromOwner() }
    }

    private fun invalidateBorrowedWBWIIterators() {
        if (borrowedWBWIIterators.isEmpty()) return
        val iterators = borrowedWBWIIterators.toList()
        borrowedWBWIIterators.clear()
        iterators.forEach { it.invalidateFromOwner() }
    }

    private fun withColumnFamilyWrite(columnFamily: ColumnFamilyHandle, write: () -> Unit) =
        columnFamily.withOwningDatabase(transactionOwner?.database) { db ->
            checkOpenHandle()
            // RocksDB keeps column-family comparator pointers in the index, including after clear().
            if (ownsNative) db?.retainComparatorsForBatch(retainedColumnFamilyComparators)
            write()
        }

    override fun singleDelete(key: ByteArray) {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_writebatch_wi_singledelete_checked(native, keyPointer, key.size.asSizeT(), error)
            }
        }
    }

    override fun singleDelete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) =
        withColumnFamilyWrite(columnFamilyHandle) {
            wrapWithErrorThrower { error ->
                key.usePointer { keyPointer ->
                    rocksdb.rocksdb_writebatch_wi_singledelete_cf_checked(
                        native,
                        columnFamilyHandle.native,
                        keyPointer,
                        key.size.asSizeT(),
                        error
                    )
                }
            }
        }

    override fun count(): Int {
        checkOpenHandle()
        return rocksdb.rocksdb_writebatch_wi_count(native)
    }

    override fun put(key: ByteArray, value: ByteArray) {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_writebatch_wi_put_checked(
                    native,
                    keyPointer,
                    key.size.asSizeT(),
                    valuePointer,
                    value.size.asSizeT(),
                    error
                )
            }
        }
    }

    override fun put(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray) =
        withColumnFamilyWrite(columnFamilyHandle) {
            wrapWithErrorThrower { error ->
                usePointers(key, value) { keyPointer, valuePointer ->
                    rocksdb.rocksdb_writebatch_wi_put_cf_checked(
                        native,
                        columnFamilyHandle.native,
                        keyPointer,
                        key.size.asSizeT(),
                        valuePointer,
                        value.size.asSizeT(),
                        error
                    )
                }
            }
        }

    override fun merge(key: ByteArray, value: ByteArray) {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_writebatch_wi_merge_checked(
                    native,
                    keyPointer,
                    key.size.asSizeT(),
                    valuePointer,
                    value.size.asSizeT(),
                    error
                )
            }
        }
    }

    override fun merge(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray) =
        withColumnFamilyWrite(columnFamilyHandle) {
            wrapWithErrorThrower { error ->
                usePointers(key, value) { keyPointer, valuePointer ->
                    rocksdb.rocksdb_writebatch_wi_merge_cf_checked(
                        native,
                        columnFamilyHandle.native,
                        keyPointer,
                        key.size.asSizeT(),
                        valuePointer,
                        value.size.asSizeT(),
                        error
                    )
                }
            }
        }

    override fun delete(key: ByteArray) {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_writebatch_wi_delete_checked(native, keyPointer, key.size.asSizeT(), error)
            }
        }
    }

    override fun delete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) =
        withColumnFamilyWrite(columnFamilyHandle) {
            wrapWithErrorThrower { error ->
                key.usePointer { keyPointer ->
                    rocksdb.rocksdb_writebatch_wi_delete_cf_checked(
                        native,
                        columnFamilyHandle.native,
                        keyPointer,
                        key.size.asSizeT(),
                        error
                    )
                }
            }
        }

    override fun deleteRange(beginKey: ByteArray, endKey: ByteArray) {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            usePointers(beginKey, endKey) { beginPointer, endPointer ->
                rocksdb.rocksdb_writebatch_wi_delete_range_checked(
                    native,
                    beginPointer,
                    beginKey.size.asSizeT(),
                    endPointer,
                    endKey.size.asSizeT(),
                    error,
                )
            }
        }
    }

    override fun deleteRange(columnFamilyHandle: ColumnFamilyHandle, beginKey: ByteArray, endKey: ByteArray) {
        checkOpenHandle()
        columnFamilyHandle.checkOwningHandle()
        wrapWithErrorThrower { error ->
            usePointers(beginKey, endKey) { beginPointer, endPointer ->
                rocksdb.rocksdb_writebatch_wi_delete_range_cf_checked(
                    native,
                    columnFamilyHandle.native,
                    beginPointer,
                    beginKey.size.asSizeT(),
                    endPointer,
                    endKey.size.asSizeT(),
                    error,
                )
            }
        }
    }

    override fun putLogData(blob: ByteArray) {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            blob.usePointer { blobPointer ->
                rocksdb.rocksdb_writebatch_wi_put_log_data_checked(native, blobPointer, blob.size.asSizeT(), error)
            }
        }
    }

    override fun clear() {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_writebatch_wi_clear(native)
        }
        invalidateBorrowedIterators()
        invalidateBorrowedWBWIIterators()
    }

    override fun setSavePoint() {
        checkOpenHandle()
        rocksdb.rocksdb_writebatch_wi_set_save_point(native)
    }

    override fun rollbackToSavePoint() {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_writebatch_wi_rollback_to_save_point(native, error)
        }
        invalidateBorrowedIterators()
        invalidateBorrowedWBWIIterators()
    }

    override fun popSavePoint() {
        checkOpenHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_writebatch_wi_pop_save_point(native, error)
        }
    }

    override fun setMaxBytes(maxBytes: Long) {
        checkOpenHandle()
        rocksdb.rocksdb_writebatch_wi_set_max_bytes(native, maxBytes.asSizeT())
    }

    override fun getWriteBatch(): WriteBatch {
        checkOpenHandle()
        check(supportsBorrowedWriteBatch) {
            "RocksDB transaction write-batch wrappers do not expose a safe borrowed underlying write batch."
        }
        return WriteBatch(
            requireNotNull(rocksdb.rocksdb_writebatch_wi_get_write_batch(native)) {
                "RocksDB returned null borrowed write batch"
            },
            ownsNative = false,
            indexOwner = this,
        )
    }

    companion object {
        private fun createWithComparator(
            fallbackIndexComparator: AbstractComparator,
            reservedBytes: Int,
            overwriteKey: Boolean,
        ): CPointer<rocksdb_writebatch_wi_t> {
            val comparatorNative = fallbackIndexComparator.transferOwnershipToOptions()
            try {
                return requireNotNull(
                    rocksdb.rocksdb_writebatch_wi_create_with_params(
                        comparatorNative,
                        reservedBytes.asSizeT(),
                        if (overwriteKey) 1.convert() else 0.convert(),
                        0.asSizeT(),
                        0.asSizeT()
                    )
                ) {
                    "Unable to allocate RocksDB write batch with index"
                }
            } catch (throwable: Throwable) {
                fallbackIndexComparator.closeFromOptions()
                throw throwable
            }
        }
    }
}
