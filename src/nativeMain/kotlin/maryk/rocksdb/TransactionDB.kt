@file:OptIn(ExperimentalNativeApi::class, UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_column_family_handle_t
import cnames.structs.rocksdb_export_import_files_metadata_t
import cnames.structs.rocksdb_transactiondb_t
import kotlinx.cinterop.*
import maryk.asSizeT
import maryk.asUInt32
import maryk.sizeTToInt
import maryk.toBoolean
import maryk.toCheckedLong
import maryk.usePointer
import platform.posix.size_tVar
import kotlin.experimental.ExperimentalNativeApi

private fun transactionDbView(native: CPointer<rocksdb_transactiondb_t>) =
    requireNotNull(rocksdb.rocksdb_transactiondb_get_db(native)) {
        "RocksDB returned null transaction DB view"
    }
actual open class TransactionDB
internal constructor(
    internal val tnative: CPointer<rocksdb_transactiondb_t>,
    ownedComparators: List<AbstractComparator> = emptyList(),
    retainedReferences: List<Any> = emptyList(),
) : RocksDB(transactionDbView(tnative), ownedComparators, retainedReferences), TransactionOwner {
    val defaultTransactionOptions: TransactionOptions = TransactionOptions()
    private val borrowedTransactions = mutableSetOf<Transaction>()
    private val namedTransactions = mutableMapOf<String, Transaction>()
    private val recoveredTransactions = mutableSetOf<Transaction>()

    override fun nativeCreateColumnFamily(
        options: ColumnFamilyOptions, name: ByteArray, error: CValuesRef<CPointerVar<ByteVar>>
    ): CPointer<rocksdb_column_family_handle_t>? = memScoped {
        rocksdb.rocksdb_transactiondb_create_column_family_with_length(
            tnative, options.native, columnFamilyNameToCString(name), name.size.asSizeT(), error
        )
    }

    override fun nativeCreateColumnFamilyWithImport(
        options: ColumnFamilyOptions, name: ByteArray, importOptions: ImportColumnFamilyOptions,
        metadata: ExportImportFilesMetaData, error: CValuesRef<CPointerVar<ByteVar>>
    ): CPointer<rocksdb_column_family_handle_t>? = memScoped {
        rocksdb.rocksdb_transactiondb_create_column_family_with_import(
            tnative, options.native, columnFamilyNameToCString(name), name.size.asSizeT(),
            importOptions.native, metadata.native, error
        )
    }

    override fun nativeCreateColumnFamilyWithImportList(
        options: ColumnFamilyOptions, name: ByteArray, importOptions: ImportColumnFamilyOptions,
        metadata: List<ExportImportFilesMetaData>, error: CValuesRef<CPointerVar<ByteVar>>
    ): CPointer<rocksdb_column_family_handle_t>? = memScoped {
        val metadataArray = allocArray<CPointerVar<rocksdb_export_import_files_metadata_t>>(metadata.size)
        metadata.forEachIndexed { index, item -> metadataArray[index] = item.native }
        rocksdb.rocksdb_transactiondb_create_column_family_with_import_list(
            tnative, options.native, columnFamilyNameToCString(name), name.size.asSizeT(),
            importOptions.native, metadataArray, metadata.size.asSizeT(), error
        )
    }

    override fun nativeDropColumnFamily(
        handle: ColumnFamilyHandle, error: CValuesRef<CPointerVar<ByteVar>>
    ) = rocksdb.rocksdb_transactiondb_drop_column_family(tnative, handle.native, error)

    override fun nativeDropColumnFamilies(
        handles: List<ColumnFamilyHandle>, error: CValuesRef<CPointerVar<ByteVar>>
    ) = memScoped {
        val nativeHandles = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(handles.size)
        handles.forEachIndexed { index, handle -> nativeHandles[index] = handle.native }
        rocksdb.rocksdb_transactiondb_drop_column_families(tnative, nativeHandles, handles.size.asSizeT(), error)
    }

    override fun nativePut(
        options: WriteOptions, columnFamily: ColumnFamilyHandle?, key: CPointer<ByteVar>, keyLength: Int,
        value: CPointer<ByteVar>, valueLength: Int, error: CValuesRef<CPointerVar<ByteVar>>
    ) {
        if (columnFamily == null) {
            rocksdb.rocksdb_transactiondb_put(tnative, options.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        } else {
            rocksdb.rocksdb_transactiondb_put_cf(tnative, options.native, columnFamily.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        }
    }

    override fun nativeDelete(
        options: WriteOptions, columnFamily: ColumnFamilyHandle?, key: CPointer<ByteVar>, keyLength: Int,
        error: CValuesRef<CPointerVar<ByteVar>>
    ) {
        if (columnFamily == null) {
            rocksdb.rocksdb_transactiondb_delete(tnative, options.native, key, keyLength.asSizeT(), error)
        } else {
            rocksdb.rocksdb_transactiondb_delete_cf(tnative, options.native, columnFamily.native, key, keyLength.asSizeT(), error)
        }
    }

    override fun nativeMerge(
        options: WriteOptions, columnFamily: ColumnFamilyHandle?, key: CPointer<ByteVar>, keyLength: Int,
        value: CPointer<ByteVar>, valueLength: Int, error: CValuesRef<CPointerVar<ByteVar>>
    ) {
        if (columnFamily == null) {
            rocksdb.rocksdb_transactiondb_merge(tnative, options.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        } else {
            rocksdb.rocksdb_transactiondb_merge_cf(tnative, options.native, columnFamily.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        }
    }

    override fun nativeWrite(
        options: WriteOptions, updates: WriteBatch, error: CValuesRef<CPointerVar<ByteVar>>
    ) {
        requireBatchWriteSupported(updates)
        rocksdb.rocksdb_transactiondb_write(tnative, options.native, updates.native, error)
    }

    override fun closeBorrowedDatabasesAndTransactions() {
        invalidateBorrowedTransactions()
    }

    override fun closeNativeDatabase() {
        defaultTransactionOptions.close()
        rocksdb.rocksdb_close(native)
        rocksdb.rocksdb_transactiondb_close(tnative)
    }

    override fun registerBorrowedTransaction(transaction: Transaction) {
        withLifecycleLock {
            if (!transaction.ownsNativeTransaction) {
                // Lookup and recovery return new C wrappers for a named transaction.
                // Use the complete name because the pinned C API truncates transaction IDs.
                val name = transaction.getNativeName().toHexString()
                val existing = namedTransactions[name]
                if (existing != null) {
                    transaction.shareLifetimeWith(existing)
                } else {
                    registerTransactionName(transaction, name)
                    recoveredTransactions += transaction
                }
            }
            borrowedTransactions += transaction
        }
    }

    internal fun registerTransactionName(transaction: Transaction, name: String) {
        transaction.nameKey = name
        namedTransactions[name] = transaction
    }

    override fun unregisterBorrowedTransaction(transaction: Transaction) {
        withLifecycleLock { borrowedTransactions -= transaction }
    }

    override fun closeBorrowedTransaction(transaction: Transaction) {
        withLifecycleLock {
            if (transaction.isOwningHandle() && transaction.ownsNativeTransaction) {
                invalidateTransactionAliases(transaction)
            }
            transaction.closeFromOwner(this)
        }
    }

    override fun invalidateTransactionAliases(transaction: Transaction) {
        withLifecycleLock {
            transaction.nameKey?.let { name ->
                if (namedTransactions[name]?.sharesLifetimeWith(transaction) == true) {
                    namedTransactions.remove(name)
                }
            }
            val aliases = borrowedTransactions.filter {
                it !== transaction && !it.ownsNativeTransaction && it.sharesLifetimeWith(transaction)
            }
            aliases.forEach {
                borrowedTransactions.remove(it)
                it.invalidateFromOwner()
            }
        }
    }

    private fun invalidateBorrowedTransactions() {
        recoveredTransactions.forEach { it.disposeSharedLifetime() }
        recoveredTransactions.clear()
        namedTransactions.clear()
        if (borrowedTransactions.isEmpty()) return
        val transactions = borrowedTransactions.toList()
        borrowedTransactions.clear()
        transactions.forEach { it.invalidateFromOwner() }
    }

    actual fun getTransactionByName(transactionName: String): Transaction? {
        return withLifecycleLock {
            checkOwningHandle()
            val name = NativeTransactionName(transactionName)
            val preferred = findNamedTransaction(name.preferred)
            val legacy = try {
                name.legacy?.let(::findNamedTransaction)
            } catch (failure: Throwable) {
                preferred?.let { rocksdb.rocksdb_transaction_destroy_wrapper(it) }
                throw failure
            }
            if (preferred != null && legacy != null) {
                rocksdb.rocksdb_transaction_destroy_wrapper(preferred)
                rocksdb.rocksdb_transaction_destroy_wrapper(legacy)
                throw RocksDBException(Status(StatusCode.InvalidArgument, StatusSubCode.None,
                    "Two transactions have the same name in different UTF-8 encodings."))
            }
            (preferred ?: legacy)?.let {
                Transaction(it, ownsNative = false, freeBorrowedWrapper = true).attachTo(this)
            }
        }
    }

    internal fun checkLegacyTransactionNameAvailable(name: ByteArray) {
        findNamedTransaction(name)?.let {
            rocksdb.rocksdb_transaction_destroy_wrapper(it)
            throw RocksDBException(Status(StatusCode.InvalidArgument, StatusSubCode.None,
                "A transaction with this name already exists."))
        }
    }

    private fun findNamedTransaction(name: ByteArray) = name.usePointer { pointer ->
        rocksdb.rocksdb_transactiondb_get_transaction_by_name(tnative, pointer, name.size.asSizeT())
    }

    actual fun beginTransaction(writeOptions: WriteOptions): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            requireNotNull(
                rocksdb.rocksdb_transaction_begin(tnative, writeOptions.native, defaultTransactionOptions.native, null)
            ) {
                "RocksDB returned null transaction"
            }.let { Transaction(it).attachTo(this) }
        }
    }

    actual fun beginTransaction(
        writeOptions: WriteOptions,
        transactionOptions: TransactionOptions
    ): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            transactionOptions.checkOwningHandle()
            requireNotNull(
                rocksdb.rocksdb_transaction_begin(tnative, writeOptions.native, transactionOptions.native, null)
            ) {
                "RocksDB returned null transaction"
            }.let { Transaction(it).attachTo(this) }
        }
    }

    actual fun beginTransaction(writeOptions: WriteOptions, oldTransaction: Transaction): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            oldTransaction.prepareForReuse(this)
            rocksdb.rocksdb_transaction_begin(tnative, writeOptions.native, defaultTransactionOptions.native, oldTransaction.native)
            oldTransaction.attachTo(this)
        }
    }

    actual fun beginTransaction(
        writeOptions: WriteOptions,
        transactionOptions: TransactionOptions,
        oldTransaction: Transaction
    ): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            transactionOptions.checkOwningHandle()
            oldTransaction.prepareForReuse(this)
            rocksdb.rocksdb_transaction_begin(tnative, writeOptions.native, transactionOptions.native, oldTransaction.native)
            oldTransaction.attachTo(this)
        }
    }

    actual fun getAllPreparedTransactions(): List<Transaction> =
        withLifecycleLock { getAllPreparedTransactionsLocked() }

    private fun getAllPreparedTransactionsLocked(): List<Transaction> {
        checkOwningHandle()
        memScoped {
            val count = alloc<size_tVar>()
            val transactions = rocksdb.rocksdb_transactiondb_get_prepared_transactions(tnative, count.ptr)
            var preparedTransactions: ArrayList<Transaction>? = null
            var countInt = 0

            try {
                countInt = sizeTToInt(count.value, "prepared transaction count")
                val preparedTransactionsList = ArrayList<Transaction>(countInt)
                preparedTransactions = preparedTransactionsList
                if (countInt == 0) return preparedTransactionsList
                val transactionPointers = requireNotNull(transactions) {
                    "RocksDB returned null prepared transaction array for $countInt transactions"
                }
                transactionPointers.let {
                    for (index in 0 until countInt) {
                        val rawTransaction = requireNotNull(transactionPointers[index]) {
                            "RocksDB returned null prepared transaction at index $index"
                        }
                        transactionPointers[index] = null
                        val transaction = try {
                            Transaction(
                                rawTransaction,
                                ownsNative = false,
                                freeBorrowedWrapper = true,
                            ).attachTo(this@TransactionDB)
                        } catch (throwable: Throwable) {
                            rocksdb.rocksdb_transaction_destroy_wrapper(rawTransaction)
                            throw throwable
                        }
                        try {
                            preparedTransactionsList += transaction
                        } catch (throwable: Throwable) {
                            transaction.close()
                            throw throwable
                        }
                    }
                }
                return preparedTransactionsList
            } catch (throwable: Throwable) {
                preparedTransactions?.forEach { it.close() }
                throw throwable
            } finally {
                transactions?.let {
                    for (index in 0 until countInt) {
                        transactions[index]?.let { transaction ->
                            rocksdb.rocksdb_transaction_destroy_wrapper(transaction)
                        }
                    }
                    rocksdb.rocksdb_free(it)
                }
            }
        }
    }

    actual fun getLockStatusData(): Map<Long, KeyLockInfo> = memScoped {
        checkOwningHandle()
        val countVar = alloc<size_tVar>()
        val infos = rocksdb.rocksdb_transactiondb_get_lock_status_data(tnative, countVar.ptr)
        val count = sizeTToInt(countVar.value, "lock status count")
        try {
            if (count == 0) {
                return emptyMap()
            }
            val lockInfos = requireNotNull(infos) {
                "RocksDB returned null lock status data for $count locks"
            }
            buildMap(count) {
                for (index in 0 until count) {
                    val keyLength = alloc<size_tVar>()
                    val keyPointer = rocksdb.rocksdb_key_lock_info_key(lockInfos, index.asSizeT(), keyLength.ptr)
                    val transactionCount = sizeTToInt(
                        rocksdb.rocksdb_key_lock_info_transaction_id_count(lockInfos, index.asSizeT()),
                        "lock transaction id count"
                    )
                    val transactionIds = LongArray(transactionCount) { idIndex ->
                        rocksdb.rocksdb_key_lock_info_transaction_id(lockInfos, index.asSizeT(), idIndex.asSizeT())
                            .toCheckedLong("lock transaction id")
                    }
                    val columnFamilyId = rocksdb.rocksdb_key_lock_info_column_family_id(lockInfos, index.asSizeT()).toLong()
                    put(
                        columnFamilyId,
                        KeyLockInfo(
                            key = readString(keyPointer, keyLength.value, "lock key"),
                            transactionIDs = transactionIds,
                            exclusive = rocksdb.rocksdb_key_lock_info_exclusive(lockInfos, index.asSizeT()).toBoolean()
                        )
                    )
                }
            }
        } finally {
            if (infos != null) {
                rocksdb.rocksdb_key_lock_infos_destroy(infos, countVar.value)
            }
        }
    }

    actual fun getDeadlockInfoBuffer(): Array<DeadlockPath> = memScoped {
        checkOwningHandle()
        val countVar = alloc<size_tVar>()
        val paths = rocksdb.rocksdb_transactiondb_get_deadlock_info_buffer(tnative, countVar.ptr)
        val count = sizeTToInt(countVar.value, "deadlock path count")
        try {
            if (count == 0) {
                return emptyArray()
            }
            val deadlockPaths = requireNotNull(paths) {
                "RocksDB returned null deadlock info buffer for $count paths"
            }
            Array(count) { pathIndex ->
                val infoCount = sizeTToInt(
                    rocksdb.rocksdb_deadlock_path_info_count(deadlockPaths, pathIndex.asSizeT()),
                    "deadlock info count"
                )
                val infos = Array(infoCount) { infoIndex ->
                    val keyLength = alloc<size_tVar>()
                    val keyPointer = rocksdb.rocksdb_deadlock_info_waiting_key(
                        deadlockPaths,
                        pathIndex.asSizeT(),
                        infoIndex.asSizeT(),
                        keyLength.ptr
                    )
                    DeadlockInfo(
                        transactionID = rocksdb.rocksdb_deadlock_info_transaction_id(
                            deadlockPaths,
                            pathIndex.asSizeT(),
                            infoIndex.asSizeT()
                        ).toCheckedLong("deadlock transaction id"),
                        columnFamilyId = rocksdb.rocksdb_deadlock_info_column_family_id(
                            deadlockPaths,
                            pathIndex.asSizeT(),
                            infoIndex.asSizeT()
                        ).toLong(),
                        waitingKey = readString(keyPointer, keyLength.value, "deadlock waiting key"),
                        exclusive = rocksdb.rocksdb_deadlock_info_exclusive(
                            deadlockPaths,
                            pathIndex.asSizeT(),
                            infoIndex.asSizeT()
                        ).toBoolean()
                    )
                }
                DeadlockPath(
                    path = infos,
                    limitExceeded = rocksdb.rocksdb_deadlock_path_limit_exceeded(deadlockPaths, pathIndex.asSizeT()).toBoolean(),
                    deadlockTime = rocksdb.rocksdb_deadlock_path_deadlock_time(deadlockPaths, pathIndex.asSizeT())
                )
            }
        } finally {
            if (paths != null) {
                rocksdb.rocksdb_deadlock_paths_destroy(paths, countVar.value)
            }
        }
    }

    actual fun setDeadlockInfoBufferSize(targetSize: Int) {
        checkOwningHandle()
        rocksdb.rocksdb_transactiondb_set_deadlock_info_buffer_size(tnative, targetSize.asUInt32())
    }
}

private fun readString(pointer: CPointer<ByteVar>?, length: platform.posix.size_t, label: String): String {
    val lengthInt = sizeTToInt(length, "$label length")
    if (lengthInt == 0) return ""
    return requireNotNull(pointer) { "RocksDB returned null $label for $lengthInt bytes" }
        .readBytes(lengthInt)
        .decodeToString()
}
