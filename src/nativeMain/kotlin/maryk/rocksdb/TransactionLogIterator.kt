package maryk.rocksdb

import cnames.structs.rocksdb_wal_iterator_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import maryk.toCheckedLong
import maryk.toBoolean
import maryk.wrapWithErrorThrower
import platform.posix.uint64_tVar
import rocksdb.rocksdb_wal_iter_destroy
import rocksdb.rocksdb_wal_iter_get_batch
import rocksdb.rocksdb_wal_iter_next
import rocksdb.rocksdb_wal_iter_status
import rocksdb.rocksdb_wal_iter_valid
import kotlin.concurrent.Volatile

@OptIn(ExperimentalForeignApi::class)
actual open class WalIterator internal constructor(
    internal val native: CPointer<rocksdb_wal_iterator_t>,
    owner: RocksDB,
) : RocksObject() {
    @Volatile
    private var owner: RocksDB? = owner
    private var batchRetrieved = false

    actual fun isValid(): Boolean = withOpenIterator {
        rocksdb_wal_iter_valid(native).toBoolean()
    }

    actual fun next() = withOpenIterator {
        rocksdb_wal_iter_next(native)
        batchRetrieved = false
    }

    @Throws(RocksDBException::class)
    actual fun status(): Unit = withOpenIterator {
        wrapWithErrorThrower { error ->
            rocksdb_wal_iter_status(native, error)
        }
    }

    actual fun getBatch(): TransactionLogBatchResult = withOpenIterator {
        memScoped {
            check(rocksdb_wal_iter_valid(native).toBoolean()) { "Transaction log iterator is not valid." }
            check(!batchRetrieved) { "The current WAL batch has already been retrieved." }
            val sequenceNumber = alloc<uint64_tVar>()
            batchRetrieved = true
            val batchPointer = requireNotNull(rocksdb_wal_iter_get_batch(native, sequenceNumber.ptr)) {
                "RocksDB returned null WAL batch for a valid iterator"
            }
            val batch = WriteBatch(batchPointer)
            try {
                TransactionLogBatchResult(sequenceNumber.value.toCheckedLong("WAL sequence number"), batch)
            } catch (throwable: Throwable) {
                batch.close()
                throw throwable
            }
        }
    }

    private fun <T> withOpenIterator(block: () -> T): T {
        val db = checkNotNull(owner) { "Transaction log iterator is closed." }
        return db.withLifecycleLock {
            checkOwningHandle()
            block()
        }
    }

    override fun close() {
        val db = owner ?: return
        db.withLifecycleLock {
            if (tryClose()) {
                rocksdb_wal_iter_destroy(native)
                db.unregisterBorrowedTransactionLogIterator(this)
                owner = null
                super.close()
            }
        }
    }

    internal fun invalidateFromOwner() {
        close()
    }
}

actual class TransactionLogIterator internal constructor(
    native: CPointer<rocksdb_wal_iterator_t>,
    owner: RocksDB,
) : WalIterator(native, owner)

actual class TransactionLogBatchResult internal constructor(
    private val sequenceNumberValue: Long,
    private val writeBatchValue: WriteBatch,
) {
    actual fun sequenceNumber(): Long = sequenceNumberValue

    actual fun writeBatch(): WriteBatch = writeBatchValue
}
