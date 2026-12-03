package maryk.rocksdb

actual class SstFileReader actual constructor(
    options: Options
) : RocksObject(0L) {
    private val delegate = run {
        check(options.isOwningHandle()) { "RocksDB options are closed." }
        org.rocksdb.SstFileReader(options)
    }
    private val iterators = mutableSetOf<SstFileReaderIterator>()
    private var fileOpen = false

    @Synchronized
    actual fun open(filePath: String) {
        check(isOwningHandle()) { "SST file reader is closed." }
        closeIterators()
        fileOpen = false
        delegate.open(filePath)
        fileOpen = true
    }

    @Synchronized
    actual fun newIterator(readOptions: ReadOptions): SstFileReaderIterator {
        checkFileOpen()
        check(readOptions.isOwningHandle()) { "RocksDB read options are closed." }
        return SstFileReaderIterator(delegate.newIterator(readOptions), this).also { iterators += it }
    }

    @Synchronized
    actual fun getTableProperties(): TableProperties {
        checkFileOpen()
        return TableProperties(delegate.tableProperties)
    }

    @Synchronized
    actual fun verifyChecksum() {
        checkFileOpen()
        delegate.verifyChecksum()
    }

    private fun checkFileOpen() {
        check(isOwningHandle()) { "SST file reader is closed." }
        check(fileOpen) { "Open an SST file before using the reader." }
    }

    @Synchronized
    internal fun unregisterIterator(iterator: SstFileReaderIterator) {
        iterators -= iterator
    }

    private fun closeIterators() {
        iterators.toList().forEach { it.close() }
    }

    @Synchronized
    override fun close() {
        closeIterators()
        delegate.close()
        super.close()
    }

    override fun disposeInternal(handle: Long) = Unit
}
