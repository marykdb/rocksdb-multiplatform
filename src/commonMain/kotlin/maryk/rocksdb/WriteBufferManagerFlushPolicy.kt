package maryk.rocksdb

/** Selects which mutable memtable RocksDB flushes under write-buffer-manager pressure. */
expect enum class WriteBufferManagerFlushPolicy {
    FLUSH_OLDEST,
    FLUSH_LARGEST,
    FLUSH_LARGEST_ACROSS_DBS
}
