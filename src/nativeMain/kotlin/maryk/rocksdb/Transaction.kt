@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_column_family_handle_t
import cnames.structs.rocksdb_snapshot_t
import cnames.structs.rocksdb_transaction_t
import cnames.structs.rocksdb_pinnableslice_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.Pinned
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pin
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import maryk.ByteBuffer
import maryk.asSizeT
import maryk.asUInt64
import maryk.sizeTToInt
import maryk.toByteArray
import maryk.toCheckedLong
import maryk.toUByte
import maryk.usePointer
import maryk.usePointers
import maryk.wrapWithNullErrorThrower
import maryk.wrapWithErrorThrower
import maryk.wrapWithMultiErrorThrower
import platform.posix.size_tVar
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference

private inline fun <T> CPointer<rocksdb_pinnableslice_t>.usePinnedSlice(block: (CPointer<rocksdb_pinnableslice_t>) -> T): T {
    try {
        return block(this)
    } finally {
        rocksdb.rocksdb_pinnableslice_destroy(this)
    }
}

private fun CPointer<rocksdb_pinnableslice_t>.toByteArray(): ByteArray = memScoped {
    val valueLength = alloc<size_tVar>()
    val value = rocksdb.rocksdb_pinnableslice_value(this@toByteArray, valueLength.ptr)
    if (valueLength.value == 0.asSizeT()) {
        ByteArray(0)
    } else {
        requireNotNull(value) {
            "RocksDB returned null pinned transaction value for ${valueLength.value} bytes."
        }.toByteArray(valueLength.value)
    }
}

private class SnapshotNotifierState(
    val transaction: Transaction,
    val notifier: AbstractTransactionNotifier?,
) {
    private val disposed = AtomicInt(0)
    private val ref = StableRef.create(this)

    fun asCPointer(): COpaquePointer {
        return ref.asCPointer()
    }

    fun disposeOnce() {
        if (disposed.compareAndSet(0, 1)) {
            ref.dispose()
        }
    }
}

private val snapshotCreatedCallback = staticCFunction<COpaquePointer?, CPointer<rocksdb_snapshot_t>?, Unit> { state, snapshotPtr ->
    var notifierState: SnapshotNotifierState? = null
    try {
        notifierState = state?.asStableRef<SnapshotNotifierState>()?.get()
            ?: return@staticCFunction
        notifierState.transaction.invalidateBorrowedSnapshots()
        // The C callback's rocksdb_snapshot_t lives on its stack. Obtain our
        // own heap wrapper instead of retaining that temporary address.
        val notifier = notifierState.notifier
        if (snapshotPtr != null && notifier != null) {
            notifierState.transaction.getSnapshotForNotification()?.let(notifier::snapshotCreated)
        }
    } catch (_: Throwable) {
    } finally {
        notifierState?.transaction?.clearPendingSnapshotNotifier(notifierState)
    }
}

private fun copyResultToBuffer(result: ByteArray, value: ByteBuffer): GetStatus {
    val copyLength = minOf(result.size, value.remaining())
    if (copyLength > 0) {
        value.put(result, 0, copyLength)
    }
    return GetStatus(Status(StatusCode.Ok, StatusSubCode.None, null), result.size)
}

private inline fun readIntoBuffer(
    key: ByteBuffer,
    value: ByteBuffer,
    notFoundMessage: String? = null,
    read: (ByteArray) -> ByteArray?,
): GetStatus {
    val result = read(key.copyRemainingBytes())
    val status = result?.let { copyResultToBuffer(it, value) }
        ?: GetStatus(Status(StatusCode.NotFound, StatusSubCode.None, notFoundMessage), 0)
    key.position = key.limit
    return status
}

private inline fun writeFromBuffers(
    key: ByteBuffer,
    value: ByteBuffer,
    write: (ByteArray, ByteArray) -> Unit,
) {
    write(key.copyRemainingBytes(), value.copyRemainingBytes())
    key.position = key.limit
    value.position = value.limit
}

private inline fun <T> usePinnedKeys(
    keys: List<ByteArray>,
    emptyKeyPointer: CPointer<ByteVar>,
    pointers: CPointer<CPointerVar<ByteVar>>,
    sizes: CPointer<size_tVar>,
    block: () -> T,
): T {
    val pinnedKeys = ArrayList<Pinned<ByteArray>>(keys.size)
    try {
        keys.forEachIndexed { index, bytes ->
            sizes[index] = bytes.size.asSizeT()
            if (bytes.isEmpty()) {
                pointers[index] = emptyKeyPointer
            } else {
                val pinned = bytes.pin()
                pinnedKeys += pinned
                pointers[index] = pinned.addressOf(0)
            }
        }
        return block()
    } finally {
        pinnedKeys.forEach { it.unpin() }
    }
}

internal interface TransactionOwner {
    fun registerBorrowedTransaction(transaction: Transaction)
    fun unregisterBorrowedTransaction(transaction: Transaction)
    fun closeBorrowedTransaction(transaction: Transaction)
    fun invalidateTransactionAliases(transaction: Transaction) {}
}

private const val MAX_TRANSACTION_NAME_BYTES = 512

internal class NativeTransactionName(value: String) {
    val preferred: ByteArray
    val legacy: ByteArray?

    init {
        val modified = value.encodeModifiedUtf8()
        val utf8 = value.encodeToByteArray()
        val alternate = utf8.takeIf {
            !it.contentEquals(modified) && it.decodeToString() == value
        }
        // Keep accepting names that previously fit the engine's limit in standard UTF-8.
        if (modified.size > MAX_TRANSACTION_NAME_BYTES && alternate != null) {
            preferred = alternate
            legacy = null
        } else {
            preferred = modified
            legacy = alternate
        }
    }
}

private class TransactionLifetime {
    var nameKey: String? = null
    val wrappers = mutableSetOf<Transaction>()
    val pendingSnapshotNotifier = AtomicReference<SnapshotNotifierState?>(null)
    val savedSnapshotNotifiers = mutableListOf<SnapshotNotifierState?>()
    val snapshotNotifierStates = mutableSetOf<SnapshotNotifierState>()
    val borrowedSnapshots = mutableSetOf<Snapshot>()
    val borrowedIterators = mutableSetOf<RocksIterator>()
    val borrowedWriteBatches = mutableSetOf<WriteBatch>()
    val borrowedIndexedBatches = mutableSetOf<WriteBatchWithIndex>()
    val borrowedWriteOptions = mutableSetOf<WriteOptions>()
}

actual class Transaction(
    internal val native: CPointer<rocksdb_transaction_t>,
    private val ownsNative: Boolean = true,
    private val freeBorrowedWrapper: Boolean = false,
): RocksObject() {
    private var owner: TransactionOwner? = null
    internal val database: RocksDB? get() = owner as? RocksDB
    private val defaultReadOptions = ReadOptions()
    private var lifetime = TransactionLifetime().also { it.wrappers += this }
    private val pendingSnapshotNotifier get() = lifetime.pendingSnapshotNotifier
    private val savedSnapshotNotifiers get() = lifetime.savedSnapshotNotifiers
    private val snapshotNotifierStates get() = lifetime.snapshotNotifierStates
    private val borrowedSnapshots get() = lifetime.borrowedSnapshots
    private val borrowedIterators get() = lifetime.borrowedIterators
    private val borrowedWriteBatches get() = lifetime.borrowedWriteBatches
    private val borrowedIndexedBatches get() = lifetime.borrowedIndexedBatches
    private val borrowedWriteOptions get() = lifetime.borrowedWriteOptions

    internal val ownsNativeTransaction: Boolean get() = ownsNative
    internal var nameKey: String?
        get() = lifetime.nameKey
        set(value) { lifetime.nameKey = value }

    internal fun sharesLifetimeWith(transaction: Transaction): Boolean = lifetime === transaction.lifetime

    internal fun shareLifetimeWith(transaction: Transaction) {
        lifetime.wrappers -= this
        lifetime = transaction.lifetime
        lifetime.wrappers += this
    }

    internal fun getSnapshotForNotification(): Snapshot? =
        lifetime.wrappers.firstOrNull { it.isOwningHandle() }?.getSnapshot()

    internal fun disposeSharedLifetime() {
        disposeAllSnapshotNotifiers()
        invalidateBorrowedSnapshots()
        invalidateBorrowedIterators()
        invalidateBorrowedNativeViews()
    }

    internal fun attachTo(owner: TransactionOwner): Transaction {
        checkOwningHandle()
        this.owner?.unregisterBorrowedTransaction(this)
        this.owner = owner
        owner.registerBorrowedTransaction(this)
        return this
    }

    private fun checkOpenForRead(readOptions: ReadOptions = defaultReadOptions) {
        checkOwningHandle()
        readOptions.checkOpenForRead(database)
    }

    private fun checkSnapshotForUpdate(readOptions: ReadOptions) {
        // RocksDB can replace the snapshot while locking the key, before it reads the value.
        val snapshot = readOptions.snapshot()
        require(pendingSnapshotNotifier.value == null || snapshot == null || snapshot !in borrowedSnapshots) {
            "Read options reference the transaction snapshot that will be replaced by this operation."
        }
    }

    private fun checkOpenColumnFamily(columnFamilyHandle: ColumnFamilyHandle) {
        columnFamilyHandle.checkOpenForDatabase(database)
    }

    override fun close() {
        val transactionOwner = owner
        if (transactionOwner != null) {
            transactionOwner.closeBorrowedTransaction(this)
        } else {
            closeLocked()
        }
    }

    internal fun closeFromOwner(owner: TransactionOwner) {
        closeLocked()
        if (this.owner === owner) {
            this.owner = null
            owner.unregisterBorrowedTransaction(this)
        }
    }

    private fun closeLocked() {
        if (ownsNative && tryClose()) {
            disposeSharedLifetime()
            lifetime.wrappers -= this
            rocksdb.rocksdb_transaction_destroy(native)
            defaultReadOptions.close()
            super.close()
        } else if (!ownsNative && tryClose()) {
            lifetime.wrappers -= this
            if (freeBorrowedWrapper) {
                rocksdb.rocksdb_transaction_destroy_wrapper(native)
            }
            defaultReadOptions.close()
            super.close()
        }
    }

    internal fun invalidateFromOwner() {
        closeLocked()
        owner = null
    }

    actual fun setSnapshot() {
        checkOwningHandle()
        disposePendingSnapshotNotifier()
        invalidateBorrowedSnapshots()
        rocksdb.rocksdb_transaction_set_snapshot(native)
    }

    actual fun setSnapshotOnNextOperation() = scheduleSnapshot(null)

    actual fun setSnapshotOnNextOperation(transactionNotifier: AbstractTransactionNotifier) =
        scheduleSnapshot(transactionNotifier)

    private fun scheduleSnapshot(transactionNotifier: AbstractTransactionNotifier?) {
        checkOwningHandle()
        disposePendingSnapshotNotifier()
        invalidateBorrowedSnapshots()
        val notifierState = SnapshotNotifierState(this, transactionNotifier)
        snapshotNotifierStates += notifierState
        pendingSnapshotNotifier.value = notifierState
        rocksdb.rocksdb_transaction_set_snapshot_on_next_operation(
            native,
            notifierState.asCPointer(),
            snapshotCreatedCallback
        )
    }

    internal fun clearPendingSnapshotNotifier(notifierState: Any) {
        val state = notifierState as? SnapshotNotifierState ?: return
        val _ = pendingSnapshotNotifier.compareAndSet(state, null)
        disposeUnusedSnapshotNotifier(state)
    }

    internal fun prepareForReuse(expectedOwner: TransactionOwner) {
        checkOwningHandle()
        check(ownsNative) { "A borrowed transaction wrapper cannot be reused" }
        require(owner === expectedOwner) { "A transaction can only be reused by its original database" }
        owner?.invalidateTransactionAliases(this)
        nameKey = null
        disposeAllSnapshotNotifiers()
        invalidateBorrowedSnapshots()
        invalidateBorrowedIterators()
        invalidateBorrowedNativeViews()
    }

    private fun disposePendingSnapshotNotifier() {
        while (true) {
            val notifierState = pendingSnapshotNotifier.value ?: return
            if (pendingSnapshotNotifier.compareAndSet(notifierState, null)) {
                disposeUnusedSnapshotNotifier(notifierState)
                return
            }
        }
    }

    private fun disposeUnusedSnapshotNotifier(state: SnapshotNotifierState) {
        if (pendingSnapshotNotifier.value !== state && state !in savedSnapshotNotifiers) {
            snapshotNotifierStates.remove(state)
            state.disposeOnce()
        }
    }

    private fun clearSavedSnapshotNotifiers() {
        savedSnapshotNotifiers.clear()
        snapshotNotifierStates.toList().forEach(::disposeUnusedSnapshotNotifier)
    }

    private fun disposeAllSnapshotNotifiers() {
        pendingSnapshotNotifier.value = null
        savedSnapshotNotifiers.clear()
        snapshotNotifierStates.forEach { it.disposeOnce() }
        snapshotNotifierStates.clear()
    }

    actual fun getSnapshot(): Snapshot? {
        checkOwningHandle()
        val snapshotPtr = rocksdb.rocksdb_transaction_get_snapshot(native)
        return snapshotPtr?.let {
            borrowSnapshot(it, freeWrapperOnClose = true)
        }
    }

    actual fun clearSnapshot() {
        checkOwningHandle()
        disposePendingSnapshotNotifier()
        invalidateBorrowedSnapshots()
        rocksdb.rocksdb_transaction_clear_snapshot(native)
    }

    internal fun unregisterBorrowedSnapshot(snapshot: Snapshot) {
        borrowedSnapshots.remove(snapshot)
    }

    internal fun borrowSnapshot(
        native: CPointer<rocksdb_snapshot_t>,
        freeWrapperOnClose: Boolean,
    ): Snapshot =
        Snapshot(native, transactionOwner = this, freeWrapperOnClose = freeWrapperOnClose)
            .also(borrowedSnapshots::add)

    internal fun invalidateBorrowedSnapshots() {
        if (borrowedSnapshots.isEmpty()) return
        val snapshots = borrowedSnapshots.toList()
        borrowedSnapshots.clear()
        snapshots.forEach { it.invalidateFromTransaction() }
    }

    internal fun unregisterBorrowedIterator(iterator: RocksIterator) {
        borrowedIterators.remove(iterator)
    }

    internal fun registerBorrowedIterator(iterator: RocksIterator) {
        borrowedIterators.add(iterator)
    }

    internal fun registerBorrowedWriteBatch(batch: WriteBatch) { borrowedWriteBatches += batch }
    internal fun unregisterBorrowedWriteBatch(batch: WriteBatch) { borrowedWriteBatches -= batch }
    internal fun registerBorrowedWriteBatchWithIndex(batch: WriteBatchWithIndex) { borrowedIndexedBatches += batch }
    internal fun unregisterBorrowedWriteBatchWithIndex(batch: WriteBatchWithIndex) { borrowedIndexedBatches -= batch }
    internal fun registerBorrowedWriteOptions(options: WriteOptions) { borrowedWriteOptions += options }
    internal fun unregisterBorrowedWriteOptions(options: WriteOptions) { borrowedWriteOptions -= options }

    private fun invalidateBorrowedNativeViews() {
        val batches = borrowedWriteBatches.toList()
        val indexed = borrowedIndexedBatches.toList()
        val options = borrowedWriteOptions.toList()
        borrowedWriteBatches.clear()
        borrowedIndexedBatches.clear()
        borrowedWriteOptions.clear()
        batches.forEach { it.invalidateFromOwner() }
        indexed.forEach { it.invalidateFromOwner() }
        options.forEach { it.invalidateFromOwner() }
    }

    private fun invalidateBorrowedIterators() {
        borrowedIndexedBatches.forEach { it.invalidateIteratorsFromTransaction() }
        if (borrowedIterators.isEmpty()) return
        val iterators = borrowedIterators.toList()
        borrowedIterators.clear()
        iterators.forEach { it.invalidateFromOwner() }
    }

    actual fun prepare() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_transaction_prepare(native, error)
        }
    }

    @Throws(RocksDBException::class)
    actual fun commit() {
        checkOwningHandle()
        invalidateBorrowedIterators()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_transaction_commit(native, error)
        }
        clearSavedSnapshotNotifiers()
    }

    @Throws(RocksDBException::class)
    actual fun rollback() {
        checkOwningHandle()
        invalidateBorrowedIterators()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_transaction_rollback(native, error)
        }
        clearSavedSnapshotNotifiers()
    }

    @Throws(RocksDBException::class)
    actual fun setSavePoint() {
        checkOwningHandle()
        rocksdb.rocksdb_transaction_set_savepoint(native)
        savedSnapshotNotifiers += pendingSnapshotNotifier.value
    }

    @Throws(RocksDBException::class)
    actual fun rollbackToSavePoint() {
        checkOwningHandle()
        invalidateBorrowedIterators()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_transaction_rollback_to_savepoint(native, error)
        }
        invalidateBorrowedSnapshots()
        val previousNotifier = pendingSnapshotNotifier.value
        pendingSnapshotNotifier.value = savedSnapshotNotifiers.removeLastOrNull()
        previousNotifier?.let(::disposeUnusedSnapshotNotifier)
    }

    actual fun get(readOptions: ReadOptions, columnFamilyHandle: ColumnFamilyHandle, key: ByteArray): ByteArray? =
        wrapWithNullErrorThrower { error ->
            checkOpenForRead(readOptions)
            checkOpenColumnFamily(columnFamilyHandle)
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_transaction_get_pinned_cf(
                    native, readOptions.native, columnFamilyHandle.native,
                    keyPointer, key.size.asSizeT(), error,
                )
            }?.usePinnedSlice { it.toByteArray() }
        }

    actual fun get(columnFamilyHandle: ColumnFamilyHandle, readOptions: ReadOptions, key: ByteArray): ByteArray? =
        get(readOptions, columnFamilyHandle, key)

    actual fun get(readOptions: ReadOptions, key: ByteArray): ByteArray? =
        wrapWithNullErrorThrower { error ->
            checkOpenForRead(readOptions)
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_transaction_get_pinned(
                    native, readOptions.native, keyPointer, key.size.asSizeT(), error,
                )
            }?.usePinnedSlice { it.toByteArray() }
        }

    actual fun get(opt: ReadOptions, key: ByteArray, value: ByteArray): GetStatus = memScoped {
        val result = get(opt, key)
        if (result == null) {
            // Not found: return status with NotFound and no required size.
            GetStatus(Status(StatusCode.NotFound, StatusSubCode.None, null), 0)
        } else {
            // Copy as many bytes as possible into value.
            val copyLength = minOf(result.size, value.size)
            result.copyInto(value, 0, 0, copyLength)
            // Return full length as required size along with Ok status.
            GetStatus(Status(StatusCode.Ok, StatusSubCode.None, null), result.size)
        }
    }

    actual fun get(
        opt: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        value: ByteArray
    ): GetStatus =
        memScoped {
            val result = get(opt, columnFamilyHandle, key)
            if (result == null) {
                GetStatus(Status(StatusCode.NotFound, StatusSubCode.None, null), 0)
            } else {
                val copyLength = minOf(result.size, value.size)
                result.copyInto(value, 0, 0, copyLength)
                GetStatus(Status(StatusCode.Ok, StatusSubCode.None, null), result.size)
            }
        }

    actual fun get(
        opt: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteBuffer,
        value: ByteBuffer
    ): GetStatus = readIntoBuffer(key, value) { get(opt, columnFamilyHandle, it) }

    actual fun get(opt: ReadOptions, key: ByteBuffer, value: ByteBuffer): GetStatus =
        readIntoBuffer(key, value, notFoundMessage = "NotFound") { get(opt, it) }

    @Throws(RocksDBException::class)
    actual fun multiGet(readOptions: ReadOptions, keys: Array<ByteArray>): Array<ByteArray?> =
        multiGetAsList(readOptions, keys.asList()).toTypedArray()

    @Throws(RocksDBException::class)
    actual fun multiGet(
        readOptions: ReadOptions,
        columnFamilyHandles: List<ColumnFamilyHandle>,
        keys: Array<ByteArray>,
    ): Array<ByteArray?> = multiGetAsList(readOptions, columnFamilyHandles, keys.asList()).toTypedArray()

    actual fun multiGetAsList(
        readOptions: ReadOptions,
        columnFamilyHandles: List<ColumnFamilyHandle>,
        keys: List<ByteArray>
    ): List<ByteArray?> = memScoped {
        checkOpenForRead(readOptions)
        columnFamilyHandles.forEach(::checkOpenColumnFamily)
        require(columnFamilyHandles.size == keys.size) {
            "For each key there must be a related column family handle."
        }
        if (keys.isEmpty()) return@memScoped emptyList()

        wrapWithMultiErrorThrower(keys.size) { error ->
            val columnFamilies = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(columnFamilyHandles.size)
            columnFamilyHandles.forEachIndexed { index, handle ->
                columnFamilies[index] = handle.native
            }

            val keyList = allocArray<CPointerVar<ByteVar>>(keys.size)
            val keyListSizes = allocArray<size_tVar>(keys.size)
            val emptyKeyPointer = allocArray<ByteVar>(1)
            val valueList = allocArray<CPointerVar<ByteVar>>(keys.size)
            val valueListSizes = allocArray<size_tVar>(keys.size)
            for (index in keys.indices) {
                valueList[index] = null
                valueListSizes[index] = 0u
            }

            usePinnedKeys(keys, emptyKeyPointer, keyList, keyListSizes) {
                rocksdb.rocksdb_transaction_multi_get_cf(
                    txn = native,
                    options = readOptions.native,
                    column_families = columnFamilies,
                    num_keys = keys.size.asSizeT(),
                    keys_list = keyList,
                    keys_list_sizes = keyListSizes,
                    values_list = valueList,
                    values_list_sizes = valueListSizes,
                    errs = error,
                )
            }

            try {
                List(keys.size) { index ->
                    valueList[index]?.toByteArray(valueListSizes[index])
                }
            } finally {
                for (index in keys.indices) {
                    valueList[index]?.let { rocksdb.rocksdb_free(it) }
                }
            }
        }
    } ?: emptyList()

    actual fun multiGetAsList(
        readOptions: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        keys: List<ByteArray>
    ): List<ByteArray?> =
        multiGetAsList(readOptions, List(keys.size) { columnFamilyHandle }, keys)

    actual fun multiGetAsList(readOptions: ReadOptions, keys: List<ByteArray>): List<ByteArray?> =
        memScoped {
            checkOpenForRead(readOptions)
            if (keys.isEmpty()) return@memScoped emptyList()

            wrapWithMultiErrorThrower(keys.size) { error ->
                val keyList = allocArray<CPointerVar<ByteVar>>(keys.size)
                val keyListSizes = allocArray<size_tVar>(keys.size)
                val emptyKeyPointer = allocArray<ByteVar>(1)
                val valueList = allocArray<CPointerVar<ByteVar>>(keys.size)
                val valueListSizes = allocArray<size_tVar>(keys.size)
                for (index in keys.indices) {
                    valueList[index] = null
                    valueListSizes[index] = 0u
                }

                usePinnedKeys(keys, emptyKeyPointer, keyList, keyListSizes) {
                    rocksdb.rocksdb_transaction_multi_get(
                        txn = native,
                        options = readOptions.native,
                        num_keys = keys.size.asSizeT(),
                        keys_list = keyList,
                        keys_list_sizes = keyListSizes,
                        values_list = valueList,
                        values_list_sizes = valueListSizes,
                        errs = error,
                    )
                }

                try {
                    List(keys.size) { index ->
                        valueList[index]?.toByteArray(valueListSizes[index])
                    }
                } finally {
                    for (index in keys.indices) {
                        valueList[index]?.let { rocksdb.rocksdb_free(it) }
                    }
                }
            } ?: emptyList()
        }

    actual fun getForUpdate(
        readOptions: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        exclusive: Boolean,
    ): ByteArray? = getForUpdate(readOptions, columnFamilyHandle, key, exclusive, doValidate = true)

    actual fun getForUpdate(
        readOptions: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        exclusive: Boolean,
        doValidate: Boolean,
    ): ByteArray? = wrapWithNullErrorThrower { error ->
        checkOpenForRead(readOptions)
        checkOpenColumnFamily(columnFamilyHandle)
        checkSnapshotForUpdate(readOptions)
        key.usePointer { keyPointer ->
            rocksdb.rocksdb_transaction_get_pinned_for_update_cf_with_validation(
                native, readOptions.native, columnFamilyHandle.native,
                keyPointer, key.size.asSizeT(),
                if (exclusive) 1.toUByte() else 0.toUByte(), doValidate, error,
            )
        }?.usePinnedSlice { it.toByteArray() }
    }

    actual fun getForUpdate(
        readOptions: ReadOptions,
        key: ByteArray,
        exclusive: Boolean
    ): ByteArray? = wrapWithNullErrorThrower { error ->
        checkOpenForRead(readOptions)
        checkSnapshotForUpdate(readOptions)
        key.usePointer { keyPointer ->
            rocksdb.rocksdb_transaction_get_pinned_for_update(
                native, readOptions.native, keyPointer, key.size.asSizeT(),
                if (exclusive) 1.toUByte() else 0.toUByte(), error,
            )
        }?.usePinnedSlice { it.toByteArray() }
    }

    actual fun getForUpdate(
        readOptions: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        value: ByteArray,
        exclusive: Boolean
    ): GetStatus = memScoped {
        val result = getForUpdate(readOptions, columnFamilyHandle, key, exclusive, doValidate = true)
        if (result == null) {
            GetStatus(Status(StatusCode.NotFound, StatusSubCode.None, null), 0)
        } else {
            val copyLength = minOf(result.size, value.size)
            result.copyInto(value, 0, 0, copyLength)
            GetStatus(Status(StatusCode.Ok, StatusSubCode.None, null), result.size)
        }
    }

    actual fun getForUpdate(
        readOptions: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        value: ByteArray,
        exclusive: Boolean,
        doValidate: Boolean
    ): GetStatus = memScoped {
        val result = getForUpdate(readOptions, columnFamilyHandle, key, exclusive, doValidate)
        if (result == null)
            GetStatus(Status(StatusCode.NotFound, StatusSubCode.None, null), 0)
        else {
            val copyLength = minOf(result.size, value.size)
            result.copyInto(value, 0, 0, copyLength)
            GetStatus(Status(StatusCode.Ok, StatusSubCode.None, null), result.size)
        }
    }

    actual fun getForUpdate(
        readOptions: ReadOptions,
        key: ByteArray,
        value: ByteArray,
        exclusive: Boolean
    ): GetStatus = memScoped {
        val result = getForUpdate(readOptions, key, exclusive)
        if (result == null)
            GetStatus(Status(StatusCode.NotFound, StatusSubCode.None, null), 0)
        else {
            val copyLength = minOf(result.size, value.size)
            result.copyInto(value, 0, 0, copyLength)
            GetStatus(Status(StatusCode.Ok, StatusSubCode.None, null), result.size)
        }
    }

    actual fun getForUpdate(
        readOptions: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteBuffer,
        value: ByteBuffer,
        exclusive: Boolean,
    ): GetStatus = getForUpdate(readOptions, columnFamilyHandle, key, value, exclusive, doValidate = true)

    actual fun getForUpdate(
        readOptions: ReadOptions,
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteBuffer,
        value: ByteBuffer,
        exclusive: Boolean,
        doValidate: Boolean
    ): GetStatus = readIntoBuffer(key, value) {
        getForUpdate(readOptions, columnFamilyHandle, it, exclusive, doValidate)
    }

    actual fun getForUpdate(
        readOptions: ReadOptions,
        key: ByteBuffer,
        value: ByteBuffer,
        exclusive: Boolean
    ): GetStatus = readIntoBuffer(key, value) {
        getForUpdate(readOptions, it, exclusive)
    }

    @Throws(RocksDBException::class)
    actual fun multiGetForUpdate(readOptions: ReadOptions, keys: Array<ByteArray>): Array<ByteArray?> =
        multiGetForUpdateAsList(readOptions, keys.asList()).toTypedArray()

    @Throws(RocksDBException::class)
    actual fun multiGetForUpdate(
        readOptions: ReadOptions,
        columnFamilyHandles: List<ColumnFamilyHandle>,
        keys: Array<ByteArray>,
    ): Array<ByteArray?> = multiGetForUpdateAsList(readOptions, columnFamilyHandles, keys.asList()).toTypedArray()

    actual fun multiGetForUpdateAsList(
        readOptions: ReadOptions,
        columnFamilyHandles: List<ColumnFamilyHandle>,
        keys: List<ByteArray>
    ): List<ByteArray?> = memScoped {
        checkOpenForRead(readOptions)
        columnFamilyHandles.forEach(::checkOpenColumnFamily)
        require(columnFamilyHandles.size == keys.size) {
            "For each key there must be a related column family handle."
        }
        if (keys.isEmpty()) return@memScoped emptyList()
        checkSnapshotForUpdate(readOptions)

        wrapWithMultiErrorThrower(keys.size) { error ->
            val columnFamilies = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(columnFamilyHandles.size)
            columnFamilyHandles.forEachIndexed { index, handle ->
                columnFamilies[index] = handle.native
            }

            val keyList = allocArray<CPointerVar<ByteVar>>(keys.size)
            val keyListSizes = allocArray<size_tVar>(keys.size)
            val emptyKeyPointer = allocArray<ByteVar>(1)
            val valueList = allocArray<CPointerVar<ByteVar>>(keys.size)
            val valueListSizes = allocArray<size_tVar>(keys.size)
            for (index in keys.indices) {
                valueList[index] = null
                valueListSizes[index] = 0u
            }

            usePinnedKeys(keys, emptyKeyPointer, keyList, keyListSizes) {
                rocksdb.rocksdb_transaction_multi_get_for_update_cf(
                    txn = native,
                    options = readOptions.native,
                    column_families = columnFamilies,
                    num_keys = keys.size.asSizeT(),
                    keys_list = keyList,
                    keys_list_sizes = keyListSizes,
                    values_list = valueList,
                    values_list_sizes = valueListSizes,
                    errs = error,
                )
            }

            try {
                List(keys.size) { index ->
                    valueList[index]?.toByteArray(valueListSizes[index])
                }
            } finally {
                for (index in keys.indices) {
                    valueList[index]?.let { rocksdb.rocksdb_free(it) }
                }
            }
        } ?: emptyList()
    }

    actual fun multiGetForUpdateAsList(readOptions: ReadOptions, keys: List<ByteArray>): List<ByteArray?> =
        memScoped {
            checkOpenForRead(readOptions)
            if (keys.isEmpty()) return@memScoped emptyList()
            checkSnapshotForUpdate(readOptions)

            wrapWithMultiErrorThrower(keys.size) { error ->
                val keyList = allocArray<CPointerVar<ByteVar>>(keys.size)
                val keyListSizes = allocArray<size_tVar>(keys.size)
                val emptyKeyPointer = allocArray<ByteVar>(1)
                val valueList = allocArray<CPointerVar<ByteVar>>(keys.size)
                val valueListSizes = allocArray<size_tVar>(keys.size)
                for (index in keys.indices) {
                    valueList[index] = null
                    valueListSizes[index] = 0u
                }

                usePinnedKeys(keys, emptyKeyPointer, keyList, keyListSizes) {
                    rocksdb.rocksdb_transaction_multi_get_for_update(
                        txn = native,
                        options = readOptions.native,
                        num_keys = keys.size.asSizeT(),
                        keys_list = keyList,
                        keys_list_sizes = keyListSizes,
                        values_list = valueList,
                        values_list_sizes = valueListSizes,
                        errs = error,
                    )
                }

                try {
                    List(keys.size) { index ->
                        valueList[index]?.toByteArray(valueListSizes[index])
                    }
                } finally {
                    for (index in keys.indices) {
                        valueList[index]?.let { rocksdb.rocksdb_free(it) }
                    }
                }
            } ?: emptyList()
        }

    actual fun getIterator(): RocksIterator = newIterator(defaultReadOptions, null)

    actual fun getIterator(readOptions: ReadOptions): RocksIterator = newIterator(readOptions, null)

    actual fun getIterator(readOptions: ReadOptions, columnFamilyHandle: ColumnFamilyHandle): RocksIterator =
        newIterator(readOptions, columnFamilyHandle)

    actual fun getIterator(columnFamilyHandle: ColumnFamilyHandle): RocksIterator =
        newIterator(defaultReadOptions, columnFamilyHandle)

    private fun newIterator(readOptions: ReadOptions, columnFamilyHandle: ColumnFamilyHandle?): RocksIterator {
        val db = database
        return if (db == null) createIterator(readOptions, columnFamilyHandle, null)
        else db.withLifecycleLock { createIterator(readOptions, columnFamilyHandle, db) }
    }

    private fun createIterator(readOptions: ReadOptions, columnFamilyHandle: ColumnFamilyHandle?, db: RocksDB?): RocksIterator {
        checkOpenForRead(readOptions)
        val iterator = if (columnFamilyHandle == null) {
            rocksdb.rocksdb_transaction_create_iterator(native, readOptions.native)
        } else {
            checkOpenColumnFamily(columnFamilyHandle)
            rocksdb.rocksdb_transaction_create_iterator_cf(native, readOptions.native, columnFamilyHandle.native)
        }
        return RocksIterator(
            requireNotNull(iterator) { "RocksDB returned null transaction iterator" },
            dbOwner = db,
            transactionOwner = this,
            readOptionsDependencies = setOf(readOptions),
        )
    }


    actual fun put(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray) {
        put(columnFamilyHandle, key, value, false)
    }

    actual fun put(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray, assumeTracked: Boolean) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_put_cf_assume_tracked(
                    native,
                    columnFamilyHandle.native,
                    keyPointer,
                    key.size.asSizeT(),
                    valuePointer,
                    value.size.asSizeT(),
                    assumeTracked.toUByte(),
                    error
                )
            }
        }
    }

    actual fun put(key: ByteArray, value: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_put(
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

    actual fun put(
        columnFamilyHandle: ColumnFamilyHandle,
        keyParts: Array<ByteArray>,
        valueParts: Array<ByteArray>
    ) {
        put(columnFamilyHandle, keyParts, valueParts, false)
    }

    actual fun put(
        columnFamilyHandle: ColumnFamilyHandle,
        keyParts: Array<ByteArray>,
        valueParts: Array<ByteArray>,
        assumeTracked: Boolean
    ) {
        val key = concatParts(keyParts, "key")
        val value = concatParts(valueParts, "value")
        put(columnFamilyHandle, key, value, assumeTracked)
    }

    actual fun put(keyParts: Array<ByteArray>, valueParts: Array<ByteArray>) {
        val key = concatParts(keyParts, "key")
        val value = concatParts(valueParts, "value")
        put(key, value)
    }

    actual fun put(key: ByteBuffer, value: ByteBuffer) = writeFromBuffers(key, value) { keyArray, valueArray ->
        put(keyArray, valueArray)
    }

    actual fun put(columnFamilyHandle: ColumnFamilyHandle, key: ByteBuffer, value: ByteBuffer) {
        put(columnFamilyHandle, key, value, false)
    }

    actual fun put(columnFamilyHandle: ColumnFamilyHandle, key: ByteBuffer, value: ByteBuffer, assumeTracked: Boolean) = writeFromBuffers(key, value) { keyArray, valueArray ->
        put(columnFamilyHandle, keyArray, valueArray, assumeTracked)
    }

    actual fun merge(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray) {
        merge(columnFamilyHandle, key, value, false)
    }

    actual fun merge(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray, assumeTracked: Boolean) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_merge_cf_assume_tracked(
                    native,
                    columnFamilyHandle.native,
                    keyPointer,
                    key.size.asSizeT(),
                    valuePointer,
                    value.size.asSizeT(),
                    assumeTracked.toUByte(),
                    error
                )
            }
        }
    }

    actual fun merge(key: ByteArray, value: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_merge(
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

    actual fun merge(key: ByteBuffer, value: ByteBuffer) =
        merge(key.copyRemainingBytes(), value.copyRemainingBytes())

    actual fun merge(columnFamilyHandle: ColumnFamilyHandle, key: ByteBuffer, value: ByteBuffer) {
        merge(columnFamilyHandle, key, value, false)
    }

    actual fun merge(columnFamilyHandle: ColumnFamilyHandle, key: ByteBuffer, value: ByteBuffer, assumeTracked: Boolean) = writeFromBuffers(key, value) { keyArray, valueArray ->
        merge(columnFamilyHandle, keyArray, valueArray, assumeTracked)
    }

    actual fun delete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) {
        delete(columnFamilyHandle, key, false)
    }

    actual fun delete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, assumeTracked: Boolean) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
               rocksdb.rocksdb_transaction_delete_cf_assume_tracked(
                    native,
                    columnFamilyHandle.native,
                    keyPointer,
                    key.size.asSizeT(),
                    assumeTracked.toUByte(),
                    error
                )
            }
        }
    }

    actual fun delete(key: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_transaction_delete(
                    native,
                    keyPointer,
                    key.size.asSizeT(),
                    error
                )
            }
        }
    }

    actual fun delete(
        columnFamilyHandle: ColumnFamilyHandle,
        keyParts: Array<ByteArray>,
        assumeTracked: Boolean
    ) {
        delete(columnFamilyHandle, concatParts(keyParts, "key"), assumeTracked)
    }

    actual fun delete(
        columnFamilyHandle: ColumnFamilyHandle,
        keyParts: Array<ByteArray>
    ) {
        delete(columnFamilyHandle, keyParts, false)
    }

    actual fun delete(keyParts: Array<ByteArray>) {
        delete(concatParts(keyParts, "key"))
    }

    actual fun singleDelete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) {
        singleDelete(columnFamilyHandle, key, false)
    }

    actual fun singleDelete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, assumeTracked: Boolean) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_transaction_singledelete_cf_assume_tracked(
                    native,
                    columnFamilyHandle.native,
                    keyPointer,
                    key.size.asSizeT(),
                    assumeTracked.toUByte(),
                    error
                )
            }
        }
    }

    actual fun singleDelete(key: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_transaction_singledelete(
                    native,
                    keyPointer,
                    key.size.asSizeT(),
                    error
                )
            }
        }
    }

    actual fun singleDelete(
        columnFamilyHandle: ColumnFamilyHandle,
        keyParts: Array<ByteArray>,
        assumeTracked: Boolean
    ) {
        singleDelete(columnFamilyHandle, concatParts(keyParts, "key"), assumeTracked)
    }

    actual fun singleDelete(
        columnFamilyHandle: ColumnFamilyHandle,
        keyParts: Array<ByteArray>
    ) {
        singleDelete(columnFamilyHandle, keyParts, false)
    }

    actual fun singleDelete(keyParts: Array<ByteArray>) {
        singleDelete(concatParts(keyParts, "key"))
    }

    actual fun putUntracked(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_put_untracked_cf(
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

    actual fun putUntracked(key: ByteArray, value: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_put_untracked(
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

    actual fun putUntracked(
        columnFamilyHandle: ColumnFamilyHandle,
        keyParts: Array<ByteArray>,
        valueParts: Array<ByteArray>
    ) {
        val key = concatParts(keyParts, "key")
        val value = concatParts(valueParts, "value")
        putUntracked(columnFamilyHandle, key, value)
    }

    actual fun putUntracked(keyParts: Array<ByteArray>, valueParts: Array<ByteArray>) {
        val key = concatParts(keyParts, "key")
        val value = concatParts(valueParts, "value")
        putUntracked(key, value)
    }

    actual fun mergeUntracked(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, value: ByteArray) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_merge_untracked_cf(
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

    actual fun mergeUntracked(key: ByteArray, value: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                rocksdb.rocksdb_transaction_merge_untracked(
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

    actual fun mergeUntracked(columnFamilyHandle: ColumnFamilyHandle, key: ByteBuffer, value: ByteBuffer) = writeFromBuffers(key, value) { keyArray, valueArray ->
        mergeUntracked(columnFamilyHandle, keyArray, valueArray)
    }

    actual fun mergeUntracked(key: ByteBuffer, value: ByteBuffer) = writeFromBuffers(key, value) { keyArray, valueArray ->
        mergeUntracked(keyArray, valueArray)
    }

    actual fun deleteUntracked(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_transaction_delete_untracked_cf(
                    native,
                    columnFamilyHandle.native,
                    keyPointer,
                    key.size.asSizeT(),
                    error
                )
            }
        }
    }

    actual fun deleteUntracked(key: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb.rocksdb_transaction_delete_untracked(
                    native,
                    keyPointer,
                    key.size.asSizeT(),
                    error
                )
            }
        }
    }

    actual fun deleteUntracked(columnFamilyHandle: ColumnFamilyHandle, keyParts: Array<ByteArray>) {
        deleteUntracked(columnFamilyHandle, concatParts(keyParts, "key"))
    }

    actual fun deleteUntracked(keyParts: Array<ByteArray>) {
        deleteUntracked(concatParts(keyParts, "key"))
    }

    actual fun putLogData(logData: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            logData.usePointer { logDataPointer ->
                rocksdb.rocksdb_transaction_put_log_data(
                    native,
                    logDataPointer,
                    logData.size.asSizeT()
                )
            }
        }
    }

    actual fun disableIndexing() {
        checkOwningHandle()
        rocksdb.rocksdb_transaction_disable_indexing(native)
    }

    actual fun enableIndexing() {
        checkOwningHandle()
        rocksdb.rocksdb_transaction_enable_indexing(native)
    }

    actual fun getNumKeys(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_num_keys(native).toCheckedLong("transaction key count")
    }

    actual fun getNumPuts(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_num_puts(native).toCheckedLong("transaction put count")
    }

    actual fun getNumDeletes(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_num_deletes(native).toCheckedLong("transaction delete count")
    }

    actual fun getNumMerges(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_num_merges(native).toCheckedLong("transaction merge count")
    }

    actual fun getElapsedTime(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_elapsed_time(native).toCheckedLong("transaction elapsed time")
    }

    actual fun getWriteBatch(): WriteBatchWithIndex {
        checkOwningHandle()
        val wbPtr = rocksdb.rocksdb_transaction_get_write_batch(native)
        return WriteBatchWithIndex(
            requireNotNull(wbPtr) { "RocksDB returned null transaction write batch" },
            ownsNative = false,
            freeBorrowedWrapper = true,
            supportsBorrowedWriteBatch = false,
            transactionOwner = this,
        )
    }

    actual fun setLockTimeout(lockTimeout: Long) {
        checkOwningHandle()
        rocksdb.rocksdb_transaction_set_lock_timeout(native, lockTimeout.convert())
    }

    actual fun getWriteOptions(): WriteOptions? {
        checkOwningHandle()
        val optionsPtr = rocksdb.rocksdb_transaction_get_write_options_view(native) ?: return null
        return WriteOptions(optionsPtr, transactionOwner = this)
    }

    actual fun setWriteOptions(writeOptions: WriteOptions) {
        checkOwningHandle()
        writeOptions.checkOpenHandle()
        rocksdb.rocksdb_transaction_set_write_options(native, writeOptions.native)
    }

    actual fun undoGetForUpdate(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        key.usePointer { keyPointer ->
            rocksdb.rocksdb_transaction_undo_get_for_update_cf(
                native,
                columnFamilyHandle.native,
                keyPointer,
                key.size.asSizeT(),
            )
        }
    }

    actual fun undoGetForUpdate(key: ByteArray) {
        checkOwningHandle()
        key.usePointer { keyPointer ->
            rocksdb.rocksdb_transaction_undo_get_for_update(
                native,
                keyPointer,
                key.size.asSizeT(),
            )
        }
    }

    actual fun rebuildFromWriteBatch(writeBatch: WriteBatch) {
        checkOwningHandle()
        writeBatch.checkOpenHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_transaction_rebuild_from_writebatch(native, writeBatch.native, error)
        }
    }

    actual fun getCommitTimeWriteBatch(): WriteBatch? {
        checkOwningHandle()
        val wbPtr = rocksdb.rocksdb_transaction_get_commit_time_writebatch_view(native) ?: return null
        return WriteBatch(wbPtr, transactionOwner = this)
    }

    actual fun setLogNumber(logNumber: Long) {
        checkOwningHandle()
        rocksdb.rocksdb_transaction_set_log_number(native, logNumber.asUInt64())
    }

    actual fun getLogNumber(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_log_number(native).toCheckedLong("transaction log number")
    }

    actual fun setName(transactionName: String) {
        val name = NativeTransactionName(transactionName)
        val transactionDb = database as? TransactionDB
        if (transactionDb == null) {
            setNativeName(name.preferred)
        } else {
            transactionDb.withLifecycleLock {
                checkOwningHandle()
                name.legacy?.let(transactionDb::checkLegacyTransactionNameAvailable)
                setNativeName(name.preferred)
                transactionDb.registerTransactionName(this, name.preferred.toHexString())
            }
        }
    }

    private fun setNativeName(name: ByteArray) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            name.usePointer { namePtr ->
                rocksdb.rocksdb_transaction_set_name(
                    native,
                    namePtr,
                    name.size.asSizeT(),
                    error,
                )
            }
        }
    }

    actual fun getName(): String = getNativeName().decodeUtf8OrModifiedUtf8()

    internal fun getNativeName(): ByteArray = memScoped {
        checkOwningHandle()
        val nameLenVar = alloc<size_tVar>()
        val namePtr = rocksdb.rocksdb_transaction_get_name(native, nameLenVar.ptr)
        val nameLen = sizeTToInt(nameLenVar.value, "transaction name length")
        namePtr?.let {
            try {
                it.toByteArray(nameLenVar.value)
            } finally {
                rocksdb.rocksdb_free(it)
            }
        } ?: if (nameLen == 0) ByteArray(0) else error("RocksDB returned null transaction name with length $nameLen")
    }

    actual fun getID(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_id(native).toCheckedLong("transaction id")
    }

    actual fun getId(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_get_global_id(native).toCheckedLong("transaction global id")
    }

    actual fun isDeadlockDetect(): Boolean {
        checkOwningHandle()
        return rocksdb.rocksdb_transaction_is_deadlock_detect(native) != 0.toUByte()
    }

    actual fun getWaitingTxns(): WaitingTransactions = memScoped {
        checkOwningHandle()
        val cfId = alloc<UIntVar>()
        val key = alloc<CPointerVar<ByteVar>>()
        val keyLength = alloc<size_tVar>()
        val count = alloc<size_tVar>()
        val ids = rocksdb.rocksdb_transaction_get_waiting_txns_with_key(
            native, cfId.ptr, key.ptr, keyLength.ptr, count.ptr
        )
        try {
            val size = sizeTToInt(count.value, "waiting transaction count")
            val transactionIds = if (size == 0) LongArray(0) else {
                val pointer = requireNotNull(ids) { "RocksDB returned null waiting transaction IDs" }
                LongArray(size) { pointer[it].toCheckedLong("waiting transaction ID") }
            }
            WaitingTransactions(
                columnFamilyId = cfId.value.toLong(),
                key = key.value?.toByteArray(keyLength.value)?.decodeToString().orEmpty(),
                transactionIds = transactionIds,
            )
        } finally {
            key.value?.let { rocksdb.rocksdb_free(it) }
            ids?.let { rocksdb.rocksdb_transaction_waiting_txns_destroy(it) }
        }
    }

    actual fun getState(): TransactionState {
        checkOwningHandle()
        val state = rocksdb.rocksdb_transaction_get_state(native)
        return getTransactionState(state.convert())
    }
}
