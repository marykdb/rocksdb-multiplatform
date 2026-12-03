package maryk.rocksdb

import maryk.ByteBuffer

actual class SstFileReaderIterator internal constructor(
    private val delegate: org.rocksdb.SstFileReaderIterator,
    private val reader: SstFileReader,
) : RocksObject(0L), RocksIteratorInterface {
    private fun openDelegate(): org.rocksdb.SstFileReaderIterator {
        check(isOwningHandle()) { "SST file reader iterator is closed." }
        return delegate
    }

    actual override fun isValid(): Boolean = openDelegate().isValid

    actual override fun seekToFirst() {
        openDelegate().seekToFirst()
    }

    actual override fun seekToLast() {
        openDelegate().seekToLast()
    }

    actual override fun seek(target: ByteArray) {
        openDelegate().seek(target)
    }

    actual override fun seekForPrev(target: ByteArray) {
        openDelegate().seekForPrev(target)
    }

    override fun seek(target: ByteBuffer) {
        openDelegate().seek(target)
    }

    override fun seekForPrev(target: ByteBuffer) {
        openDelegate().seekForPrev(target)
    }

    actual override fun next() {
        openDelegate().next()
    }

    actual override fun prev() {
        openDelegate().prev()
    }

    actual override fun status() {
        openDelegate().status()
    }

    override fun refresh() {
        openDelegate().refresh()
    }

    override fun refresh(snapshot: Snapshot) {
        openDelegate().refresh(snapshot)
    }

    actual fun key(): ByteArray = openDelegate().key()

    actual fun value(): ByteArray = openDelegate().value()

    override fun close() {
        synchronized(reader) {
            delegate.close()
            reader.unregisterIterator(this)
            super.close()
        }
    }

    override fun disposeInternal(handle: Long) = Unit
}
