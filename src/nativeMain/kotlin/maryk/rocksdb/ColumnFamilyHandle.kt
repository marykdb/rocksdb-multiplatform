package maryk.rocksdb

import cnames.structs.rocksdb_column_family_handle_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import maryk.toByteArray
import maryk.toCheckedInt
import platform.posix.size_tVar
import rocksdb.rocksdb_column_family_handle_destroy
import rocksdb.rocksdb_column_family_handle_get_id
import rocksdb.rocksdb_column_family_handle_get_name

actual class ColumnFamilyHandle
internal constructor(
    val native: CPointer<rocksdb_column_family_handle_t>,
    private var dbOwner: RocksDB? = null,
    internal val ownsNativeColumnFamily: Boolean = true,
)
    : RocksObject() {
    private val borrowedMergedIterators = mutableSetOf<RocksIterator>()

    override fun close() {
        val owner = dbOwner
        if (owner != null) {
            owner.withLifecycleLock { closeLocked() }
        } else {
            closeLocked()
        }
    }

    private fun closeLocked() {
        val owner = dbOwner
        if (tryClose()) {
            val iterators = borrowedMergedIterators.toList()
            borrowedMergedIterators.clear()
            iterators.forEach { it.invalidateFromOwner() }
            rocksdb_column_family_handle_destroy(native)
            owner?.unregisterColumnFamilyHandle(this)
            dbOwner = null
            super.close()
        }
    }

    internal fun registerBorrowedMergedIterator(iterator: RocksIterator) {
        borrowedMergedIterators += iterator
    }

    internal fun unregisterBorrowedMergedIterator(iterator: RocksIterator) {
        borrowedMergedIterators -= iterator
    }

    internal fun attachTo(db: RocksDB): ColumnFamilyHandle {
        dbOwner = db
        return this
    }

    internal fun checkOpenForDatabase(db: RocksDB?) {
        checkOwningHandle()
        val owner = dbOwner
        require(db == null || owner == null || db.databaseIdentity === owner.databaseIdentity) {
            "Column family belongs to a different database."
        }
    }

    internal fun <T> withOwningDatabase(expected: RocksDB?, block: (RocksDB?) -> T): T {
        val owner = dbOwner
        if (owner == null) {
            checkOpenForDatabase(expected)
            return block(null)
        }

        return owner.withLifecycleLock {
            checkOpenForDatabase(expected)
            block(owner)
        }
    }

    internal fun invalidateFromOwner() {
        close()
    }

    @OptIn(UnsafeNumber::class)
    actual fun getName(): ByteArray = memScoped {
        checkOwningHandle()
        val length = alloc<size_tVar>()
        rocksdb_column_family_handle_get_name(native, length.ptr)?.let { name ->
            try {
                name.toByteArray(length.value)
            } finally {
                rocksdb.rocksdb_free(name)
            }
        } ?: throw RocksDBException("Missing Column Family Name")
    }

    actual fun getID(): Int {
        checkOwningHandle()
        return rocksdb_column_family_handle_get_id(native).toCheckedInt("column family id")
    }
}
