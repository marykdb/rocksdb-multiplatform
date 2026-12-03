@file:OptIn(ExperimentalNativeApi::class)

package maryk.rocksdb

import cnames.structs.rocksdb_optimistictransactiondb_t
import kotlinx.cinterop.*
import kotlin.experimental.ExperimentalNativeApi

private fun optimisticTransactionDbView(native: CPointer<rocksdb_optimistictransactiondb_t>) =
    requireNotNull(rocksdb.rocksdb_optimistictransactiondb_get_db(native)) {
        "RocksDB returned null optimistic transaction DB view"
    }

actual open class OptimisticTransactionDB
internal constructor(
    internal val tnative: CPointer<rocksdb_optimistictransactiondb_t>,
    ownedComparators: List<AbstractComparator> = emptyList(),
    retainedReferences: List<Any> = emptyList(),
) : RocksDB(optimisticTransactionDbView(tnative), ownedComparators, retainedReferences), TransactionOwner {
    val defaultTransactionOptions: OptimisticTransactionOptions = OptimisticTransactionOptions()
    private val borrowedTransactions = mutableSetOf<Transaction>()
    private val borrowedBaseDbs = mutableSetOf<BorrowedOptimisticBaseDB>()

    override fun closeBorrowedDatabasesAndTransactions() {
        invalidateBorrowedTransactions()
        invalidateBorrowedBaseDbs()
    }

    override fun closeNativeDatabase() {
        defaultTransactionOptions.close()
        rocksdb.rocksdb_close(native)
        rocksdb.rocksdb_optimistictransactiondb_close(tnative)
    }

    override fun registerBorrowedTransaction(transaction: Transaction) {
        withLifecycleLock { borrowedTransactions += transaction }
    }

    override fun unregisterBorrowedTransaction(transaction: Transaction) {
        withLifecycleLock { borrowedTransactions -= transaction }
    }

    override fun closeBorrowedTransaction(transaction: Transaction) {
        withLifecycleLock { transaction.closeFromOwner(this) }
    }

    private fun invalidateBorrowedTransactions() {
        if (borrowedTransactions.isEmpty()) return
        val transactions = borrowedTransactions.toList()
        borrowedTransactions.clear()
        transactions.forEach { it.invalidateFromOwner() }
    }

    private fun invalidateBorrowedBaseDbs() {
        if (borrowedBaseDbs.isEmpty()) return
        val baseDbs = borrowedBaseDbs.toList()
        borrowedBaseDbs.clear()
        baseDbs.forEach { it.invalidateFromOwner() }
    }

    internal fun unregisterBorrowedBaseDb(db: BorrowedOptimisticBaseDB) {
        withLifecycleLock { borrowedBaseDbs -= db }
    }

    actual fun getBaseDB(): RocksDB {
        return withLifecycleLock {
            checkOwningHandle()
            BorrowedOptimisticBaseDB(
                requireNotNull(rocksdb.rocksdb_optimistictransactiondb_get_base_db(tnative)) {
                    "RocksDB returned null optimistic transaction base DB"
                },
                this
            ).also { borrowedBaseDbs += it }
        }
    }

    actual fun beginTransaction(writeOptions: WriteOptions): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            requireNotNull(
                rocksdb.rocksdb_optimistictransaction_begin(tnative, writeOptions.native, defaultTransactionOptions.native, null)
            ) {
                "RocksDB returned null optimistic transaction"
            }.let { Transaction(it).attachTo(this) }
        }
    }

    actual fun beginTransaction(
        writeOptions: WriteOptions,
        transactionOptions: OptimisticTransactionOptions
    ): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            transactionOptions.checkOwningHandle()
            requireNotNull(
                rocksdb.rocksdb_optimistictransaction_begin(tnative, writeOptions.native, transactionOptions.native, null)
            ) {
                "RocksDB returned null optimistic transaction"
            }.let { Transaction(it).attachTo(this) }
        }
    }

    actual fun beginTransaction(writeOptions: WriteOptions, oldTransaction: Transaction): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            oldTransaction.prepareForReuse(this)
            rocksdb.rocksdb_optimistictransaction_begin(tnative, writeOptions.native, defaultTransactionOptions.native, oldTransaction.native)
            oldTransaction.attachTo(this)
        }
    }

    actual fun beginTransaction(
        writeOptions: WriteOptions,
        transactionOptions: OptimisticTransactionOptions,
        oldTransaction: Transaction
    ): Transaction {
        return withLifecycleLock {
            checkOwningHandle()
            writeOptions.checkOwningHandle()
            transactionOptions.checkOwningHandle()
            oldTransaction.prepareForReuse(this)
            rocksdb.rocksdb_optimistictransaction_begin(tnative, writeOptions.native, transactionOptions.native, oldTransaction.native)
            oldTransaction.attachTo(this)
        }
    }
}

internal class BorrowedOptimisticBaseDB(
    native: CPointer<cnames.structs.rocksdb_t>,
    owner: OptimisticTransactionDB,
) : RocksDB(
    native,
    retainedReferences = listOf(owner.getEnv()),
    databaseIdentity = owner.databaseIdentity,
    closesDatabase = false,
) {
    private var owner: OptimisticTransactionDB? = owner

    override fun close() = withLifecycleLock {
        owner?.unregisterBorrowedBaseDb(this)
        owner = null
        super.close()
    }

    internal fun invalidateFromOwner() {
        owner = null
        super.close()
    }

    override fun closeNativeDatabase() {
        rocksdb.rocksdb_optimistictransactiondb_close_base_db(native)
    }
}
