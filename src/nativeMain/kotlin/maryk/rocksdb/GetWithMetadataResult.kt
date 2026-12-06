@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_column_family_handle_t
import kotlinx.cinterop.*
import maryk.asSizeT
import maryk.toBoolean
import maryk.toByteArray
import maryk.usePointer
import maryk.wrapWithErrorThrower
import maryk.wrapWithMultiErrorThrower
import platform.posix.size_tVar
import rocksdb.rocksdb_free
import rocksdb.rocksdb_get_cf_with_metadata
import rocksdb.rocksdb_get_with_metadata
import rocksdb.rocksdb_multi_get_cf_with_metadata
import rocksdb.rocksdb_multi_get_with_metadata

actual class GetWithMetadataResult internal constructor(
    internal val visibleValue: ByteArray?,
    internal val visibleTimestamp: ByteArray,
    internal val hasNewerVersion: Boolean,
)

actual val GetWithMetadataResult.value: ByteArray? get() = visibleValue
actual val GetWithMetadataResult.timestamp: ByteArray get() = visibleTimestamp
actual val GetWithMetadataResult.newerVersionPresent: Boolean get() = hasNewerVersion

internal fun RocksDB.readWithMetadata(
    columnFamilyHandle: ColumnFamilyHandle?,
    opt: ReadOptions,
    key: ByteArray,
): GetWithMetadataResult = memScoped {
    checkOpenForRead(opt)
    columnFamilyHandle?.let(::checkOpenColumnFamily)
    val valueLength = alloc<size_tVar>()
    val timestamp = alloc<CPointerVar<ByteVar>>().apply { value = null }
    val timestampLength = alloc<size_tVar>().apply { value = 0u }
    val newerVersion = alloc<UByteVar>()
    wrapWithErrorThrower { error ->
        val value = key.usePointer { keyPointer ->
            if (columnFamilyHandle == null) {
                rocksdb_get_with_metadata(
                    native, opt.native, keyPointer, key.size.asSizeT(), valueLength.ptr,
                    timestamp.ptr, timestampLength.ptr, newerVersion.ptr, error,
                )
            } else {
                rocksdb_get_cf_with_metadata(
                    native, opt.native, columnFamilyHandle.native, keyPointer, key.size.asSizeT(), valueLength.ptr,
                    timestamp.ptr, timestampLength.ptr, newerVersion.ptr, error,
                )
            }
        }
        try {
            GetWithMetadataResult(
                value?.toByteArray(valueLength.value),
                timestamp.value?.toByteArray(timestampLength.value) ?: byteArrayOf(),
                newerVersion.value.toBoolean(),
            )
        } finally {
            value?.let(::rocksdb_free)
            timestamp.value?.let(::rocksdb_free)
        }
    }
}

@Throws(RocksDBException::class)
actual fun RocksDB.multiGetWithMetadataAsList(opt: ReadOptions, keys: List<ByteArray>): List<GetWithMetadataResult> =
    readBatchWithMetadata(opt, null, keys)

@Throws(RocksDBException::class)
actual fun RocksDB.multiGetWithMetadataAsList(
    opt: ReadOptions,
    columnFamilyHandles: List<ColumnFamilyHandle>,
    keys: List<ByteArray>,
): List<GetWithMetadataResult> = readBatchWithMetadata(opt, columnFamilyHandles, keys)

private fun RocksDB.readBatchWithMetadata(
    opt: ReadOptions,
    columnFamilyHandles: List<ColumnFamilyHandle>?,
    keys: List<ByteArray>,
): List<GetWithMetadataResult> {
    checkOpenForRead(opt)
    require(columnFamilyHandles == null || columnFamilyHandles.size == keys.size) {
        "For each key there must be a related column family handle."
    }
    columnFamilyHandles?.forEach(::checkOpenColumnFamily)
    if (keys.isEmpty()) return emptyList()

    return requireNotNull(wrapWithMultiErrorThrower(keys.size) { errors ->
        memScoped {
            val keyPointers = allocArray<CPointerVar<ByteVar>>(keys.size)
            val keyLengths = allocArray<size_tVar>(keys.size)
            val emptyKeyPointer = allocArray<ByteVar>(1)
            val values = allocArray<CPointerVar<ByteVar>>(keys.size) { value = null }
            val valueLengths = allocArray<size_tVar>(keys.size)
            val timestamps = allocArray<CPointerVar<ByteVar>>(keys.size) { value = null }
            val timestampLengths = allocArray<size_tVar>(keys.size)
            val newerVersions = allocArray<UByteVar>(keys.size)
            val columnFamilies = columnFamilyHandles?.let { handles ->
                allocArray<CPointerVar<rocksdb_column_family_handle_t>>(keys.size) { index ->
                    value = handles[index].native
                }
            }

            try {
                withPinnedReadKeys(keys, emptyKeyPointer, keyPointers, keyLengths) {
                    if (columnFamilies == null) {
                        rocksdb_multi_get_with_metadata(
                            native, opt.native, keys.size.asSizeT(), keyPointers, keyLengths,
                            values, valueLengths, timestamps, timestampLengths, newerVersions, errors,
                        )
                    } else {
                        rocksdb_multi_get_cf_with_metadata(
                            native, opt.native, columnFamilies, keys.size.asSizeT(), keyPointers, keyLengths,
                            values, valueLengths, timestamps, timestampLengths, newerVersions, errors,
                        )
                    }
                }
                List(keys.size) { index ->
                    GetWithMetadataResult(
                        values[index]?.toByteArray(valueLengths[index]),
                        timestamps[index]?.toByteArray(timestampLengths[index]) ?: byteArrayOf(),
                        newerVersions[index].toBoolean(),
                    )
                }
            } finally {
                for (index in keys.indices) {
                    values[index]?.let(::rocksdb_free)
                    timestamps[index]?.let(::rocksdb_free)
                }
            }
        }
    })
}
