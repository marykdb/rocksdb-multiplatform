@file:OptIn(ExperimentalNativeApi::class, UnsafeNumber::class)
@file:Suppress("unused")

package maryk.rocksdb

import kotlinx.cinterop.ptr
import cnames.structs.rocksdb_column_family_handle_t
import cnames.structs.rocksdb_column_family_metadata_t
import cnames.structs.rocksdb_comparator_t
import cnames.structs.rocksdb_export_import_files_metadata_t
import cnames.structs.rocksdb_iterator_t
import cnames.structs.rocksdb_pinnableslice_t
import cnames.structs.rocksdb_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.CValuesRef
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pin
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import maryk.ByteBuffer
import maryk.asSizeT
import maryk.asUInt64
import maryk.byteArrayToCPointer
import maryk.checkAndThrowRocksDBError
import maryk.consumeRocksDBError
import maryk.sizeTToInt
import maryk.toCheckedLong
import maryk.toBoolean
import maryk.toByteArray
import maryk.toUByte
import maryk.useOptionalPointer
import maryk.usePointer
import maryk.usePointers
import maryk.wrapWithErrorThrower
import maryk.wrapWithMultiErrorThrower
import maryk.wrapWithNullErrorThrower
import platform.posix.memcpy
import platform.posix.size_t
import platform.posix.size_tVar
import platform.posix.uint64_tVar
import rocksdb.rocksdb_cancel_all_background_work
import rocksdb.rocksdb_close
import rocksdb.rocksdb_column_family_metadata_get_level_count
import rocksdb.rocksdb_column_family_metadata_get_level_metadata
import rocksdb.rocksdb_column_family_metadata_get_name_with_length as getColumnFamilyMetadataNameWithLength
import rocksdb.rocksdb_compact_range_checked
import rocksdb.rocksdb_create_column_family_with_import_and_length
import rocksdb.rocksdb_create_column_family_with_import_list
import rocksdb.rocksdb_create_column_family_with_length
import rocksdb.rocksdb_create_iterator
import rocksdb.rocksdb_create_iterator_cf
import rocksdb.rocksdb_create_iterators
import rocksdb.rocksdb_get_updates_since
import rocksdb.rocksdb_delete
import rocksdb.rocksdb_delete_cf
import rocksdb.rocksdb_delete_file_in_range_cf
import rocksdb.rocksdb_delete_range_cf
import rocksdb.rocksdb_destroy_db
import rocksdb.rocksdb_disable_file_deletions
import rocksdb.rocksdb_drop_column_family
import rocksdb.rocksdb_enable_file_deletions
import rocksdb.rocksdb_flush
import rocksdb.rocksdb_flush_cf
import rocksdb.rocksdb_flush_cfs
import rocksdb.rocksdb_flush_wal
import rocksdb.rocksdb_get_column_family_metadata
import rocksdb.rocksdb_get_default_column_family_handle
import rocksdb.rocksdb_get_latest_sequence_number
import rocksdb.rocksdb_get_pinned
import rocksdb.rocksdb_get_pinned_cf
import rocksdb.rocksdb_free
import rocksdb.rocksdb_ingest_external_file
import rocksdb.rocksdb_ingest_external_file_cf
import rocksdb.rocksdb_iter_destroy
import rocksdb.rocksdb_key_may_exist
import rocksdb.rocksdb_key_may_exist_cf
import rocksdb.rocksdb_level_metadata_destroy
import rocksdb.rocksdb_level_metadata_get_file_count
import rocksdb.rocksdb_level_metadata_get_level
import rocksdb.rocksdb_level_metadata_get_size
import rocksdb.rocksdb_level_metadata_get_sst_file_metadata
import rocksdb.rocksdb_list_column_families_with_lengths
import rocksdb.rocksdb_list_column_families_with_lengths_destroy
import rocksdb.rocksdb_livefiles
import rocksdb.rocksdb_livefiles_column_family_name_with_length
import rocksdb.rocksdb_livefiles_count
import rocksdb.rocksdb_livefiles_destroy
import rocksdb.rocksdb_livefiles_largestkey
import rocksdb.rocksdb_livefiles_level
import rocksdb.rocksdb_livefiles_name
import rocksdb.rocksdb_livefiles_path
import rocksdb.rocksdb_livefiles_size
import rocksdb.rocksdb_livefiles_smallestkey
import rocksdb.rocksdb_merge
import rocksdb.rocksdb_merge_cf
import rocksdb.rocksdb_multi_get
import rocksdb.rocksdb_multi_get_cf
import rocksdb.rocksdb_property_int
import rocksdb.rocksdb_property_int_aggregated
import rocksdb.rocksdb_property_int_cf
import rocksdb.rocksdb_put
import rocksdb.rocksdb_put_cf
import rocksdb.rocksdb_pinnableslice_destroy
import rocksdb.rocksdb_pinnableslice_value
import rocksdb.rocksdb_sst_file_metadata_destroy
import rocksdb.rocksdb_sst_file_metadata_get_directory
import rocksdb.rocksdb_sst_file_metadata_get_relative_filename
import rocksdb.rocksdb_sst_file_metadata_get_size
import rocksdb.rocksdb_sst_file_metadata_get_smallestkey
import rocksdb.rocksdb_set_perf_level
import rocksdb.rocksdb_write
import rocksdb.rocksdb_try_catch_up_with_primary
import kotlin.experimental.ExperimentalNativeApi
import kotlin.math.min

private val defaultColumnFamilyName = "default".encodeToByteArray()
actual val defaultColumnFamily: ByteArray get() = defaultColumnFamilyName.copyOf()
actual val rocksDBNotFound = -1

private inline fun <T> CPointer<rocksdb_pinnableslice_t>.usePinnedSlice(block: (CPointer<rocksdb_pinnableslice_t>) -> T): T {
    try {
        return block(this)
    } finally {
        rocksdb_pinnableslice_destroy(this)
    }
}

private fun CPointer<rocksdb_pinnableslice_t>.toByteArray(): ByteArray = memScoped {
    val valueLength = alloc<size_tVar>()
    val value = rocksdb_pinnableslice_value(this@toByteArray, valueLength.ptr)
    if (valueLength.value == 0.asSizeT()) {
        ByteArray(0)
    } else {
        requireNotNull(value) {
            "RocksDB returned null pinned value for ${valueLength.value} bytes."
        }.toByteArray(valueLength.value)
    }
}

private fun ByteArray.checkOutputBounds(offset: Int, maxLength: Int) {
    val arraySize = size
    if (offset < 0 || maxLength < 0 || offset > arraySize - maxLength) {
        throw IndexOutOfBoundsException("offset=$offset, length=$maxLength, array size=$arraySize")
    }
}

private fun CPointer<rocksdb_pinnableslice_t>.copyTo(value: ByteArray, offset: Int = 0, maxLength: Int = value.size): Int = memScoped {
    val valueLength = alloc<size_tVar>()
    val pointer = rocksdb_pinnableslice_value(this@copyTo, valueLength.ptr)
    val length = sizeTToInt(valueLength.value, "RocksDB value")
    val copyLength = min(length, maxLength)
    if (copyLength > 0) {
        val source = requireNotNull(pointer) {
            "RocksDB returned null pinned value for ${valueLength.value} bytes."
        }
        value.usePinned { pinned ->
            memcpy(pinned.addressOf(offset), source, copyLength.asSizeT())
        }
    }
    return@memScoped length
}

private fun Holder<ByteArray>?.setKeyMayExistValue(
    valueFound: UByte,
    value: CPointer<ByteVar>?,
    valueLength: size_tVar,
) {
    this ?: return
    if (!valueFound.toBoolean()) {
        setValue(null)
        return
    }
    val length = valueLength.value
    setValue(
        if (length == 0.asSizeT()) {
            ByteArray(0)
        } else {
            requireNotNull(value) {
                "RocksDB reported a key-may-exist value with $length bytes but returned null."
            }.toByteArray(length)
        }
    )
}

private fun checkPropertyName(property: String) {
    if ('\u0000' in property) throw unknownProperty(property)
}

private fun unknownProperty(property: String) =
    RocksDBException(Status(StatusCode.NotFound, StatusSubCode.None, "Unknown RocksDB property: $property"))

internal inline fun <T> withPinnedReadKeys(
    keys: List<ByteArray>,
    emptyKeyPointer: CPointer<ByteVar>,
    pointers: CPointer<CPointerVar<ByteVar>>,
    sizes: CPointer<size_tVar>,
    block: () -> T
): T {
    val pinnedKeys = ArrayList<kotlinx.cinterop.Pinned<ByteArray>>(keys.size)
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

private fun freePropertyMapEntries(
    entries: CPointer<CPointerVar<ByteVar>>,
    pointerCount: Int,
) {
    repeat(pointerCount) { index ->
        entries[index]?.let { rocksdb_free(it) }
    }
    rocksdb_free(entries)
}

private fun propertyMapPointerCount(numEntriesValue: size_t): Int {
    val numEntries = sizeTToInt(numEntriesValue, "property map entry count")
    if (numEntries > Int.MAX_VALUE / 2) {
        throw IllegalStateException("property map entry count is too large to release safely: $numEntries entries")
    }
    return numEntries * 2
}

private fun releaseInvalidPropertyMapEntries(
    entries: CPointer<CPointerVar<ByteVar>>,
    numEntriesValue: size_t,
) {
    val pointerCount = try {
        propertyMapPointerCount(numEntriesValue)
    } catch (throwable: Throwable) {
        rocksdb_free(entries)
        throw throwable
    }
    freePropertyMapEntries(entries, pointerCount)
}

internal inline fun createColumnFamilyHandle(
    crossinline create: (CValuesRef<CPointerVar<ByteVar>>) -> CPointer<rocksdb_column_family_handle_t>?,
): ColumnFamilyHandle = memScoped {
    val errorRef = alloc<CPointerVar<ByteVar>>()
    errorRef.value = null
    val handle = try {
        create(errorRef.ptr)
    } catch (throwable: Throwable) {
        throw consumeRocksDBError(errorRef) ?: throwable
    }

    // RocksDB's C create-column-family APIs allocate their handle wrapper before
    // calling DB::CreateColumnFamily. On error the returned wrapper may contain
    // an invalid rep, so do not pass an error result to the public destroy API.
    checkAndThrowRocksDBError(errorRef)
    val validHandle = requireNotNull(handle) { "RocksDB returned a null column family handle" }
    try {
        ColumnFamilyHandle(validHandle)
    } catch (throwable: Throwable) {
        rocksdb.rocksdb_column_family_handle_destroy(validHandle)
        throw throwable
    }
}

internal class NativeDatabaseIdentity {
    val lifecycleGuard = NativeLifecycleGuard()
    // The optimistic base view and its owning DB use the same native comparators.
    val ownedComparators = mutableListOf<AbstractComparator>()
    var fileTraceSession: TraceSession? = null
}

actual open class RocksDB
internal constructor(
    internal val native: CPointer<rocksdb_t>,
    ownedComparators: List<AbstractComparator> = emptyList(),
    retainedReferences: List<Any> = emptyList(),
    internal val databaseIdentity: NativeDatabaseIdentity = NativeDatabaseIdentity(),
    private val closesDatabase: Boolean = true,
)
    : RocksObject() {
    private val defaultReadOptions = ReadOptions()
    private val defaultWriteOptions = WriteOptions()
    private val ownedComparators = databaseIdentity.ownedComparators.also { it.addAll(ownedComparators) }
    private val retainedReferences = retainedReferences.toMutableList()
    private val borrowedIterators = mutableSetOf<RocksIterator>()
    private val borrowedTransactionLogIterators = mutableSetOf<WalIterator>()
    private val borrowedSnapshots = mutableSetOf<Snapshot>()
    private val checkpoints = mutableSetOf<Checkpoint>()
    private val columnFamilyHandles = mutableSetOf<ColumnFamilyHandle>()
    actual fun setDBOptions(options: MutableDBOptions) = applyMutableDBOptions(options)

    actual fun setOptions(options: MutableColumnFamilyOptions) = applyMutableColumnFamilyOptions(null, options)

    actual fun setOptions(columnFamilyHandle: ColumnFamilyHandle?, options: MutableColumnFamilyOptions) =
        applyMutableColumnFamilyOptions(columnFamilyHandle, options)

    actual fun keyExists(key: ByteArray): Boolean = exactKeyExists(null, defaultReadOptions, key, 0, key.size)
    actual fun keyExists(key: ByteArray, offset: Int, len: Int): Boolean = exactKeyExists(null, defaultReadOptions, key, offset, len)
    actual fun keyExists(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray): Boolean =
        exactKeyExists(columnFamilyHandle, defaultReadOptions, key, 0, key.size)
    actual fun keyExists(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray, offset: Int, len: Int): Boolean =
        exactKeyExists(columnFamilyHandle, defaultReadOptions, key, offset, len)
    actual fun keyExists(readOptions: ReadOptions, key: ByteArray): Boolean = exactKeyExists(null, readOptions, key, 0, key.size)
    actual fun keyExists(readOptions: ReadOptions, key: ByteArray, offset: Int, len: Int): Boolean =
        exactKeyExists(null, readOptions, key, offset, len)
    actual fun keyExists(columnFamilyHandle: ColumnFamilyHandle, readOptions: ReadOptions, key: ByteArray): Boolean =
        exactKeyExists(columnFamilyHandle, readOptions, key, 0, key.size)
    actual fun keyExists(columnFamilyHandle: ColumnFamilyHandle, readOptions: ReadOptions, key: ByteArray, offset: Int, len: Int): Boolean =
        exactKeyExists(columnFamilyHandle, readOptions, key, offset, len)

    private fun exactKeyExists(
        columnFamilyHandle: ColumnFamilyHandle?, readOptions: ReadOptions,
        key: ByteArray, offset: Int, len: Int,
    ): Boolean = withLifecycleLock {
        checkOpenForRead(readOptions)
        columnFamilyHandle?.let(::checkOpenColumnFamily)
        memScoped {
            // Read into a native pinnable slice to avoid copying a potentially large value to Kotlin.
            val bytes = byteArrayToCPointer(key, offset, len)
            readKeyExists(columnFamilyHandle, readOptions, bytes, len)
        }
    }

    internal fun exactKeyExistsWithBuffer(
        columnFamily: ColumnFamilyHandle?, readOptions: ReadOptions?, key: ByteBuffer,
    ): Boolean = withLifecycleLock {
        val read = readOptions ?: defaultReadOptions
        checkOpenForRead(read)
        columnFamily?.let(::checkOpenColumnFamily)
        readKeyExists(columnFamily, read, requireNotNull(key.pointer() + key.position), key.remaining())
    }

    internal fun keyMayExistWithBuffer(
        columnFamily: ColumnFamilyHandle?, readOptions: ReadOptions?, key: ByteBuffer,
    ): Boolean = withLifecycleLock {
        val read = readOptions ?: defaultReadOptions
        checkOpenForRead(read)
        columnFamily?.let(::checkOpenColumnFamily)
        val bytes = requireNotNull(key.pointer() + key.position)
        val size = key.remaining().asSizeT()
        if (columnFamily == null) {
            rocksdb_key_may_exist(native, read.native, bytes, size, null, null, null, 0.asSizeT(), null)
        } else {
            rocksdb_key_may_exist_cf(native, read.native, columnFamily.native, bytes, size, null, null, null, 0.asSizeT(), null)
        }.toBoolean()
    }

    private fun readKeyExists(
        columnFamily: ColumnFamilyHandle?, readOptions: ReadOptions, bytes: CPointer<ByteVar>, len: Int,
    ): Boolean {
        val pinned = wrapWithNullErrorThrower { error ->
            if (columnFamily == null) {
                rocksdb_get_pinned(native, readOptions.native, bytes, len.asSizeT(), error)
            } else {
                rocksdb_get_pinned_cf(native, readOptions.native, columnFamily.native, bytes, len.asSizeT(), error)
            }
        } ?: return false
        rocksdb_pinnableslice_destroy(pinned)
        return true
    }

    actual fun singleDelete(key: ByteArray) = singleDelete(defaultWriteOptions, key)
    actual fun singleDelete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) =
        singleDelete(columnFamilyHandle, defaultWriteOptions, key)
    actual fun singleDelete(writeOpt: WriteOptions, key: ByteArray) = withLifecycleLock {
        checkOpenForWrite(writeOpt)
        wrapWithErrorThrower { error ->
            key.usePointer { pointer ->
                rocksdb.rocksdb_singledelete(native, writeOpt.native, pointer, key.size.asSizeT(), error)
            }
        }
    }
    actual fun singleDelete(columnFamilyHandle: ColumnFamilyHandle, writeOpt: WriteOptions, key: ByteArray) = withLifecycleLock {
        checkOpenForWrite(writeOpt)
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            key.usePointer { pointer ->
                rocksdb.rocksdb_singledelete_cf(native, writeOpt.native, columnFamilyHandle.native, pointer, key.size.asSizeT(), error)
            }
        }
    }

    actual fun abortAllCompactions() = withLifecycleLock {
        checkOwningHandle()
        rocksdb.rocksdb_abort_all_compactions(native)
    }
    actual fun resumeAllCompactions() = withLifecycleLock {
        checkOwningHandle()
        rocksdb.rocksdb_resume_all_compactions(native)
    }

    internal fun checkOpenForRead(readOptions: ReadOptions = defaultReadOptions) {
        checkOwningHandle()
        readOptions.checkOpenForRead(this)
    }

    private fun checkOpenForWrite(writeOptions: WriteOptions = defaultWriteOptions) {
        checkOwningHandle()
        writeOptions.checkOwningHandle()
    }

    internal fun checkOpenColumnFamily(columnFamilyHandle: ColumnFamilyHandle) {
        columnFamilyHandle.checkOpenForDatabase(this)
    }

    actual fun getName(): String {
        checkOpenHandle()
        val name = rocksdb.rocksdb_get_name(native) ?: return ""
        return try {
            name.toKString()
        } finally {
            rocksdb_free(name)
        }
    }

    actual override fun close() {
        withLifecycleLock {
            if (!isOwningHandle()) return@withLifecycleLock
            var traceFailure: Throwable? = null
            try {
                databaseIdentity.fileTraceSession
                    ?.takeIf { closesDatabase || it.db === this }
                    ?.closeFromOwner()
            } catch (error: Throwable) {
                traceFailure = error
            }
            if (tryClose()) {
                closeBorrowedDatabasesAndTransactions()
                invalidateBorrowedIterators()
                invalidateBorrowedTransactionLogIterators()
                releaseBorrowedSnapshotsLocked()
                checkpoints.toList().forEach { it.close() }
                invalidateColumnFamilyHandles()
                closeDefaultReferences()
                closeNativeDatabase()
                if (closesDatabase) closeOwnedComparators()
                clearRetainedReferences()
            }
            traceFailure?.let { throw it }
        }
    }

    actual fun isClosed(): Boolean = !isOwningHandle()

    protected open fun closeBorrowedDatabasesAndTransactions() = Unit

    protected open fun closeNativeDatabase() {
        rocksdb_close(native)
    }

    internal fun <T> withLifecycleLock(block: () -> T): T = databaseIdentity.lifecycleGuard.withLock(block)

    internal fun unregisterBorrowedIterator(iterator: RocksIterator) {
        withLifecycleLock { borrowedIterators.remove(iterator) }
    }

    internal fun registerBorrowedIterator(iterator: RocksIterator) {
        withLifecycleLock { borrowedIterators.add(iterator) }
    }

    private fun borrowIterator(iterator: RocksIterator): RocksIterator =
        iterator.also(borrowedIterators::add)

    internal fun unregisterBorrowedTransactionLogIterator(iterator: WalIterator) {
        withLifecycleLock { borrowedTransactionLogIterators.remove(iterator) }
    }

    internal fun registerBorrowedTransactionLogIterator(iterator: TransactionLogIterator) {
        withLifecycleLock { borrowedTransactionLogIterators.add(iterator) }
    }

    private fun borrowTransactionLogIterator(iterator: TransactionLogIterator): TransactionLogIterator =
        iterator.also(borrowedTransactionLogIterators::add)

    internal fun registerBorrowedSnapshot(snapshot: Snapshot) {
        withLifecycleLock { borrowedSnapshots.add(snapshot) }
    }

    internal fun registerCheckpoint(checkpoint: Checkpoint): Checkpoint =
        checkpoint.also { checkpoints += it }

    internal fun unregisterCheckpoint(checkpoint: Checkpoint) {
        checkpoints -= checkpoint
    }

    protected fun invalidateBorrowedIterators() {
        if (borrowedIterators.isEmpty()) return
        val iterators = borrowedIterators.toList()
        borrowedIterators.clear()
        iterators.forEach { it.invalidateFromOwner() }
    }

    protected fun invalidateBorrowedTransactionLogIterators() {
        if (borrowedTransactionLogIterators.isEmpty()) return
        val iterators = borrowedTransactionLogIterators.toList()
        borrowedTransactionLogIterators.clear()
        iterators.forEach { it.invalidateFromOwner() }
    }

    protected fun releaseBorrowedSnapshots() {
        withLifecycleLock {
            releaseBorrowedSnapshotsLocked()
        }
    }

    protected fun releaseBorrowedSnapshotsLocked() {
        if (borrowedSnapshots.isEmpty()) return
        val snapshots = borrowedSnapshots.toList()
        borrowedSnapshots.clear()
        snapshots.forEach { it.invalidateFromOwner(this) }
    }

    internal fun registerColumnFamilyHandle(handle: ColumnFamilyHandle): ColumnFamilyHandle {
        return withLifecycleLock {
            columnFamilyHandles += handle
            handle.attachTo(this)
        }
    }

    internal fun unregisterColumnFamilyHandle(handle: ColumnFamilyHandle) {
        withLifecycleLock { columnFamilyHandles.remove(handle) }
    }

    protected fun invalidateColumnFamilyHandles() {
        if (columnFamilyHandles.isEmpty()) return
        val handles = columnFamilyHandles.toList()
        columnFamilyHandles.clear()
        handles.forEach { it.invalidateFromOwner() }
    }

    protected fun closeDefaultReferences() {
        defaultReadOptions.close()
        defaultWriteOptions.close()
    }

    protected fun closeOwnedComparators() {
        ownedComparators.forEach { it.closeFromOptions() }
        ownedComparators.clear()
    }

    protected fun clearRetainedReferences() {
        retainedReferences.clear()
    }

    protected fun retainOwnedComparator(comparator: AbstractComparator) {
        ownedComparators += comparator
    }

    internal fun retainComparatorsForBatch(batchComparators: MutableMap<CPointer<rocksdb_comparator_t>, AbstractComparator>) {
        for (comparator in ownedComparators) {
            val handle = comparator.native
            if (handle !in batchComparators) {
                batchComparators[handle] = comparator
                try {
                    comparator.retainNativeOwner()
                } catch (failure: Throwable) {
                    batchComparators.remove(handle)
                    throw failure
                }
            }
        }
    }

    internal fun retainNativeReferences(references: List<Any>) {
        retainedReferences.addAll(references)
    }

    internal fun closeNonOwningReferences() {
        if (tryCloseBorrowed()) {
            closeDefaultReferences()
            clearRetainedReferences()
        }
    }

    actual open fun closeE() {
        this.close()
    }

    /** Raw calls that a transaction database redirects through its own handle. */
    internal open fun nativeCreateColumnFamily(
        options: ColumnFamilyOptions, name: ByteArray, error: CValuesRef<CPointerVar<ByteVar>>
    ): CPointer<rocksdb_column_family_handle_t>? = memScoped {
        rocksdb_create_column_family_with_length(
            native, options.native, columnFamilyNameToCString(name), name.size.asSizeT(), error
        )
    }

    internal open fun nativeCreateColumnFamilyWithImport(
        options: ColumnFamilyOptions, name: ByteArray, importOptions: ImportColumnFamilyOptions,
        metadata: ExportImportFilesMetaData, error: CValuesRef<CPointerVar<ByteVar>>
    ): CPointer<rocksdb_column_family_handle_t>? = memScoped {
        rocksdb_create_column_family_with_import_and_length(
            native, options.native, columnFamilyNameToCString(name), name.size.asSizeT(),
            importOptions.native, metadata.native, error
        )
    }

    internal open fun nativeCreateColumnFamilyWithImportList(
        options: ColumnFamilyOptions, name: ByteArray, importOptions: ImportColumnFamilyOptions,
        metadata: List<ExportImportFilesMetaData>, error: CValuesRef<CPointerVar<ByteVar>>
    ): CPointer<rocksdb_column_family_handle_t>? = memScoped {
        val metadataArray = allocArray<CPointerVar<rocksdb_export_import_files_metadata_t>>(metadata.size)
        metadata.forEachIndexed { index, item -> metadataArray[index] = item.native }
        rocksdb_create_column_family_with_import_list(
            native, options.native, columnFamilyNameToCString(name), name.size.asSizeT(),
            importOptions.native, metadataArray, metadata.size.asSizeT(), error
        )
    }

    internal open fun nativeDropColumnFamily(
        handle: ColumnFamilyHandle, error: CValuesRef<CPointerVar<ByteVar>>
    ) = rocksdb_drop_column_family(native, handle.native, error)

    internal open fun nativeDropColumnFamilies(
        handles: List<ColumnFamilyHandle>, error: CValuesRef<CPointerVar<ByteVar>>
    ) = memScoped {
        val nativeHandles = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(handles.size)
        handles.forEachIndexed { index, handle -> nativeHandles[index] = handle.native }
        rocksdb.rocksdb_drop_column_families(native, nativeHandles, handles.size.asSizeT(), error)
    }

    internal open fun nativePut(
        options: WriteOptions, columnFamily: ColumnFamilyHandle?, key: CPointer<ByteVar>, keyLength: Int,
        value: CPointer<ByteVar>, valueLength: Int, error: CValuesRef<CPointerVar<ByteVar>>
    ) {
        if (columnFamily == null) {
            rocksdb_put(native, options.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        } else {
            rocksdb_put_cf(native, options.native, columnFamily.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        }
    }

    internal open fun nativeDelete(
        options: WriteOptions, columnFamily: ColumnFamilyHandle?, key: CPointer<ByteVar>, keyLength: Int,
        error: CValuesRef<CPointerVar<ByteVar>>
    ) {
        if (columnFamily == null) {
            rocksdb_delete(native, options.native, key, keyLength.asSizeT(), error)
        } else {
            rocksdb_delete_cf(native, options.native, columnFamily.native, key, keyLength.asSizeT(), error)
        }
    }

    internal open fun nativeMerge(
        options: WriteOptions, columnFamily: ColumnFamilyHandle?, key: CPointer<ByteVar>, keyLength: Int,
        value: CPointer<ByteVar>, valueLength: Int, error: CValuesRef<CPointerVar<ByteVar>>
    ) {
        if (columnFamily == null) {
            rocksdb_merge(native, options.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        } else {
            rocksdb_merge_cf(native, options.native, columnFamily.native, key, keyLength.asSizeT(), value, valueLength.asSizeT(), error)
        }
    }

    internal open fun nativeWrite(
        options: WriteOptions, updates: WriteBatch, error: CValuesRef<CPointerVar<ByteVar>>
    ) = rocksdb_write(native, options.native, updates.native, error)

    actual fun createColumnFamily(columnFamilyDescriptor: ColumnFamilyDescriptor): ColumnFamilyHandle =
        withLifecycleLock {
            checkOwningHandle()
            columnFamilyDescriptor.getOptions().checkOpenForDescriptor()
            val handle = createColumnFamilyHandle { error ->
                nativeCreateColumnFamily(columnFamilyDescriptor.getOptions(), columnFamilyDescriptor.getName(), error)
            }
            try {
                columnFamilyDescriptor.getOptions().retainComparator()?.let {
                    retainOwnedComparator(it)
                }
                retainNativeReferences(columnFamilyDescriptor.getOptions().retainedNativeReferences())
            } catch (throwable: Throwable) {
                handle.close()
                throw throwable
            }
            registerColumnFamilyHandle(handle)
        }

    actual fun createColumnFamilyWithImport(
        columnFamilyDescriptor: ColumnFamilyDescriptor,
        importColumnFamilyOptions: ImportColumnFamilyOptions,
        metadata: ExportImportFilesMetaData
    ): ColumnFamilyHandle {
        return withLifecycleLock {
            checkOwningHandle()
            columnFamilyDescriptor.getOptions().checkOpenForDescriptor()
            importColumnFamilyOptions.checkOwningHandle()
            metadata.checkOwningHandle()
            val handle = createColumnFamilyHandle { error ->
                nativeCreateColumnFamilyWithImport(
                    columnFamilyDescriptor.getOptions(), columnFamilyDescriptor.getName(), importColumnFamilyOptions, metadata, error
                )
            }
            try {
                columnFamilyDescriptor.getOptions().retainComparator()?.let {
                    retainOwnedComparator(it)
                }
                retainNativeReferences(columnFamilyDescriptor.getOptions().retainedNativeReferences())
            } catch (throwable: Throwable) {
                handle.close()
                throw throwable
            }
            registerColumnFamilyHandle(handle)
        }
    }

    actual fun createColumnFamilyWithImport(
        columnFamilyDescriptor: ColumnFamilyDescriptor,
        importColumnFamilyOptions: ImportColumnFamilyOptions,
        metadata: List<ExportImportFilesMetaData>
    ): ColumnFamilyHandle {
        return withLifecycleLock {
            require(metadata.isNotEmpty()) { "metadata must not be empty" }
            checkOwningHandle()
            columnFamilyDescriptor.getOptions().checkOpenForDescriptor()
            importColumnFamilyOptions.checkOwningHandle()
            metadata.forEach { it.checkOwningHandle() }
            val handle = createColumnFamilyHandle { error ->
                nativeCreateColumnFamilyWithImportList(
                    columnFamilyDescriptor.getOptions(), columnFamilyDescriptor.getName(), importColumnFamilyOptions, metadata, error
                )
            }
            try {
                columnFamilyDescriptor.getOptions().retainComparator()?.let {
                    retainOwnedComparator(it)
                }
                retainNativeReferences(columnFamilyDescriptor.getOptions().retainedNativeReferences())
            } catch (throwable: Throwable) {
                handle.close()
                throw throwable
            }
            registerColumnFamilyHandle(handle)
        }
    }

    actual fun createColumnFamilies(
        columnFamilyOptions: ColumnFamilyOptions,
        columnFamilyNames: List<ByteArray>
    ): List<ColumnFamilyHandle> {
        return withLifecycleLock {
            checkOwningHandle()
            columnFamilyOptions.checkOpenForDescriptor()
            val createdHandles = mutableListOf<ColumnFamilyHandle>()
            try {
                for (name in columnFamilyNames) {
                    createdHandles += registerColumnFamilyHandle(createColumnFamilyHandle { error ->
                        nativeCreateColumnFamily(columnFamilyOptions, name, error)
                    })
                }
                columnFamilyOptions.retainComparator()?.let {
                    retainOwnedComparator(it)
                }
                retainNativeReferences(columnFamilyOptions.retainedNativeReferences())
                createdHandles.toList()
            } catch (throwable: Throwable) {
                if (createdHandles.isNotEmpty()) {
                    columnFamilyOptions.retainComparator()?.let {
                        retainOwnedComparator(it)
                    }
                }
                createdHandles.forEach { it.close() }
                throw throwable
            }
        }
    }

    actual fun createColumnFamilies(columnFamilyDescriptors: List<ColumnFamilyDescriptor>): List<ColumnFamilyHandle> {
        return withLifecycleLock {
            checkOwningHandle()
            columnFamilyDescriptors.forEach { it.getOptions().checkOpenForDescriptor() }
            val createdHandles = mutableListOf<ColumnFamilyHandle>()
            try {
                for (descriptor in columnFamilyDescriptors) {
                    createdHandles += registerColumnFamilyHandle(createColumnFamilyHandle { error ->
                        nativeCreateColumnFamily(descriptor.getOptions(), descriptor.getName(), error)
                    })
                }
                for (descriptor in columnFamilyDescriptors) {
                    descriptor.getOptions().retainComparator()?.let {
                        retainOwnedComparator(it)
                    }
                    retainNativeReferences(descriptor.getOptions().retainedNativeReferences())
                }
                createdHandles.toList()
            } catch (throwable: Throwable) {
                for (index in createdHandles.indices) {
                    columnFamilyDescriptors[index].getOptions().retainComparator()?.let {
                        retainOwnedComparator(it)
                    }
                }
                createdHandles.forEach { it.close() }
                throw throwable
            }
        }
    }

    actual fun dropColumnFamily(columnFamilyHandle: ColumnFamilyHandle) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            nativeDropColumnFamily(columnFamilyHandle, error)
        }
    }

    actual fun dropColumnFamilies(columnFamilies: List<ColumnFamilyHandle>) {
        if (columnFamilies.isEmpty()) return
        checkOwningHandle()
        columnFamilies.forEach(::checkOpenColumnFamily)
        wrapWithErrorThrower { error ->
            nativeDropColumnFamilies(columnFamilies, error)
        }
    }

    actual fun put(key: ByteArray, value: ByteArray) {
        checkOpenForWrite()
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                nativePut(defaultWriteOptions, null, keyPointer, key.size, valuePointer, value.size, error)
            }
        }
    }

    actual fun put(
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        checkOpenForWrite()
        wrapWithErrorThrower { error ->
            memScoped {
                nativePut(defaultWriteOptions, null, byteArrayToCPointer(key, offset, len), len, byteArrayToCPointer(value, vOffset, vLen), vLen, error)
            }
        }
    }

    actual fun put(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        value: ByteArray
    ) {
        checkOpenForWrite()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                nativePut(defaultWriteOptions, columnFamilyHandle, keyPointer, key.size, valuePointer, value.size, error)
            }
        }
    }

    actual fun put(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        put(columnFamilyHandle, defaultWriteOptions, key, offset, len, value, vOffset, vLen)
    }

    actual fun put(writeOpts: WriteOptions, key: ByteArray, value: ByteArray) {
        checkOpenForWrite(writeOpts)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                nativePut(writeOpts, null, keyPointer, key.size, valuePointer, value.size, error)
            }
        }
    }

    actual fun put(
        writeOpts: WriteOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        checkOpenForWrite(writeOpts)
        wrapWithErrorThrower { error ->
            memScoped {
                nativePut(writeOpts, null, byteArrayToCPointer(key, offset, len), len, byteArrayToCPointer(value, vOffset, vLen), vLen, error)
            }
        }
    }

    actual fun put(
        columnFamilyHandle: ColumnFamilyHandle,
        writeOpts: WriteOptions,
        key: ByteArray,
        value: ByteArray
    ) {
        checkOpenForWrite(writeOpts)
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                nativePut(writeOpts, columnFamilyHandle, keyPointer, key.size, valuePointer, value.size, error)
            }
        }
    }

    actual fun put(
        columnFamilyHandle: ColumnFamilyHandle,
        writeOpts: WriteOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        checkOpenForWrite(writeOpts)
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            memScoped {
                nativePut(writeOpts, columnFamilyHandle, byteArrayToCPointer(key, offset, len), len, byteArrayToCPointer(value, vOffset, vLen), vLen, error)
            }
        }
    }

    actual fun delete(key: ByteArray) {
        delete(defaultWriteOptions, key)
    }

    actual fun delete(key: ByteArray, offset: Int, len: Int) {
        delete(defaultWriteOptions, key, offset, len)
    }

    actual fun delete(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray) {
        delete(columnFamilyHandle, defaultWriteOptions, key)
    }

    actual fun delete(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        offset: Int,
        len: Int
    ) {
        delete(columnFamilyHandle, defaultWriteOptions, key, offset, len)
    }

    actual fun delete(writeOpt: WriteOptions, key: ByteArray) {
        checkOpenForWrite(writeOpt)
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                nativeDelete(writeOpt, null, keyPointer, key.size, error)
            }
        }
    }

    actual fun delete(
        writeOpt: WriteOptions,
        key: ByteArray,
        offset: Int,
        len: Int
    ) {
        checkOpenForWrite(writeOpt)
        wrapWithErrorThrower { error ->
            memScoped {
                nativeDelete(writeOpt, null, byteArrayToCPointer(key, offset, len), len, error)
            }
        }
    }

    actual fun delete(
        columnFamilyHandle: ColumnFamilyHandle,
        writeOpt: WriteOptions,
        key: ByteArray
    ) {
        checkOpenForWrite(writeOpt)
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            key.usePointer { keyPointer ->
                nativeDelete(writeOpt, columnFamilyHandle, keyPointer, key.size, error)
            }
        }
    }

    actual fun delete(
        columnFamilyHandle: ColumnFamilyHandle,
        writeOpt: WriteOptions,
        key: ByteArray,
        offset: Int,
        len: Int
    ) {
        checkOpenForWrite(writeOpt)
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            memScoped {
                nativeDelete(writeOpt, columnFamilyHandle, byteArrayToCPointer(key, offset, len), len, error)
            }
        }
    }

    actual fun deleteRange(beginKey: ByteArray, endKey: ByteArray) {
        deleteRange(defaultWriteOptions, beginKey, endKey)
    }

    actual fun deleteRange(
        columnFamilyHandle: ColumnFamilyHandle,
        beginKey: ByteArray,
        endKey: ByteArray
    ) {
        deleteRange(columnFamilyHandle, defaultWriteOptions, beginKey, endKey)
    }

    actual fun deleteRange(writeOpt: WriteOptions, beginKey: ByteArray, endKey: ByteArray) {
        checkOpenForWrite(writeOpt)
        wrapWithErrorThrower { error ->
            val default = rocksdb_get_default_column_family_handle(native)
            try {
                usePointers(beginKey, endKey) { beginPointer, endPointer ->
                    rocksdb_delete_range_cf(
                        db = native,
                        options = writeOpt.native,
                        column_family = default,
                        start_key = beginPointer,
                        start_key_len = beginKey.size.asSizeT(),
                        end_key = endPointer,
                        end_key_len = endKey.size.asSizeT(),
                        errptr = error,
                    )
                }
            } finally {
                rocksdb.rocksdb_column_family_handle_destroy(default)
            }
        }
    }

    actual fun deleteRange(
        columnFamilyHandle: ColumnFamilyHandle,
        writeOpt: WriteOptions,
        beginKey: ByteArray,
        endKey: ByteArray
    ) {
        checkOpenForWrite(writeOpt)
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(beginKey, endKey) { beginPointer, endPointer ->
                rocksdb_delete_range_cf(
                    db = native,
                    options = writeOpt.native,
                    column_family = columnFamilyHandle.native,
                    start_key = beginPointer,
                    start_key_len = beginKey.size.asSizeT(),
                    end_key = endPointer,
                    end_key_len = endKey.size.asSizeT(),
                    errptr = error,
                )
            }
        }
    }

    actual fun merge(key: ByteArray, value: ByteArray) {
        merge(defaultWriteOptions, key, value)
    }

    actual fun merge(
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        merge(defaultWriteOptions, key, offset, len, value, vOffset, vLen)
    }

    actual fun merge(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        value: ByteArray
    ) {
        merge(columnFamilyHandle, defaultWriteOptions, key, value)
    }

    actual fun merge(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        merge(columnFamilyHandle, defaultWriteOptions, key, offset, len, value, vOffset, vLen)
    }

    actual fun merge(writeOpts: WriteOptions, key: ByteArray, value: ByteArray) {
        checkOpenForWrite(writeOpts)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                nativeMerge(writeOpts, null, keyPointer, key.size, valuePointer, value.size, error)
            }
        }
    }

    actual fun merge(
        writeOpts: WriteOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        checkOpenForWrite(writeOpts)
        memScoped {
            wrapWithErrorThrower { error ->
                nativeMerge(writeOpts, null, byteArrayToCPointer(key, offset, len), len, byteArrayToCPointer(value, vOffset, vLen), vLen, error)
            }
        }
    }

    actual fun merge(
        columnFamilyHandle: ColumnFamilyHandle,
        writeOpts: WriteOptions,
        key: ByteArray,
        value: ByteArray
    ) {
        checkOpenForWrite(writeOpts)
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            usePointers(key, value) { keyPointer, valuePointer ->
                nativeMerge(writeOpts, columnFamilyHandle, keyPointer, key.size, valuePointer, value.size, error)
            }
        }
    }

    actual fun merge(
        columnFamilyHandle: ColumnFamilyHandle,
        writeOpts: WriteOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ) {
        checkOpenForWrite(writeOpts)
        checkOpenColumnFamily(columnFamilyHandle)
        memScoped {
            wrapWithErrorThrower { error ->
                nativeMerge(writeOpts, columnFamilyHandle, byteArrayToCPointer(key, offset, len), len, byteArrayToCPointer(value, vOffset, vLen), vLen, error)
            }
        }
    }

    actual fun write(writeOpts: WriteOptions, updates: WriteBatch) {
        checkOpenForWrite(writeOpts)
        updates.checkOpenHandle()
        wrapWithErrorThrower { error ->
            nativeWrite(writeOpts, updates, error)
        }
    }

    actual fun get(key: ByteArray, value: ByteArray): Int = wrapWithNullErrorThrower { error ->
        checkOpenForRead()
        val result = key.usePointer { keyPointer ->
            rocksdb_get_pinned(native, defaultReadOptions.native, keyPointer, key.size.asSizeT(), error)
        }
        result?.usePinnedSlice { it.copyTo(value) }
    } ?: rocksDBNotFound

    actual fun get(
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ): Int = get(defaultReadOptions, key, offset, len, value, vOffset, vLen)

    actual fun get(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        value: ByteArray
    ): Int =
        get(columnFamilyHandle, defaultReadOptions, key, value)

    actual fun get(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ): Int =
        get(columnFamilyHandle, defaultReadOptions, key, offset, len, value, vOffset, vLen)

    actual fun get(opt: ReadOptions, key: ByteArray, value: ByteArray): Int = wrapWithNullErrorThrower { error ->
        checkOpenForRead(opt)
        key.usePointer { keyPointer ->
            rocksdb_get_pinned(native, opt.native, keyPointer, key.size.asSizeT(), error)
                ?.usePinnedSlice { it.copyTo(value) }
        }
    } ?: rocksDBNotFound

    actual fun get(
        opt: ReadOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ): Int {
        checkOpenForRead(opt)
        value.checkOutputBounds(vOffset, vLen)
        memScoped {
            return wrapWithNullErrorThrower { error ->
                rocksdb_get_pinned(
                    native,
                    opt.native,
                    byteArrayToCPointer(key, offset, len),
                    len.asSizeT(),
                    error
                )?.usePinnedSlice { it.copyTo(value, vOffset, vLen) }
            } ?: rocksDBNotFound
        }
    }

    actual fun get(
        columnFamilyHandle: ColumnFamilyHandle,
        opt: ReadOptions,
        key: ByteArray,
        value: ByteArray
    ): Int {
        checkOpenForRead(opt)
        checkOpenColumnFamily(columnFamilyHandle)
        return wrapWithNullErrorThrower { error ->
            key.usePointer { keyPointer ->
                rocksdb_get_pinned_cf(
                    native,
                    opt.native,
                    columnFamilyHandle.native,
                    keyPointer,
                    key.size.asSizeT(),
                    error
                )?.usePinnedSlice { it.copyTo(value) }
            }
        } ?: rocksDBNotFound
    }

    actual fun get(
        columnFamilyHandle: ColumnFamilyHandle,
        opt: ReadOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        value: ByteArray,
        vOffset: Int,
        vLen: Int
    ): Int {
        checkOpenForRead(opt)
        checkOpenColumnFamily(columnFamilyHandle)
        value.checkOutputBounds(vOffset, vLen)
        memScoped {
            return wrapWithNullErrorThrower { error ->
                rocksdb_get_pinned_cf(
                    native,
                    opt.native,
                    columnFamilyHandle.native,
                    byteArrayToCPointer(key, offset, len),
                    len.asSizeT(),
                    error
                )?.usePinnedSlice { it.copyTo(value, vOffset, vLen) }
            } ?: rocksDBNotFound
        }
    }

    actual operator fun get(key: ByteArray): ByteArray? =
        get(defaultReadOptions, key)

    actual fun get(key: ByteArray, offset: Int, len: Int): ByteArray? =
        get(defaultReadOptions, key, offset, len)

    actual fun get(columnFamilyHandle: ColumnFamilyHandle, key: ByteArray): ByteArray? =
        get(columnFamilyHandle, defaultReadOptions, key)

    actual fun get(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        offset: Int,
        len: Int
    ): ByteArray? = get(columnFamilyHandle, defaultReadOptions, key, offset, len)

    actual fun get(opt: ReadOptions, key: ByteArray): ByteArray? =
        wrapWithNullErrorThrower { error ->
            checkOpenForRead(opt)
            val result = key.usePointer { keyPointer ->
                rocksdb_get_pinned(native, opt.native, keyPointer, key.size.asSizeT(), error)
            }
            result?.usePinnedSlice { it.toByteArray() }
        }

    actual fun get(
        opt: ReadOptions,
        key: ByteArray,
        offset: Int,
        len: Int
    ): ByteArray? = wrapWithNullErrorThrower { error ->
        checkOpenForRead(opt)
        memScoped {
            val result = rocksdb_get_pinned(
                native,
                opt.native,
                byteArrayToCPointer(key, offset, len),
                len.asSizeT(),
                error
            )

            result?.usePinnedSlice { it.toByteArray() }
        }
    }

    actual fun get(
        columnFamilyHandle: ColumnFamilyHandle,
        opt: ReadOptions,
        key: ByteArray
    ): ByteArray? = wrapWithNullErrorThrower { error ->
        checkOpenForRead(opt)
        checkOpenColumnFamily(columnFamilyHandle)
        val result = key.usePointer { keyPointer ->
            rocksdb_get_pinned_cf(
                native,
                opt.native,
                columnFamilyHandle.native,
                keyPointer,
                key.size.asSizeT(),
                error
            )
        }
        result?.usePinnedSlice { it.toByteArray() }
    }

    actual fun get(
        columnFamilyHandle: ColumnFamilyHandle,
        opt: ReadOptions,
        key: ByteArray,
        offset: Int,
        len: Int
    ): ByteArray? {
        checkOpenForRead(opt)
        checkOpenColumnFamily(columnFamilyHandle)
        return wrapWithNullErrorThrower { error ->
            memScoped {
                val result = rocksdb_get_pinned_cf(
                    native,
                    opt.native,
                    columnFamilyHandle.native,
                    byteArrayToCPointer(key, offset, len),
                    len.asSizeT(),
                    error
                )

                result?.usePinnedSlice { it.toByteArray() }
            }
        }
    }

    @Throws(RocksDBException::class)
    actual fun getWithMetadata(opt: ReadOptions, key: ByteArray): GetWithMetadataResult =
        readWithMetadata(null, opt, key)

    @Throws(RocksDBException::class)
    actual fun getWithMetadata(
        columnFamilyHandle: ColumnFamilyHandle,
        opt: ReadOptions,
        key: ByteArray,
    ): GetWithMetadataResult = readWithMetadata(columnFamilyHandle, opt, key)

    actual fun multiGetAsList(keys: List<ByteArray>): List<ByteArray?> =
        multiGetAsList(defaultReadOptions, keys)

    actual fun multiGetAsList(
        columnFamilyHandleList: List<ColumnFamilyHandle>,
        keys: List<ByteArray>
    ): List<ByteArray?> = multiGetAsList(defaultReadOptions, columnFamilyHandleList, keys)

    actual fun multiGetAsList(
        opt: ReadOptions,
        keys: List<ByteArray>
    ): List<ByteArray?> {
        checkOpenForRead(opt)
        if (keys.isEmpty()) return emptyList()

        return wrapWithMultiErrorThrower(keys.size) { error ->
            memScoped {
                val keyList = allocArray<CPointerVar<ByteVar>>(keys.size)
                val keyListSizes = allocArray<size_tVar>(keys.size)
                val emptyKeyPointer = allocArray<ByteVar>(1)

                val valueList = allocArray<CPointerVar<ByteVar>>(keys.size)
                val valueListSizes = allocArray<size_tVar>(keys.size)
                for (index in keys.indices) {
                    valueList[index] = null
                    valueListSizes[index] = 0u
                }

                withPinnedReadKeys(keys, emptyKeyPointer, keyList, keyListSizes) {
                    rocksdb_multi_get(
                        db = native,
                        options = opt.native,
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
                        valueList[index]?.let { rocksdb_free(it) }
                    }
                }
            }
        } ?: emptyList()
    }

    @OptIn(ExperimentalStdlibApi::class)
    actual fun multiGetAsList(
        opt: ReadOptions,
        columnFamilyHandleList: List<ColumnFamilyHandle>,
        keys: List<ByteArray>
    ): List<ByteArray?> {
        checkOpenForRead(opt)
        columnFamilyHandleList.forEach(::checkOpenColumnFamily)
        require(columnFamilyHandleList.size == keys.size) {
            "For each key there must be a related column family handle."
        }
        if (keys.isEmpty()) return emptyList()

        return wrapWithMultiErrorThrower(keys.size) { error ->
            memScoped {
                val columnFamilies = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(columnFamilyHandleList.size)
                columnFamilyHandleList.forEachIndexed { i, handle ->
                    columnFamilies[i] = handle.native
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

                withPinnedReadKeys(keys, emptyKeyPointer, keyList, keyListSizes) {
                    rocksdb_multi_get_cf(
                        db = native,
                        options = opt.native,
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
                        valueList[index]?.let { rocksdb_free(it) }
                    }
                }
            }
        } ?: emptyList()
    }

    actual fun keyMayExist(key: ByteArray, valueHolder: Holder<ByteArray>?): Boolean =
        keyMayExist(defaultReadOptions, key, valueHolder)

    actual fun keyMayExist(
        key: ByteArray,
        offset: Int,
        len: Int,
        valueHolder: Holder<ByteArray>?
    ): Boolean =
        keyMayExist(defaultReadOptions, key, offset, len, valueHolder)

    actual fun keyMayExist(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        valueHolder: Holder<ByteArray>?
    ): Boolean =
        keyMayExist(columnFamilyHandle, defaultReadOptions, key, valueHolder)

    actual fun keyMayExist(
        columnFamilyHandle: ColumnFamilyHandle,
        key: ByteArray,
        offset: Int,
        len: Int,
        valueHolder: Holder<ByteArray>?
    ): Boolean =
        keyMayExist(columnFamilyHandle, defaultReadOptions, key, offset, len, valueHolder)

    actual fun keyMayExist(
        readOptions: ReadOptions,
        key: ByteArray,
        valueHolder: Holder<ByteArray>?
    ): Boolean {
        checkOpenForRead(readOptions)
        memScoped {
            val value = alloc<CPointerVar<ByteVar>>()
            val valueLength = alloc<size_tVar>()
            val valueFound = alloc<UByteVar>()
            value.value = null
            val mayExist = key.usePointer { keyPointer ->
                rocksdb_key_may_exist(
                    native,
                    readOptions.native,
                    keyPointer,
                    key.size.asSizeT(),
                    value.ptr,
                    valueLength.ptr,
                    null,
                    0.asSizeT(),
                    valueFound.ptr,
                )
            }
            try {
                valueHolder.setKeyMayExistValue(valueFound.value, value.value, valueLength)
                return mayExist.toBoolean()
            } finally {
                value.value?.let { rocksdb_free(it) }
            }
        }
    }

    actual fun keyMayExist(
        readOptions: ReadOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        valueHolder: Holder<ByteArray>?
    ): Boolean {
        checkOpenForRead(readOptions)
        memScoped {
            val value = alloc<CPointerVar<ByteVar>>()
            val valueLength = alloc<size_tVar>()
            val valueFound = alloc<UByteVar>()
            value.value = null
            val mayExist = rocksdb_key_may_exist(
                native,
                readOptions.native,
                byteArrayToCPointer(key, offset, len),
                len.asSizeT(),
                value.ptr,
                valueLength.ptr,
                null,
                0.asSizeT(),
                valueFound.ptr,
            )
            try {
                valueHolder.setKeyMayExistValue(valueFound.value, value.value, valueLength)
                return mayExist.toBoolean()
            } finally {
                value.value?.let { rocksdb_free(it) }
            }
        }
    }

    actual fun keyMayExist(
        columnFamilyHandle: ColumnFamilyHandle,
        readOptions: ReadOptions,
        key: ByteArray,
        valueHolder: Holder<ByteArray>?
    ): Boolean {
        checkOpenForRead(readOptions)
        checkOpenColumnFamily(columnFamilyHandle)
        memScoped {
            val value = alloc<CPointerVar<ByteVar>>()
            val valueLength = alloc<size_tVar>()
            val valueFound = alloc<UByteVar>()
            value.value = null
            val mayExist = key.usePointer { keyPointer ->
                rocksdb_key_may_exist_cf(
                    native,
                    readOptions.native,
                    columnFamilyHandle.native,
                    keyPointer,
                    key.size.asSizeT(),
                    value.ptr,
                    valueLength.ptr,
                    null,
                    0.asSizeT(),
                    valueFound.ptr,
                )
            }
            try {
                valueHolder.setKeyMayExistValue(valueFound.value, value.value, valueLength)
                return mayExist > 0uL
            } finally {
                value.value?.let { rocksdb_free(it) }
            }
        }
    }

    actual fun keyMayExist(
        columnFamilyHandle: ColumnFamilyHandle,
        readOptions: ReadOptions,
        key: ByteArray,
        offset: Int,
        len: Int,
        valueHolder: Holder<ByteArray>?
    ): Boolean {
        checkOpenForRead(readOptions)
        checkOpenColumnFamily(columnFamilyHandle)
        memScoped {
            val value = alloc<CPointerVar<ByteVar>>()
            val valueLength = alloc<size_tVar>()
            val valueFound = alloc<UByteVar>()
            value.value = null
            val mayExist = rocksdb_key_may_exist_cf(
                native,
                readOptions.native,
                columnFamilyHandle.native,
                byteArrayToCPointer(key, offset, len),
                len.asSizeT(),
                value.ptr,
                valueLength.ptr,
                null,
                0.asSizeT(),
                valueFound.ptr,
            )
            try {
                valueHolder.setKeyMayExistValue(valueFound.value, value.value, valueLength)
                return mayExist > 0uL
            } finally {
                value.value?.let { rocksdb_free(it) }
            }
        }
    }

    actual fun newIterator(): RocksIterator = newIterator(defaultReadOptions)

    actual fun newIterator(readOptions: ReadOptions): RocksIterator =
        withLifecycleLock {
            checkOpenForRead(readOptions)
            borrowIterator(RocksIterator(
                requireNotNull(rocksdb_create_iterator(native, readOptions.native)) {
                    "RocksDB returned null iterator"
                },
                dbOwner = this,
                readOptionsDependencies = setOf(readOptions),
            ))
        }

    actual fun newIterator(columnFamilyHandle: ColumnFamilyHandle): RocksIterator =
        newIterator(columnFamilyHandle, defaultReadOptions)

    actual fun newIterator(
        columnFamilyHandle: ColumnFamilyHandle,
        readOptions: ReadOptions
    ): RocksIterator = withLifecycleLock {
        checkOpenForRead(readOptions)
        checkOpenColumnFamily(columnFamilyHandle)
        borrowIterator(RocksIterator(
            requireNotNull(rocksdb_create_iterator_cf(native, readOptions.native, columnFamilyHandle.native)) {
                "RocksDB returned null column-family iterator"
            },
            dbOwner = this,
            readOptionsDependencies = setOf(readOptions),
        ))
    }

    actual fun newIterators(columnFamilyHandleList: List<ColumnFamilyHandle>): List<RocksIterator> =
        newIterators(columnFamilyHandleList, defaultReadOptions)

    actual fun newIterators(
        columnFamilyHandleList: List<ColumnFamilyHandle>,
        readOptions: ReadOptions
    ): List<RocksIterator> = withLifecycleLock {
        memScoped {
            checkOpenForRead(readOptions)
            if (columnFamilyHandleList.isEmpty()) return@memScoped emptyList()

            val columnFamilies = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(columnFamilyHandleList.size)
            val nativeIterators = allocArray<CPointerVar<rocksdb_iterator_t>>(columnFamilyHandleList.size)
            columnFamilyHandleList.forEachIndexed { index, handle ->
                checkOpenColumnFamily(handle)
                columnFamilies[index] = handle.native
                nativeIterators[index] = null
            }

            Unit.wrapWithErrorThrower { error ->
                rocksdb_create_iterators(
                    db = native,
                    opts = readOptions.native,
                    column_families = columnFamilies,
                    iterators = nativeIterators,
                    size = columnFamilyHandleList.size.asSizeT(),
                    errptr = error,
                )
            }

            val nativePointers = ArrayList<CPointer<rocksdb_iterator_t>>(columnFamilyHandleList.size)
            for (index in columnFamilyHandleList.indices) {
                val nativeIterator = nativeIterators[index]
                if (nativeIterator == null) {
                    for (cleanupIndex in columnFamilyHandleList.indices) {
                        nativeIterators[cleanupIndex]?.let { rocksdb_iter_destroy(it) }
                    }
                    error("RocksDB returned null iterator at index $index")
                }
                nativePointers += nativeIterator
            }

            val wrappedIterators = ArrayList<RocksIterator>(nativePointers.size)
            var nextToWrap = 0
            try {
                for (nativeIterator in nativePointers) {
                    nextToWrap++
                    wrappedIterators += borrowIterator(RocksIterator(nativeIterator, dbOwner = this@RocksDB, readOptionsDependencies = setOf(readOptions)))
                }
                wrappedIterators
            } catch (throwable: Throwable) {
                wrappedIterators.forEach { it.close() }
                for (index in nextToWrap until nativePointers.size) {
                    rocksdb_iter_destroy(nativePointers[index])
                }
                throw throwable
            }
        }
    }

    actual fun getSnapshot(): Snapshot? {
        return withLifecycleLock {
            checkOwningHandle()
            rocksdb.rocksdb_create_snapshot(native)?.let { Snapshot(it, this) }
        }
    }

    actual fun releaseSnapshot(snapshot: Snapshot) {
        snapshot.releaseFrom(this)
    }

    internal fun releaseBorrowedSnapshot(snapshot: Snapshot) {
        withLifecycleLock {
            if (!snapshot.isOwningHandle()) return@withLifecycleLock
            require(borrowedSnapshots.remove(snapshot)) { "Snapshot belongs to a different owner." }
            snapshot.releaseFromOwner(this)
        }
    }

    actual fun getProperty(
        columnFamilyHandle: ColumnFamilyHandle,
        property: String
    ): String? {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        checkPropertyName(property)
        return rocksdb.rocksdb_property_value_cf(native, columnFamilyHandle.native, property)?.let { value ->
            try {
                value.toKString()
            } finally {
                rocksdb_free(value)
            }
        }
    }

    actual fun getProperty(property: String): String? {
        checkOpenHandle()
        checkPropertyName(property)
        return rocksdb.rocksdb_property_value(native, property)?.let { value ->
            try {
                value.toKString()
            } finally {
                rocksdb_free(value)
            }
        }
    }

    actual fun getMapProperty(property: String): Map<String, String> {
        checkOwningHandle()
        checkPropertyName(property)
        memScoped {
            val numEntriesPtr = alloc<size_tVar>()
            numEntriesPtr.value = 0.asSizeT()
            val entrySizesPtr = alloc<CPointerVar<size_tVar>>()
            entrySizesPtr.value = null

            val mapInArray = rocksdb.rocksdb_property_map_value(
                native,
                property,
                numEntriesPtr.ptr,
                entrySizesPtr.ptr,
            ) ?: throw unknownProperty(property)

            val entrySizes = entrySizesPtr.value ?: run {
                releaseInvalidPropertyMapEntries(mapInArray, numEntriesPtr.value)
                throw RocksDBException("RocksDB returned property map entries without entry sizes for $property")
            }

            var pointerCount = 0
            try {
                pointerCount = propertyMapPointerCount(numEntriesPtr.value)
                val numEntries = pointerCount / 2
                return buildMap {
                    repeat(numEntries) { i ->
                        val keyIndex = i * 2
                        val valueIndex = keyIndex + 1
                        val key = requireNotNull(mapInArray[keyIndex]) {
                            "RocksDB returned null property map key at index $i"
                        }
                            .readBytes(sizeTToInt(entrySizes[keyIndex], "property map key"))
                            .decodeToString()
                        val value = requireNotNull(mapInArray[valueIndex]) {
                            "RocksDB returned null property map value at index $i"
                        }
                            .readBytes(sizeTToInt(entrySizes[valueIndex], "property map value"))
                            .decodeToString()
                        put(key, value)
                    }
                }
            } finally {
                freePropertyMapEntries(mapInArray, pointerCount)
                rocksdb_free(entrySizes)
            }
        }
    }

    actual fun getMapProperty(
        columnFamilyHandle: ColumnFamilyHandle,
        property: String
    ): Map<String, String> {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        checkPropertyName(property)
        memScoped {
            val numEntriesPtr = alloc<size_tVar>()
            numEntriesPtr.value = 0.asSizeT()
            val entrySizesPtr = alloc<CPointerVar<size_tVar>>()
            entrySizesPtr.value = null

            val entriesPtr = rocksdb.rocksdb_property_map_value_cf(
                native,
                columnFamilyHandle.native,
                property,
                numEntriesPtr.ptr,
                entrySizesPtr.ptr,
            ) ?: throw unknownProperty(property)

            val entrySizes = entrySizesPtr.value ?: run {
                releaseInvalidPropertyMapEntries(entriesPtr, numEntriesPtr.value)
                throw RocksDBException("RocksDB returned property map entries without entry sizes for $property")
            }

            var pointerCount = 0
            try {
                pointerCount = propertyMapPointerCount(numEntriesPtr.value)
                return buildMap {
                    // Iterate through pairs (even indices are keys, odd indices are values)
                    for (i in 0 until pointerCount step 2) {
                        val key = requireNotNull(entriesPtr[i]) {
                            "RocksDB returned null property map key at index ${i / 2}"
                        }
                            .readBytes(sizeTToInt(entrySizes[i], "property map key"))
                            .decodeToString()
                        val value = requireNotNull(entriesPtr[i + 1]) {
                            "RocksDB returned null property map value at index ${i / 2}"
                        }
                            .readBytes(sizeTToInt(entrySizes[i + 1], "property map value"))
                            .decodeToString()
                        put(key, value)
                    }
                }
            } finally {
                freePropertyMapEntries(entriesPtr, pointerCount)
                rocksdb_free(entrySizes)
            }
        }
    }

    actual fun getLongProperty(property: String): Long {
        checkOpenHandle()
        checkPropertyName(property)
        memScoped {
            val outValue = alloc<uint64_tVar>()
            val result = rocksdb_property_int(
                native,
                property,
                outValue.ptr,
            )
            if (result != 0) {
                throw unknownProperty(property)
            }
            return outValue.value.toLong()
        }
    }

    actual fun getLongProperty(
        columnFamilyHandle: ColumnFamilyHandle,
        property: String
    ): Long {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        checkPropertyName(property)
        memScoped {
            val outValue = alloc<uint64_tVar>()
            val result = rocksdb_property_int_cf(
                native,
                columnFamilyHandle.native,
                property,
                outValue.ptr,
            )
            if (result != 0) {
                throw unknownProperty(property)
            }
            return outValue.value.toLong()
        }
    }

    actual fun getAggregatedLongProperty(property: String): Long {
        checkOpenHandle()
        checkPropertyName(property)
        return memScoped {
            val value = alloc<uint64_tVar>()
            if (rocksdb_property_int_aggregated(native, property, value.ptr) != 0) {
                throw unknownProperty(property)
            }
            value.value.toLong()
        }
    }

    actual fun resetStats() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_reset_stats(native, error)
        }
    }

    actual fun compactRange() = compactRangeInternal(null, null, null, null)

    actual fun compactRange(columnFamilyHandle: ColumnFamilyHandle) =
        compactRangeInternal(columnFamilyHandle, null, null, null)

    actual fun compactRange(begin: ByteArray, end: ByteArray) =
        compactRangeInternal(null, begin, end, null)

    actual fun compactRange(
        columnFamilyHandle: ColumnFamilyHandle,
        begin: ByteArray,
        end: ByteArray
    ) = compactRangeInternal(columnFamilyHandle, begin, end, null)

    actual fun compactRange(
        columnFamilyHandle: ColumnFamilyHandle?,
        begin: ByteArray?,
        end: ByteArray?,
        compactRangeOptions: CompactRangeOptions
    ) = compactRangeInternal(columnFamilyHandle, begin, end, compactRangeOptions)

    private fun compactRangeInternal(
        columnFamilyHandle: ColumnFamilyHandle?,
        begin: ByteArray?,
        end: ByteArray?,
        options: CompactRangeOptions?
    ) {
        checkOwningHandle()
        columnFamilyHandle?.let(::checkOpenColumnFamily)
        options?.checkOwningHandle()
        begin.useOptionalPointer { beginPointer ->
            end.useOptionalPointer { endPointer ->
                wrapWithErrorThrower { error ->
                    rocksdb_compact_range_checked(
                        native,
                        columnFamilyHandle?.native,
                        options?.native,
                        beginPointer,
                        (begin?.size ?: 0).asSizeT(),
                        endPointer,
                        (end?.size ?: 0).asSizeT(),
                        error,
                    )
                }
            }
        }
    }

    actual fun pauseBackgroundWork() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_pause_background_work(native, error)
        }
    }

    actual fun continueBackgroundWork() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_continue_background_work(native, error)
        }
    }

    actual fun cancelAllBackgroundWork(waitForExit: Boolean) {
        checkOwningHandle()
        rocksdb_cancel_all_background_work(native, waitForExit.toUByte())
    }

    actual fun enableAutoCompaction(columnFamilyHandles: List<ColumnFamilyHandle>) {
        if (columnFamilyHandles.isEmpty()) return
        checkOwningHandle()
        columnFamilyHandles.forEach(::checkOpenColumnFamily)

        wrapWithErrorThrower { error ->
            memScoped {
                val columnFamilyHandlePointers = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(columnFamilyHandles.size)
                columnFamilyHandles.forEachIndexed { index, handle ->
                    columnFamilyHandlePointers[index] = handle.native
                }

                // Call the native RocksDB function
                rocksdb.rocksdb_enable_auto_compaction(
                    db = native,
                    column_family_handles = columnFamilyHandlePointers,
                    num_handles = columnFamilyHandles.size.asSizeT(),
                    errptr = error
                )
            }
        }
    }

    actual fun numberLevels(): Int {
        checkOwningHandle()
        return rocksdb.rocksdb_number_levels(native)
    }

    actual fun numberLevels(columnFamilyHandle: ColumnFamilyHandle): Int {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        return rocksdb.rocksdb_number_levels_cf(native, columnFamilyHandle.native)
    }

    actual fun maxMemCompactionLevel(): Int {
        checkOwningHandle()
        return rocksdb.rocksdb_max_mem_compaction_level(native)
    }

    actual fun maxMemCompactionLevel(columnFamilyHandle: ColumnFamilyHandle): Int {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        return rocksdb.rocksdb_max_mem_compaction_level_cf(native, columnFamilyHandle.native)
    }

    actual fun level0StopWriteTrigger(): Int {
        checkOwningHandle()
        return rocksdb.rocksdb_level0_stop_write_trigger(native)
    }

    actual fun level0StopWriteTrigger(columnFamilyHandle: ColumnFamilyHandle): Int {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        return rocksdb.rocksdb_level0_stop_write_trigger_cf(native, columnFamilyHandle.native)
    }

    actual fun getEnv(): Env {
        checkOwningHandle()
        return retainedReferences.filterIsInstance<Env>().firstOrNull() ?: getDefaultEnv()
    }

    actual fun setPerfLevel(perfLevel: PerfLevel) {
        require(perfLevel != PerfLevel.UNINITIALIZED && perfLevel != PerfLevel.OUT_OF_BOUNDS) {
            "$perfLevel is not a valid performance level"
        }
        rocksdb_set_perf_level(perfLevel.nativeValue)
    }

    actual fun getPerfLevel(): PerfLevel = perfLevelFromNativeValue(rocksdb.rocksdb_get_perf_level())

    actual fun getPerfContext(): PerfContext = PerfContext()

    actual fun getLiveFiles(): LiveFiles = getLiveFiles(flushMemtable = true)

    actual fun getLiveFiles(flushMemtable: Boolean): LiveFiles = readLiveFiles(flushMemtable)

    actual fun getLiveFilesMetaData(): List<LiveFileMetaData> = memScoped {
        checkOwningHandle()
        val liveFiles = rocksdb_livefiles(native) ?: return@memScoped emptyList()
        try {
            val count = rocksdb_livefiles_count(liveFiles)
            buildList {
                repeat(count) { index ->
                    val cfNameLength = alloc<size_tVar>()
                    val cfNamePtr = requireNotNull(rocksdb_livefiles_column_family_name_with_length(liveFiles, index, cfNameLength.ptr)) {
                        "RocksDB returned null live-file column family name at index $index"
                    }
                    val cfName = cfNamePtr.readBytes(sizeTToInt(cfNameLength.value, "live-file column family name length"))

                    val namePtr = requireNotNull(rocksdb_livefiles_name(liveFiles, index)) {
                        "RocksDB returned null live-file name at index $index"
                    }
                    val name = namePtr.toKString()
                    val pathPtr = requireNotNull(rocksdb_livefiles_path(liveFiles, index)) {
                        "RocksDB returned null live-file path at index $index"
                    }
                    val path = pathPtr.toKString()

                    val smallestLen = alloc<size_tVar>()
                    val largestLen = alloc<size_tVar>()
                    val smallestPtr = rocksdb_livefiles_smallestkey(liveFiles, index, smallestLen.ptr)
                    val largestPtr = rocksdb_livefiles_largestkey(liveFiles, index, largestLen.ptr)

                    val smallestKey = if (smallestLen.value == 0.asSizeT()) {
                        ByteArray(0)
                    } else {
                        requireNotNull(smallestPtr) {
                            "RocksDB returned null live-file smallest key at index $index"
                        }.toByteArray(smallestLen.value)
                    }
                    val largestKey = if (largestLen.value == 0.asSizeT()) {
                        ByteArray(0)
                    } else {
                        requireNotNull(largestPtr) {
                            "RocksDB returned null live-file largest key at index $index"
                        }.toByteArray(largestLen.value)
                    }

                    add(
                        LiveFileMetaData(
                            columnFamilyNameValue = cfName,
                            levelValue = rocksdb_livefiles_level(liveFiles, index),
                            fileName = name,
                            path = path,
                            size = rocksdb_livefiles_size(liveFiles, index).convert(),
                            smallestKey = smallestKey,
                            largestKey = largestKey,
                            smallestSeqno = rocksdb.rocksdb_livefiles_smallest_seqno(liveFiles, index),
                            largestSeqno = rocksdb.rocksdb_livefiles_largest_seqno(liveFiles, index),
                            numReadsSampled = rocksdb.rocksdb_livefiles_num_reads_sampled(liveFiles, index),
                            beingCompacted = rocksdb.rocksdb_livefiles_being_compacted(liveFiles, index).toBoolean(),
                            numEntries = rocksdb.rocksdb_livefiles_entries(liveFiles, index),
                            numDeletions = rocksdb.rocksdb_livefiles_deletions(liveFiles, index),
                            fileChecksum = copiedChecksum { length -> rocksdb.rocksdb_livefiles_file_checksum(liveFiles, index, length) },
                        )
                    )
                }
            }
        } finally {
            rocksdb_livefiles_destroy(liveFiles)
        }
    }

    actual fun getUpdatesSince(sequenceNumber: Long): TransactionLogIterator =
        withLifecycleLock {
            wrapWithErrorThrower { error ->
                checkOwningHandle()
                borrowTransactionLogIterator(TransactionLogIterator(
                    requireNotNull(rocksdb_get_updates_since(native, sequenceNumber.asUInt64(), null, error)) {
                        "RocksDB returned null WAL iterator without an error"
                    },
                    this,
                ))
            }
        }

    actual fun flush(flushOptions: FlushOptions) {
        checkOwningHandle()
        flushOptions.checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_flush(native, flushOptions.native, error)
        }
    }

    actual fun flush(flushOptions: FlushOptions, columnFamilyHandle: ColumnFamilyHandle) {
        checkOwningHandle()
        flushOptions.checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            rocksdb_flush_cf(native, flushOptions.native, columnFamilyHandle.native, error)
        }
    }

    actual fun flush(flushOptions: FlushOptions, columnFamilyHandles: List<ColumnFamilyHandle>) {
        if (columnFamilyHandles.isEmpty()) return
        checkOwningHandle()
        flushOptions.checkOwningHandle()
        columnFamilyHandles.forEach(::checkOpenColumnFamily)
        wrapWithErrorThrower { error ->
            memScoped {
                val handles = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(columnFamilyHandles.size)
                columnFamilyHandles.forEachIndexed { index, handle ->
                    handles[index] = handle.native
                }
                rocksdb_flush_cfs(native, flushOptions.native, handles, columnFamilyHandles.size, error)
            }
        }
    }

    actual fun flushWal(sync: Boolean) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_flush_wal(native, sync.toUByte(), error)
        }
    }

    actual fun syncWal() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_sync_wal(native, error)
        }
    }

    actual fun getLatestSequenceNumber(): Long =
        run {
            checkOwningHandle()
            rocksdb_get_latest_sequence_number(native).toCheckedLong("latest sequence number")
        }

    actual fun disableFileDeletions() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_disable_file_deletions(native, error)
        }
    }

    actual fun enableFileDeletions() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_enable_file_deletions(native, error)
        }
    }

    internal fun processColumnFamilyMetaData(metaData: CPointer<rocksdb_column_family_metadata_t>?): ColumnFamilyMetaData {
        requireNotNull(metaData) { "RocksDB returned null column family metadata" }
        try {
            val levelCount = sizeTToInt(rocksdb_column_family_metadata_get_level_count(metaData), "column family metadata level count")

            val levels = memScoped {
                buildList {
                    for (i in 0 until levelCount) {
                        val levelData = requireNotNull(rocksdb_column_family_metadata_get_level_metadata(metaData, i.asSizeT())) {
                            "RocksDB returned null level metadata for level index $i"
                        }
                        try {
                            val count = sizeTToInt(rocksdb_level_metadata_get_file_count(levelData), "level metadata file count")

                            val files =
                                buildList {
                                    for (i in 0 until count) {
                                        val sstMetaData = requireNotNull(rocksdb_level_metadata_get_sst_file_metadata(levelData, i.asSizeT())) {
                                            "RocksDB returned null SST file metadata for file index $i"
                                        }
                                        var fileName: CPointer<ByteVar>? = null
                                        var directory: CPointer<ByteVar>? = null
                                        var smallestKey: CPointer<ByteVar>? = null
                                        var largestKey: CPointer<ByteVar>? = null
                                        try {
                                            val smallestKeyLength = this@memScoped.alloc<size_tVar>()
                                            val largestKeyLength = this@memScoped.alloc<size_tVar>()

                                            fileName = rocksdb_sst_file_metadata_get_relative_filename(sstMetaData)
                                            directory = rocksdb_sst_file_metadata_get_directory(sstMetaData)
                                            smallestKey = rocksdb_sst_file_metadata_get_smallestkey(sstMetaData, smallestKeyLength.ptr)
                                            largestKey = rocksdb.rocksdb_sst_file_metadata_get_largestkey(sstMetaData, largestKeyLength.ptr)
                                            val smallestKeyBytes = if (smallestKeyLength.value == 0.asSizeT()) {
                                                ByteArray(0)
                                            } else {
                                                requireNotNull(smallestKey) {
                                                    "RocksDB returned null SST smallest key"
                                                }.toByteArray(smallestKeyLength.value)
                                            }
                                            val largestKeyBytes = if (largestKeyLength.value == 0.asSizeT()) {
                                                ByteArray(0)
                                            } else {
                                                requireNotNull(largestKey) {
                                                    "RocksDB returned null SST largest key"
                                                }.toByteArray(largestKeyLength.value)
                                            }
                                            add(
                                                SstFileMetaData(
                                                    fileName = requireNotNull(fileName) {
                                                        "RocksDB returned null SST file name"
                                                    }.toKString(),
                                                    path = requireNotNull(directory) {
                                                        "RocksDB returned null SST directory"
                                                    }.toKString(),
                                                    size = rocksdb_sst_file_metadata_get_size(sstMetaData),
                                                    smallestKey = smallestKeyBytes,
                                                    largestKey = largestKeyBytes,
                                                    smallestSeqno = rocksdb.rocksdb_sst_file_metadata_get_smallest_seqno(sstMetaData),
                                                    largestSeqno = rocksdb.rocksdb_sst_file_metadata_get_largest_seqno(sstMetaData),
                                                    numReadsSampled = rocksdb.rocksdb_sst_file_metadata_get_num_reads_sampled(sstMetaData),
                                                    beingCompacted = rocksdb.rocksdb_sst_file_metadata_get_being_compacted(sstMetaData).toBoolean(),
                                                    numEntries = rocksdb.rocksdb_sst_file_metadata_get_num_entries(sstMetaData),
                                                    numDeletions = rocksdb.rocksdb_sst_file_metadata_get_num_deletions(sstMetaData),
                                                    fileChecksum = copiedChecksum { length -> rocksdb.rocksdb_sst_file_metadata_get_file_checksum(sstMetaData, length) },
                                                )
                                            )
                                        } finally {
                                            fileName?.let { rocksdb_free(it) }
                                            directory?.let { rocksdb_free(it) }
                                            smallestKey?.let { rocksdb_free(it) }
                                            largestKey?.let { rocksdb_free(it) }
                                            rocksdb_sst_file_metadata_destroy(sstMetaData)
                                        }
                                    }
                                }
                            add(
                                LevelMetaData(
                                    level = rocksdb_level_metadata_get_level(levelData),
                                    size = rocksdb_level_metadata_get_size(levelData),
                                    files = files,
                                )
                            )
                        } finally {
                            rocksdb_level_metadata_destroy(levelData)
                        }
                    }
                }
            }

            val name = memScoped {
                val nameLength = alloc<size_tVar>()
                val nativeName = getColumnFamilyMetadataNameWithLength(metaData, nameLength.ptr)
                try {
                    requireNotNull(nativeName) {
                        "RocksDB returned null column family metadata name"
                    }.readBytes(sizeTToInt(nameLength.value, "column family metadata name length"))
                } finally {
                    nativeName?.let { rocksdb_free(it) }
                }
            }
            return ColumnFamilyMetaData(
                size = rocksdb.rocksdb_column_family_metadata_get_size(metaData),
                fileCount = rocksdb.rocksdb_column_family_metadata_get_file_count(metaData).convert(),
                name = name,
                levels = levels
            )
        } finally {
            rocksdb.rocksdb_column_family_metadata_destroy(metaData)
        }
    }

    actual fun getColumnFamilyMetaData(columnFamilyHandle: ColumnFamilyHandle): ColumnFamilyMetaData {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        val metaData = rocksdb.rocksdb_get_column_family_metadata_cf(native, columnFamilyHandle.native)

        return processColumnFamilyMetaData(metaData)
    }

    actual fun getColumnFamilyMetaData(): ColumnFamilyMetaData {
        checkOwningHandle()
        val metaData = rocksdb_get_column_family_metadata(native)

        return processColumnFamilyMetaData(metaData)
    }

    private inline fun ingestFiles(
        filePaths: List<String>,
        ingestOptions: IngestExternalFileOptions,
        crossinline action: (CPointer<CPointerVar<ByteVar>>, size_t, CValuesRef<CPointerVar<ByteVar>>) -> Unit
    ) {
        if (filePaths.isEmpty()) {
            return
        }
        memScoped {
            val names = allocArray<CPointerVar<ByteVar>>(filePaths.size)
            filePaths.forEachIndexed { index, path ->
                names[index] = path.checkedNativePath().cstr.ptr
            }
            wrapWithErrorThrower { error ->
                action(names, filePaths.size.asSizeT(), error)
            }
        }
    }

    actual fun ingestExternalFile(
        filePaths: List<String>,
        ingestOptions: IngestExternalFileOptions
    ) {
        checkOwningHandle()
        ingestOptions.checkOwningHandle()
        ingestFiles(filePaths, ingestOptions) { files, count, error ->
            rocksdb_ingest_external_file(native, files, count, ingestOptions.native, error)
        }
    }

    actual fun ingestExternalFile(
        columnFamilyHandle: ColumnFamilyHandle,
        filePaths: List<String>,
        ingestOptions: IngestExternalFileOptions
    ) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        ingestOptions.checkOwningHandle()
        ingestFiles(filePaths, ingestOptions) { files, count, error ->
            rocksdb_ingest_external_file_cf(
                native,
                columnFamilyHandle.native,
                files,
                count,
                ingestOptions.native,
                error
            )
        }
    }

    actual fun verifyChecksum() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_verify_checksum(native, error)
        }
    }

    actual fun tryCatchUpWithPrimary() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_try_catch_up_with_primary(native, error)
        }
    }

    actual fun getDefaultColumnFamily(): ColumnFamilyHandle {
        return withLifecycleLock {
            checkOwningHandle()
            registerColumnFamilyHandle(ColumnFamilyHandle(
                requireNotNull(rocksdb_get_default_column_family_handle(native)) {
                    "RocksDB returned null default column family handle"
                },
                ownsNativeColumnFamily = false,
            ))
        }
    }

    actual fun promoteL0(columnFamilyHandle: ColumnFamilyHandle, targetLevel: Int) {
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_promote_l0(native, columnFamilyHandle.native, targetLevel, error)
        }
    }

    actual fun promoteL0(targetLevel: Int) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            val defaultColumnFamily = getDefaultColumnFamily()
            try {
                rocksdb.rocksdb_promote_l0(native, defaultColumnFamily.native, targetLevel, error)
            } finally {
                defaultColumnFamily.close()
            }
        }
    }

    actual fun deleteFilesInRanges(
        columnFamilyHandle: ColumnFamilyHandle,
        ranges: List<ByteArray>,
        includeEnd: Boolean
    ) {
        if (ranges.isEmpty()) return
        require(ranges.size % 2 == 0) { "ranges must be pairs of [from, to]" }
        checkOwningHandle()
        checkOpenColumnFamily(columnFamilyHandle)
        if (!includeEnd) {
            throw RocksDBException(Status(
                StatusCode.NotSupported, StatusSubCode.None,
                "The Native RocksDB binding only supports inclusive file deletion ranges.",
            ))
        }

        var i = 0
        while (i < ranges.size) {
            val begin = ranges[i]
            val end = ranges[i + 1]

            wrapWithErrorThrower { error ->
                usePointers(begin, end) { beginPointer, limitPointer ->
                    rocksdb_delete_file_in_range_cf(
                        db = native,
                        column_family = columnFamilyHandle.native,
                        start_key = beginPointer,
                        start_key_len = begin.size.asSizeT(),
                        limit_key = limitPointer,
                        limit_key_len = end.size.asSizeT(),
                        errptr = error,
                    )
                }
            }

            i += 2
        }
    }
}

actual fun destroyRocksDB(path: String, options: Options) {
    options.checkOwningHandle()
    Unit.wrapWithErrorThrower { error ->
        rocksdb_destroy_db(options.native, path.checkedNativePath(), error)
    }
}

actual fun listColumnFamilies(
    options: Options,
    path: String
): List<ByteArray> {
    options.checkOwningHandle()
    return Unit.wrapWithErrorThrower { error ->
        memScoped {
            val cfCount = alloc<size_tVar>()
            val nameLengths = alloc<CPointerVar<size_tVar>>()
            val values = rocksdb_list_column_families_with_lengths(
                options.native, path.checkedNativePath().cstr.getPointer(this), cfCount.ptr, nameLengths.ptr, error
            )

            try {
                val count = sizeTToInt(cfCount.value, "column family count")
                if (count == 0) return@wrapWithErrorThrower emptyList()
                val columnFamilies = requireNotNull(values) {
                    "RocksDB returned null column family list for $count column families"
                }
                buildList {
                    for (i in 0 until count) {
                        val name = columnFamilies[i]
                            ?: throw RocksDBException("Missing column family name for index $i")
                        add(name.readBytes(sizeTToInt(nameLengths.value!![i], "column family name length")))
                    }
                }
            } finally {
                values?.let {
                    rocksdb_list_column_families_with_lengths_destroy(it, nameLengths.value, cfCount.value)
                }
            }
        }
    }
}

private inline fun copiedChecksum(read: (CPointer<size_tVar>) -> CPointer<ByteVar>?): ByteArray = memScoped {
    val length = alloc<size_tVar>()
    length.value = 0.asSizeT()
    val bytes = read(length.ptr)
    if (length.value == 0.asSizeT()) byteArrayOf()
    else requireNotNull(bytes) { "RocksDB returned a null checksum" }.toByteArray(length.value)
}
