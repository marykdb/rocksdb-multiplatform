package maryk.rocksdb

internal actual fun <T> RocksDB.withBatchImportHandles(
    columnFamilies: Collection<ColumnFamilyHandle>,
    block: () -> T,
): T = withLifecycleLock {
    checkOwningHandle()
    columnFamilies.forEach(::checkOpenColumnFamily)
    block()
}
