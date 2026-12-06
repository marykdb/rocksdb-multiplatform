package maryk.rocksdb

actual enum class WriteBufferManagerFlushPolicy {
    FLUSH_OLDEST,
    FLUSH_LARGEST,
    FLUSH_LARGEST_ACROSS_DBS
}
