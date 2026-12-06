package maryk.rocksdb

/**
 * Atomically applies an owned indexed batch. Keep the database, options, and batch open
 * and leave the records unchanged during the call. The caller retains the batch.
 *
 * @throws IllegalArgumentException if the batch contains single deletes and this is a
 * pessimistic [TransactionDB]. The pinned RocksDB engine may bypass the key lock.
 * @throws IllegalStateException if any input is closed or borrowed.
 */
expect fun RocksDB.writeIndexedBatch(writeOptions: WriteOptions, updates: WriteBatchWithIndex)

internal fun RocksDB.checkIndexedBatchWrite(writeOptions: WriteOptions, updates: WriteBatchWithIndex) {
    check(isOwningHandle()) { "Database is closed or borrowed." }
    check(writeOptions.isOwningHandle()) { "Write options are closed or borrowed." }
    check(updates.isOwningHandle()) { "Indexed write batch is closed or borrowed." }
    if (this is TransactionDB) {
        updates.getWriteBatch().use { requireBatchWriteSupported(it) }
    }
}

internal fun RocksDB.requireBatchWriteSupported(batch: WriteBatch) {
    require(this !is TransactionDB || !batch.hasSingleDelete()) {
        "Batched single deletes are unsupported on pessimistic transaction databases."
    }
}
