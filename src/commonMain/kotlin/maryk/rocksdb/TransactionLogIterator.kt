package maryk.rocksdb

/**
 * Streams batches from RocksDB's write-ahead log.
 */
expect open class WalIterator : RocksObject {
    /**
     * @return true when the iterator currently points at a valid batch.
     */
    fun isValid(): Boolean

    /**
     * Advances the iterator to the next WAL batch.
     */
    fun next()

    /**
     * Throws a [RocksDBException] if the iterator encountered an error.
     */
    @Throws(RocksDBException::class)
    fun status()

    /**
     * Takes the current batch. Call this once per valid position and close the
     * returned [WriteBatch] when it is no longer needed.
     */
    fun getBatch(): TransactionLogBatchResult
}

/** Compatibility name returned by [RocksDB.getUpdatesSince]. */
expect class TransactionLogIterator : WalIterator

/**
 * Result containing the sequence number and write batch for a WAL entry.
 */
expect class TransactionLogBatchResult {
    fun sequenceNumber(): Long

    fun writeBatch(): WriteBatch
}
