@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_iterator_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import maryk.ByteBuffer
import maryk.asSizeT
import maryk.sizeTToInt
import maryk.toBoolean
import maryk.usePointer
import maryk.wrapWithErrorThrower
import platform.posix.memmove
import platform.posix.size_tVar
import rocksdb.rocksdb_iter_destroy
import rocksdb.rocksdb_iter_get_error
import rocksdb.rocksdb_iter_next
import rocksdb.rocksdb_iter_prev
import rocksdb.rocksdb_iter_refresh
import rocksdb.rocksdb_iter_refresh_snapshot
import rocksdb.rocksdb_iter_seek
import rocksdb.rocksdb_iter_seek_for_prev
import rocksdb.rocksdb_iter_seek_to_first
import rocksdb.rocksdb_iter_seek_to_last
import rocksdb.rocksdb_iter_valid

actual abstract class AbstractRocksIterator<P : RocksObject>
protected constructor(
    internal val native: CPointer<rocksdb_iterator_t>
)
    : RocksObject(), RocksIteratorInterface {
    private val readOptionsOwners = mutableSetOf<ReadOptions>()
    internal open val database: RocksDB? get() = null

    internal fun dependOnReadOptions(options: ReadOptions) {
        if (options.registerBorrowedIterator(this)) readOptionsOwners += options
    }

    internal fun detachReadOptionsOwners(): Set<ReadOptions> =
        readOptionsOwners.toSet().also {
            readOptionsOwners.forEach { options -> options.unregisterBorrowedIterator(this) }
            readOptionsOwners.clear()
        }

    /**
     * An iterator is either positioned at an entry, or
     * not valid.  This method returns true if the iterator is valid.
     *
     * @return true if iterator is valid.
     */
    actual override fun isValid(): Boolean {
        checkOwningHandle()
        return rocksdb_iter_valid(native).toBoolean()
    }

    /**
     * Position at the first entry in the source.  The iterator is Valid()
     * after this call if the source is not empty.
     */
    actual override fun seekToFirst() {
        checkOwningHandle()
        rocksdb_iter_seek_to_first(native)
    }

    /**
     * Position at the last entry in the source.  The iterator is
     * valid after this call if the source is not empty.
     */
    actual override fun seekToLast() {
        checkOwningHandle()
        rocksdb_iter_seek_to_last(native)
    }

    /**
     * Position at the first entry in the source whose key is that or
     * past target.
     *
     * The iterator is valid after this call if the source contains
     * a key that comes at or past target.
     *
     * @param target byte array describing a key or a
     * key prefix to seek for.
     */
    actual override fun seek(target: ByteArray) {
        checkOwningHandle()
        target.usePointer { targetPointer ->
            rocksdb_iter_seek(native, targetPointer, target.size.asSizeT())
        }
    }

    actual fun seek(target: ByteBuffer) {
        checkOwningHandle()
        rocksdb_iter_seek(native, target.pointer() + target.position, target.remaining().asSizeT())
        target.position = target.limit
    }

    /**
     * Position at the first entry in the source whose key is that or
     * before target.
     *
     * The iterator is valid after this call if the source contains
     * a key that comes at or before target.
     *
     * @param target byte array describing a key or a
     * key prefix to seek for.
     */
    actual override fun seekForPrev(target: ByteArray) {
        checkOwningHandle()
        target.usePointer { targetPointer ->
            rocksdb_iter_seek_for_prev(native, targetPointer, target.size.asSizeT())
        }
    }

    actual fun seekForPrev(target: ByteBuffer) {
        checkOwningHandle()
        rocksdb_iter_seek_for_prev(native, target.pointer() + target.position, target.remaining().asSizeT())
        target.position = target.limit
    }

    internal fun copyEntry(
        target: ByteArray,
        offset: Int,
        len: Int,
        read: (CPointer<rocksdb_iterator_t>, CPointer<size_tVar>) -> CPointer<ByteVar>?,
    ): Int {
        if (offset < 0 || len < 0 || offset > target.size - len) {
            throw IndexOutOfBoundsException("offset=$offset, length=$len, array size=${target.size}")
        }
        return withEntryBytes(read) { source, size ->
            val copied = minOf(size, len)
            if (copied > 0) {
                target.usePinned { pinned -> memmove(pinned.addressOf(offset), requireNotNull(source), copied.asSizeT()) }
            }
            size
        }
    }

    internal fun copyEntry(
        target: ByteBuffer,
        read: (CPointer<rocksdb_iterator_t>, CPointer<size_tVar>) -> CPointer<ByteVar>?,
    ): Int = withEntryBytes(read) { source, size ->
        val destination = target.pointer() + target.position
        val copied = minOf(size, target.remaining())
        if (copied > 0) memmove(destination, requireNotNull(source), copied.asSizeT())
        target.limit = target.position + copied
        size
    }

    private inline fun <T> withEntryBytes(
        read: (CPointer<rocksdb_iterator_t>, CPointer<size_tVar>) -> CPointer<ByteVar>?,
        block: (CPointer<ByteVar>?, Int) -> T,
    ): T = memScoped {
        check(isValid()) { "Iterator is not valid." }
        val length = alloc<size_tVar>()
        val source = read(native, length.ptr)
        block(source, sizeTToInt(length.value, "iterator entry"))
    }

    /**
     * Moves to the next entry in the source.  After this call, Valid() is
     * true if the iterator was not positioned at the last entry in the source.
     *
     * REQUIRES: [.isValid]
     */
    actual override fun next() {
        checkOwningHandle()
        rocksdb_iter_next(native)
    }

    /**
     * Moves to the previous entry in the source.  After this call, Valid() is
     * true if the iterator was not positioned at the first entry in source.
     *
     * REQUIRES: [.isValid]
     */
    actual override fun prev() {
        checkOwningHandle()
        rocksdb_iter_prev(native)
    }

    actual fun refresh() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_iter_refresh(native, error)
        }
    }

    actual fun refresh(snapshot: Snapshot) {
        checkOwningHandle()
        snapshot.checkOpenForDatabase(database)
        wrapWithErrorThrower { error ->
            rocksdb_iter_refresh_snapshot(native, snapshot.native, error)
        }
    }

    /**
     * If an error has occurred, return it.  Else return an ok status.
     * If non-blocking IO is requested and this operation cannot be
     * satisfied without doing some IO, then this returns Status::Incomplete().
     *
     * @throws RocksDBException thrown if error happens in underlying
     * native library.
     */
    actual override fun status() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_iter_get_error(native, error)
        }
    }

    internal fun transferWrapperOwnershipToNative() {
        check(disownHandle()) { "Iterator is already closed or transferred." }
    }

    open override fun close() {
        if (tryClose()) {
            rocksdb_iter_destroy(native)
            detachReadOptionsOwners()
            super.close()
        }
    }
}
