package maryk.rocksdb

/** The snapshot-visible result and metadata for one key. */
expect class GetWithMetadataResult

/** The value when found, including an empty value, or null when absent. */
expect val GetWithMetadataResult.value: ByteArray?

/** Timestamp returned by RocksDB, or an empty array when unavailable. */
expect val GetWithMetadataResult.timestamp: ByteArray

/** True when an explicit snapshot hides a newer version of the key. */
expect val GetWithMetadataResult.newerVersionPresent: Boolean

/** Reads the default column family and returns results in key order. An empty request returns an empty list. */
@Throws(RocksDBException::class)
expect fun RocksDB.multiGetWithMetadataAsList(opt: ReadOptions, keys: List<ByteArray>): List<GetWithMetadataResult>

/** Reads one column family per key and returns results in key order. Both lists must have the same size. */
@Throws(RocksDBException::class)
expect fun RocksDB.multiGetWithMetadataAsList(
    opt: ReadOptions,
    columnFamilyHandles: List<ColumnFamilyHandle>,
    keys: List<ByteArray>,
): List<GetWithMetadataResult>
