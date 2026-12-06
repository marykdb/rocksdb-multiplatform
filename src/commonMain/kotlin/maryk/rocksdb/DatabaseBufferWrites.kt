package maryk.rocksdb

import maryk.ByteBuffer

/**
 * Puts the remaining bytes from heap or direct buffers, using the default family
 * when [columnFamily] is null. Advances both positions to their limits on success.
 */
expect fun RocksDB.putFromBuffers(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    value: ByteBuffer,
    columnFamily: ColumnFamilyHandle? = null,
)

/** Merges the remaining bytes and advances both positions to their limits on success. */
expect fun RocksDB.mergeFromBuffers(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    value: ByteBuffer,
    columnFamily: ColumnFamilyHandle? = null,
)

/** Deletes the key in the remaining bytes and advances its position to the limit on success. */
expect fun RocksDB.deleteFromBuffer(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    columnFamily: ColumnFamilyHandle? = null,
)
