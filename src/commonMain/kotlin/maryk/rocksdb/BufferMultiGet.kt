package maryk.rocksdb

import maryk.ByteBuffer

/** The outcome for one key in [RocksDB.multiGetInto]. */
sealed interface BufferGetResult {
    /** [requiredSize] is the full value size. [bytesWritten] may be smaller. */
    data class Found(val requiredSize: Int, val bytesWritten: Int) : BufferGetResult
    data object NotFound : BufferGetResult
    data class Error(val message: String) : BufferGetResult
}

/** Reads one key with the same buffer and truncation rules as [RocksDB.multiGetInto]. */
expect fun RocksDB.getInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions? = null,
    columnFamily: ColumnFamilyHandle? = null,
): BufferGetResult

/**
 * Reads keys from their current positions to their limits in one column family.
 * A null [columnFamily] selects the default family. Results preserve key order
 * and duplicates. For each found value, writes as many bytes as fit and advances
 * the destination's position by that amount. Key positions and buffer limits
 * stay unchanged. Missing keys and errors leave destination positions unchanged.
 *
 * Supply one writable buffer per key. Destination windows must be disjoint
 * from each other and from the key windows. Keep all buffers and handles open
 * for the duration of this call.
 */
expect fun RocksDB.multiGetInto(
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions? = null,
    columnFamily: ColumnFamilyHandle? = null,
): List<BufferGetResult>

/**
 * Reads a batch with one entry in [columnFamilies] per key, using the default
 * family for null entries. The whole batch uses one read view. Results follow
 * key order and use the same buffer rules as [RocksDB.multiGetInto].
 */
expect fun RocksDB.multiGetIntoFamilies(
    columnFamilies: List<ColumnFamilyHandle?>,
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions? = null,
): List<BufferGetResult>

/**
 * Checks the exact key in the buffer's remaining bytes. The buffer's position
 * and limit stay unchanged. A null [columnFamily] selects the default family.
 * Keep the database, buffer and any supplied handles open during the call.
 */
expect fun RocksDB.keyExistsInBuffer(
    key: ByteBuffer,
    readOptions: ReadOptions? = null,
    columnFamily: ColumnFamilyHandle? = null,
): Boolean

/**
 * Checks whether the key in the buffer's remaining bytes might exist without loading data from disk.
 * A true result is a hint and may be a false positive. A false result means the key is absent.
 * The buffer's position and limit stay unchanged. A null [columnFamily] selects the default family.
 * Keep the database, buffer and any supplied handles open during the call.
 */
expect fun RocksDB.keyMayExistInBuffer(
    key: ByteBuffer,
    readOptions: ReadOptions? = null,
    columnFamily: ColumnFamilyHandle? = null,
): Boolean

/** Result of a cache-only key probe with an optional cached value. */
sealed interface BufferKeyHint {
    data object NotFound : BufferKeyHint
    data object MayExist : BufferKeyHint

    /** [requiredSize] is the cached value's full size, even if it was truncated. */
    data class Cached(val requiredSize: Int, val bytesWritten: Int) : BufferKeyHint
}

/**
 * Probes the remaining key bytes without loading data from disk. If RocksDB
 * has the value cached, advances [destination] by the bytes copied. The key
 * position and both limits stay unchanged. Use disjoint buffer windows.
 */
expect fun RocksDB.keyMayExistInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions? = null,
    columnFamily: ColumnFamilyHandle? = null,
): BufferKeyHint
