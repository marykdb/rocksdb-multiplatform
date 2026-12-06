package maryk.rocksdb

internal actual fun <T> RocksDB.withBatchImportHandles(
    columnFamilies: Collection<ColumnFamilyHandle>,
    block: () -> T,
): T {
    checkBufferDatabaseHandles(null)
    columnFamilies.forEach { checkBufferDatabaseHandles(it) }
    return block()
}
