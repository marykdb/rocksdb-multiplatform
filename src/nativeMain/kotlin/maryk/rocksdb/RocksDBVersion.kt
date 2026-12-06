package maryk.rocksdb

actual fun rocksDBVersion(): RocksDBVersion {
    val major = rocksdb.MARYK_ROCKSDB_BUNDLE_MAJOR
    val minor = rocksdb.MARYK_ROCKSDB_BUNDLE_MINOR
    val patch = rocksdb.MARYK_ROCKSDB_BUNDLE_PATCH
    check(major >= 0 && minor >= 0 && patch >= 0) { "RocksDB bundle version metadata is unavailable." }
    return RocksDBVersion(major, minor, patch)
}
