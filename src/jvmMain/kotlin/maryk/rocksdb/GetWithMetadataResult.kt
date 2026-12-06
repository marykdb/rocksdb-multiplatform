@file:Suppress("EXTENSION_SHADOWED_BY_MEMBER")

package maryk.rocksdb

actual typealias GetWithMetadataResult = org.rocksdb.GetWithMetadataResult

actual val GetWithMetadataResult.value: ByteArray? get() = this.value
actual val GetWithMetadataResult.timestamp: ByteArray get() = this.timestamp
actual val GetWithMetadataResult.newerVersionPresent: Boolean get() = this.newerVersionPresent

@Throws(RocksDBException::class)
actual fun RocksDB.multiGetWithMetadataAsList(opt: ReadOptions, keys: List<ByteArray>): List<GetWithMetadataResult> {
    checkBufferDatabaseHandles(null)
    check(opt.isOwningHandle()) { "Read options handle is closed" }
    return if (keys.isEmpty()) emptyList() else this.multiGetWithMetadata(opt, keys)
}

@Throws(RocksDBException::class)
actual fun RocksDB.multiGetWithMetadataAsList(
    opt: ReadOptions,
    columnFamilyHandles: List<ColumnFamilyHandle>,
    keys: List<ByteArray>,
): List<GetWithMetadataResult> {
    checkBufferDatabaseHandles(null)
    check(opt.isOwningHandle()) { "Read options handle is closed" }
    require(columnFamilyHandles.size == keys.size) { "For each key there must be a related column family handle." }
    columnFamilyHandles.forEach(::checkBufferDatabaseHandles)
    return if (keys.isEmpty()) emptyList() else this.multiGetWithMetadata(opt, columnFamilyHandles, keys)
}
