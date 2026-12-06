@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import kotlinx.cinterop.toKString
import maryk.asSizeT
import maryk.sizeTToInt
import maryk.toCheckedLong
import maryk.toUByte
import maryk.wrapWithNullErrorThrower
import rocksdb.rocksdb_get_livefiles_snapshot
import rocksdb.rocksdb_livefiles_snapshot_count
import rocksdb.rocksdb_livefiles_snapshot_destroy
import rocksdb.rocksdb_livefiles_snapshot_manifest_size
import rocksdb.rocksdb_livefiles_snapshot_name

actual class LiveFiles internal constructor(
    internal val manifestBytes: Long,
    internal val names: List<String>,
)

actual val LiveFiles.manifestFileSize: Long get() = manifestBytes
actual val LiveFiles.files: List<String> get() = names

internal fun RocksDB.readLiveFiles(flushMemtable: Boolean): LiveFiles {
    checkOwningHandle()
    val snapshot = wrapWithNullErrorThrower { error ->
        rocksdb_get_livefiles_snapshot(native, flushMemtable.toUByte(), error)
    } ?: throw RocksDBException("Unable to read RocksDB live files.")
    try {
        val count = sizeTToInt(rocksdb_livefiles_snapshot_count(snapshot), "live file count")
        val names = List(count) { index ->
            requireNotNull(rocksdb_livefiles_snapshot_name(snapshot, index.asSizeT())) {
                "RocksDB returned a null live-file name at index ${index}."
            }.toKString()
        }
        val manifestBytes = rocksdb_livefiles_snapshot_manifest_size(snapshot).toCheckedLong("MANIFEST size")
        return LiveFiles(manifestBytes, names)
    } finally {
        rocksdb_livefiles_snapshot_destroy(snapshot)
    }
}
