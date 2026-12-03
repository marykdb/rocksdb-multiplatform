package maryk.rocksdb

/**
 * Selects which storage contributes to [RocksDB.approximateSizes].
 */
expect enum class SizeApproximationFlag {
    NONE,
    INCLUDE_MEMTABLES,
    INCLUDE_FILES,
    /** Include estimated blob-file bytes in proportion to the SST data in the key range. */
    INCLUDE_BLOB_FILES
}
