package maryk.rocksdb

actual fun rocksDBVersion(): RocksDBVersion {
    val version = checkNotNull(RocksDB.rocksdbVersion()) { "Load the RocksDB library before querying its version." }
    return RocksDBVersion(version.major.toUByte().toInt(), version.minor.toUByte().toInt(), version.patch.toUByte().toInt())
}
