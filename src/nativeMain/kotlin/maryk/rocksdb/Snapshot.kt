package maryk.rocksdb

import cnames.structs.rocksdb_snapshot_t
import kotlinx.cinterop.CPointer
import maryk.toCheckedLong

actual class Snapshot internal constructor(
    internal val native: CPointer<rocksdb_snapshot_t>,
    private var owner: RocksDB? = null,
    private var transactionOwner: Transaction? = null,
    private val freeWrapperOnClose: Boolean = false,
) : RocksObject() {
    private val databaseIdentity = (owner ?: transactionOwner?.database)?.databaseIdentity

    init {
        owner?.registerBorrowedSnapshot(this)
    }

    actual fun getSequenceNumber(): Long {
        checkOwningHandle()
        return rocksdb.rocksdb_snapshot_get_sequence_number(native).toCheckedLong("snapshot sequence number")
    }

    internal fun checkOpenForDatabase(db: RocksDB?) {
        checkOwningHandle()
        require(db == null || databaseIdentity == null || db.databaseIdentity === databaseIdentity) {
            "Snapshot belongs to a different database."
        }
    }

    override fun close() {
        val dbOwner = owner
        when {
            dbOwner != null -> releaseFrom(dbOwner)
            transactionOwner != null -> closeTransactionSnapshot()
            freeWrapperOnClose && tryClose() -> {
                rocksdb.rocksdb_transaction_snapshot_destroy(native)
                super.close()
            }
            else -> super.close()
        }
    }

    internal fun releaseFrom(db: RocksDB) = db.withLifecycleLock {
        if (!isOwningHandle()) return@withLifecycleLock
        db.checkOwningHandle()
        require(databaseIdentity === db.databaseIdentity) { "Snapshot belongs to a different database." }
        val snapshotOwner = requireNotNull(owner) { "Snapshot belongs to a transaction." }
        snapshotOwner.releaseBorrowedSnapshot(this)
    }

    internal fun releaseFromOwner(db: RocksDB) {
        if (tryClose()) {
            rocksdb.rocksdb_release_snapshot(db.native, native)
            owner = null
            super.close()
        }
    }

    internal fun invalidateFromOwner(db: RocksDB) {
        releaseFromOwner(db)
    }

    private fun closeTransactionSnapshot() {
        val owner = transactionOwner
        transactionOwner = null
        if (tryClose()) {
            if (freeWrapperOnClose) {
                rocksdb.rocksdb_transaction_snapshot_destroy(native)
            }
            owner?.unregisterBorrowedSnapshot(this)
            super.close()
        }
    }

    internal fun invalidateFromTransaction() {
        transactionOwner = null
        if (tryClose()) {
            if (freeWrapperOnClose) {
                rocksdb.rocksdb_transaction_snapshot_destroy(native)
            }
            super.close()
        }
    }
}
