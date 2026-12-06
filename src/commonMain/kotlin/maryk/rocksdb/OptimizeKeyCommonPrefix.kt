package maryk.rocksdb

/** Controls whether an SST block stores the common key prefix once. */
expect enum class OptimizeKeyCommonPrefix {
    kDisabled,
    kIfFastSeek,
    kEnabled
}
