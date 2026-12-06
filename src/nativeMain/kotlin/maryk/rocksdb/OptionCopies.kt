package maryk.rocksdb

import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber

actual fun Options.copyOptions(): Options = copyNativeOptions()

actual fun DBOptions.copyOptions(): DBOptions = copyNativeOptions()

actual fun ColumnFamilyOptions.copyOptions(): ColumnFamilyOptions = copyNativeOptions()

actual fun ReadOptions.copyPortableOptions(): ReadOptions = copyNativePortableOptions()

@OptIn(UnsafeNumber::class)
actual fun WriteOptions.copyOptions(): WriteOptions {
    checkOwningHandle()
    val copy = WriteOptions()
        .setSync(sync())
        .setDisableWAL(disableWAL())
        .setIgnoreMissingColumnFamilies(ignoreMissingColumnFamilies())
        .setNoSlowdown(noSlowdown())
        .setLowPri(lowPri())
        .setMemtableInsertHintPerBatch(memtableInsertHintPerBatch())
    rocksdb.rocksdb_writeoptions_set_rate_limiter_priority(copy.native, rocksdb.rocksdb_writeoptions_get_rate_limiter_priority(native))
    rocksdb.rocksdb_writeoptions_set_protection_bytes_per_key(copy.native, rocksdb.rocksdb_writeoptions_get_protection_bytes_per_key(native))
    rocksdb.rocksdb_writeoptions_set_io_activity(copy.native, rocksdb.rocksdb_writeoptions_get_io_activity(native))
    return copy
}

internal fun copyOptionsHandle(source: CPointer<rocksdb_options_t>): CPointer<rocksdb_options_t> =
    checkNotNull(rocksdb.rocksdb_options_create_copy(source)) { "Unable to allocate a copy of the RocksDB options." }

actual fun ReadOptions.copyOptions(): ReadOptions = copyNativeReadOptions()
