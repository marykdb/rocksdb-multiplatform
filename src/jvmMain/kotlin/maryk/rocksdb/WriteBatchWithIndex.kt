package maryk.rocksdb

actual typealias WriteBatchWithIndex = org.rocksdb.WriteBatchWithIndex

actual fun RocksDB.writeIndexedBatch(writeOptions: WriteOptions, updates: WriteBatchWithIndex) {
    checkIndexedBatchWrite(writeOptions, updates)
    write(writeOptions, updates)
}
