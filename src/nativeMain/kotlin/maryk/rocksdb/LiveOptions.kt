package maryk.rocksdb

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.set
import maryk.wrapWithErrorThrower
import rocksdb.rocksdb_set_db_options
import rocksdb.rocksdb_set_options
import rocksdb.rocksdb_set_options_cf

internal fun RocksDB.applyMutableDBOptions(options: MutableDBOptions) = withLifecycleLock {
    checkOwningHandle()
    withLiveOptionMap(options.valuesForApply()) { keys, values, count ->
        wrapWithErrorThrower { error -> rocksdb_set_db_options(native, count, keys, values, error) }
    }
}

internal fun RocksDB.applyMutableColumnFamilyOptions(columnFamily: ColumnFamilyHandle?, options: MutableColumnFamilyOptions) = withLifecycleLock {
    checkOwningHandle()
    columnFamily?.let(::checkOpenColumnFamily)
    withLiveOptionMap(options.valuesForApply()) { keys, values, count ->
        wrapWithErrorThrower { error ->
            if (columnFamily == null) rocksdb_set_options(native, count, keys, values, error)
            else rocksdb_set_options_cf(native, columnFamily.native, count, keys, values, error)
        }
    }
}

private inline fun <R> withLiveOptionMap(
    values: Map<String, String>,
    block: (CPointer<CPointerVar<ByteVar>>, CPointer<CPointerVar<ByteVar>>, Int) -> R,
): R = memScoped {
    val nativeKeys = allocArray<CPointerVar<ByteVar>>(maxOf(1, values.size))
    val nativeValues = allocArray<CPointerVar<ByteVar>>(maxOf(1, values.size))
    values.entries.forEachIndexed { index, entry ->
        require('\u0000' !in entry.key && '\u0000' !in entry.value) { "Option keys and values must not contain NUL" }
        nativeKeys[index] = entry.key.cstr.getPointer(this)
        nativeValues[index] = entry.value.cstr.getPointer(this)
    }
    block(nativeKeys, nativeValues, values.size)
}

internal fun compressionOptionValue(value: CompressionType): String = when (value) {
    CompressionType.NO_COMPRESSION -> "kNoCompression"
    CompressionType.SNAPPY_COMPRESSION -> "kSnappyCompression"
    CompressionType.ZLIB_COMPRESSION -> "kZlibCompression"
    CompressionType.BZLIB2_COMPRESSION -> "kBZip2Compression"
    CompressionType.LZ4_COMPRESSION -> "kLZ4Compression"
    CompressionType.LZ4HC_COMPRESSION -> "kLZ4HCCompression"
    CompressionType.XPRESS_COMPRESSION -> "kXpressCompression"
    CompressionType.ZSTD_COMPRESSION -> "kZSTD"
    CompressionType.DISABLE_COMPRESSION_OPTION -> "kDisableCompressionOption"
}
