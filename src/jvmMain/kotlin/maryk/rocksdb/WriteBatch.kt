package maryk.rocksdb

actual typealias WriteBatch = org.rocksdb.WriteBatch

actual fun createWriteBatch(reservedBytes: Int): WriteBatch {
    require(reservedBytes >= 0) { "reservedBytes must be nonnegative." }
    return WriteBatch(reservedBytes)
}

actual typealias WriteBatchSavePoint = org.rocksdb.WriteBatch.SavePoint
