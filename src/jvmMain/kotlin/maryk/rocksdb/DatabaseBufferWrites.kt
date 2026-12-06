package maryk.rocksdb

import maryk.ByteBuffer

actual fun RocksDB.putFromBuffers(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    value: ByteBuffer,
    columnFamily: ColumnFamilyHandle?,
) {
    checkBufferWriteHandles(writeOptions, columnFamily)
    val keyBytes = key.copyRemaining()
    val valueBytes = value.copyRemaining()
    if (columnFamily == null) put(writeOptions, keyBytes, valueBytes)
    else put(columnFamily, writeOptions, keyBytes, valueBytes)
    key.consumeRemaining()
    value.consumeRemaining()
}

actual fun RocksDB.mergeFromBuffers(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    value: ByteBuffer,
    columnFamily: ColumnFamilyHandle?,
) {
    checkBufferWriteHandles(writeOptions, columnFamily)
    val keyBytes = key.copyRemaining()
    val valueBytes = value.copyRemaining()
    if (columnFamily == null) merge(writeOptions, keyBytes, valueBytes)
    else merge(columnFamily, writeOptions, keyBytes, valueBytes)
    key.consumeRemaining()
    value.consumeRemaining()
}

actual fun RocksDB.deleteFromBuffer(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    columnFamily: ColumnFamilyHandle?,
) {
    checkBufferWriteHandles(writeOptions, columnFamily)
    val keyBytes = key.copyRemaining()
    if (columnFamily == null) delete(writeOptions, keyBytes)
    else delete(columnFamily, writeOptions, keyBytes)
    key.consumeRemaining()
}

private fun RocksDB.checkBufferWriteHandles(writeOptions: WriteOptions, columnFamily: ColumnFamilyHandle?) {
    checkBufferDatabaseHandles(columnFamily)
    check(writeOptions.isOwningHandle()) { "Write options handle is closed" }
}
