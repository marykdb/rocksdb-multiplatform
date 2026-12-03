package maryk.rocksdb

import cnames.structs.rocksdb_sstfilereader_t
import kotlinx.cinterop.CPointer
import maryk.wrapWithErrorThrower
import maryk.wrapWithNullErrorThrower
import rocksdb.rocksdb_sstfilereader_create
import rocksdb.rocksdb_sstfilereader_destroy
import rocksdb.rocksdb_sstfilereader_get_table_properties
import rocksdb.rocksdb_sstfilereader_new_iterator
import rocksdb.rocksdb_sstfilereader_open
import rocksdb.rocksdb_sstfilereader_verify_checksum
import rocksdb.rocksdb_tableproperties_destroy

actual class SstFileReader actual constructor(
    options: Options
) : RocksObject() {
    private val native: CPointer<rocksdb_sstfilereader_t>
    private var ownedComparator: AbstractComparator? = null
    private var retainedReferences: List<Any> = emptyList()
    private val lifecycleGuard = NativeLifecycleGuard()
    private val borrowedIterators = mutableSetOf<SstFileReaderIterator>()
    private var fileOpen = false

    init {
        options.checkOwningHandle()
        retainedReferences = options.retainedNativeReferences()
        val created = requireNotNull(rocksdb_sstfilereader_create(options.native)) {
            "Unable to create SST file reader"
        }
        native = created
        ownedComparator = try {
            options.retainComparator()
        } catch (throwable: Throwable) {
            rocksdb_sstfilereader_destroy(created)
            throw throwable
        }
    }

    actual fun open(filePath: String) = lifecycleGuard.withLock {
        checkOwningHandle()
        val nativePath = filePath.checkedNativePath()
        // Opening another file replaces the native table reader that the old
        // iterators borrow. Destroy them before that replacement can happen.
        invalidateBorrowedIterators()
        fileOpen = false
        wrapWithErrorThrower { error ->
            rocksdb_sstfilereader_open(native, nativePath, error)
        }
        fileOpen = true
    }

    actual fun newIterator(readOptions: ReadOptions): SstFileReaderIterator = lifecycleGuard.withLock {
        checkFileOpen()
        readOptions.checkOpenForRead()
        val iterator = requireNotNull(rocksdb_sstfilereader_new_iterator(native, readOptions.native)) {
            "Unable to create SST file reader iterator"
        }
        SstFileReaderIterator(iterator, this).also {
            borrowedIterators += it
            it.dependOnReadOptions(readOptions)
        }
    }

    actual fun getTableProperties(): TableProperties = lifecycleGuard.withLock {
        checkFileOpen()
        val tableProperties = Unit.wrapWithNullErrorThrower { error ->
            rocksdb_sstfilereader_get_table_properties(native, error)
        } ?: throw RocksDBException("Unable to get SST file table properties")
        try {
            TableProperties(tableProperties)
        } finally {
            rocksdb_tableproperties_destroy(tableProperties)
        }
    }

    actual fun verifyChecksum() = lifecycleGuard.withLock {
        checkFileOpen()
        wrapWithErrorThrower { error ->
            rocksdb_sstfilereader_verify_checksum(native, error)
        }
    }

    private fun checkFileOpen() {
        checkOwningHandle()
        check(fileOpen) { "Open an SST file before using the reader." }
    }

    internal fun closeIterator(iterator: SstFileReaderIterator) = lifecycleGuard.withLock {
        borrowedIterators.remove(iterator)
        iterator.invalidateFromOwner()
    }

    private fun invalidateBorrowedIterators() {
        if (borrowedIterators.isEmpty()) return
        val iterators = borrowedIterators.toList()
        borrowedIterators.clear()
        iterators.forEach { it.invalidateFromOwner() }
    }

    override fun close() = lifecycleGuard.withLock {
        if (tryClose()) {
            invalidateBorrowedIterators()
            rocksdb_sstfilereader_destroy(native)
            ownedComparator?.closeFromOptions()
            ownedComparator = null
            retainedReferences = emptyList()
            super.close()
        }
    }
}
