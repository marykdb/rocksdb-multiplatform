package maryk.rocksdb

/**
 * Helper to inspect external SST files prior to ingestion.
 * Finish operations on its iterators before reopening or closing the reader.
 */
expect class SstFileReader(options: Options) : RocksObject {
    fun open(filePath: String)

    fun newIterator(readOptions: ReadOptions): SstFileReaderIterator

    fun getTableProperties(): TableProperties

    fun verifyChecksum()
}
