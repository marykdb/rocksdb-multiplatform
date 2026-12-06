@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_column_family_handle_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.cinterop.UByteVar
import maryk.ByteBuffer
import maryk.asSizeT
import maryk.wrapWithNullErrorThrower
import platform.posix.memmove
import platform.posix.size_tVar
import rocksdb.rocksdb_batched_multi_get_pinned_cf
import rocksdb.rocksdb_column_family_handle_destroy
import rocksdb.rocksdb_free
import rocksdb.rocksdb_get_default_column_family_handle
import rocksdb.rocksdb_get_pinned
import rocksdb.rocksdb_get_pinned_cf
import rocksdb.rocksdb_key_may_exist
import rocksdb.rocksdb_key_may_exist_cf
import rocksdb.rocksdb_multi_get_cf
import rocksdb.rocksdb_pinnableslice_destroy
import rocksdb.rocksdb_pinnableslice_value
import rocksdb.rocksdb_pinnable_multi_get_destroy
import rocksdb.rocksdb_pinnable_multi_get_error
import rocksdb.rocksdb_pinnable_multi_get_found
import rocksdb.rocksdb_pinnable_multi_get_not_found
import rocksdb.rocksdb_pinnable_multi_get_result
import rocksdb.rocksdb_slice_t

actual fun RocksDB.getInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): BufferGetResult = if (readOptions == null) {
    ReadOptions().use { readValueInto(key, destination, it, columnFamily) }
} else {
    readValueInto(key, destination, readOptions, columnFamily)
}

private fun RocksDB.readValueInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions,
    family: ColumnFamilyHandle?,
): BufferGetResult = withLifecycleLock {
    checkOpenForRead(readOptions)
    family?.let(::checkOpenColumnFamily)
    val input = key.remainingPointer()
    val output = destination.remainingPointer()
    val length = key.remaining().asSizeT()
    val pinned = try {
        wrapWithNullErrorThrower { error ->
            if (family == null) rocksdb_get_pinned(native, readOptions.native, input, length, error)
            else rocksdb_get_pinned_cf(native, readOptions.native, family.native, input, length, error)
        }
    } catch (error: RocksDBException) {
        return@withLifecycleLock BufferGetResult.Error(error.message ?: "RocksDB read failed.")
    } ?: return@withLifecycleLock BufferGetResult.NotFound
    try {
        memScoped {
            val size = alloc<size_tVar>()
            val value = rocksdb_pinnableslice_value(pinned, size.ptr)
            if (size.value.toULong() > Int.MAX_VALUE.toULong()) {
                return@memScoped BufferGetResult.Error("Value size exceeds Int.MAX_VALUE.")
            }
            val requiredSize = size.value.toInt()
            val written = copyValueWindow(value, output, destination, requiredSize)
            BufferGetResult.Found(requiredSize, written)
        }
    } finally {
        rocksdb_pinnableslice_destroy(pinned)
    }
}

actual fun RocksDB.multiGetInto(
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): List<BufferGetResult> {
    require(keys.size == values.size) { "Provide one destination buffer per key." }
    return if (readOptions == null) {
        ReadOptions().use { readBuffers(keys, values, it, columnFamily) }
    } else {
        readBuffers(keys, values, readOptions, columnFamily)
    }
}

actual fun RocksDB.multiGetIntoFamilies(
    columnFamilies: List<ColumnFamilyHandle?>,
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions?,
): List<BufferGetResult> {
    require(keys.size == values.size && keys.size == columnFamilies.size) { "Provide one family and destination per key." }
    return if (readOptions == null) {
        ReadOptions().use { readMixedFamilyBuffers(columnFamilies, keys, values, it) }
    } else {
        readMixedFamilyBuffers(columnFamilies, keys, values, readOptions)
    }
}

private fun RocksDB.readMixedFamilyBuffers(
    families: List<ColumnFamilyHandle?>,
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions,
): List<BufferGetResult> = withLifecycleLock {
    checkOpenForRead(readOptions)
    families.forEach { it?.let(::checkOpenColumnFamily) }
    if (keys.isEmpty()) return@withLifecycleLock emptyList()

    val defaultFamily = if (families.any { it == null }) {
        checkNotNull(rocksdb_get_default_column_family_handle(native))
    } else null
    try {
        memScoped {
            val count = keys.size
            val familyPointers = allocArray<CPointerVar<rocksdb_column_family_handle_t>>(count)
            val input = allocArray<CPointerVar<ByteVar>>(count)
            val inputSizes = allocArray<size_tVar>(count)
            val output = values.map { it.remainingPointer() }
            val results = allocArray<CPointerVar<ByteVar>>(count)
            val resultSizes = allocArray<size_tVar>(count)
            val errors = allocArray<CPointerVar<ByteVar>>(count)
            keys.forEachIndexed { index, key ->
                familyPointers[index] = families[index]?.native ?: defaultFamily
                input[index] = key.remainingPointer()
                inputSizes[index] = key.remaining().asSizeT()
            }
            rocksdb_multi_get_cf(native, readOptions.native, familyPointers, count.asSizeT(), input, inputSizes, results, resultSizes, errors)
            try {
                List(count) { index ->
                    val error = errors[index]
                    val value = results[index]
                    val size = resultSizes[index].toULong()
                    when {
                        error != null -> BufferGetResult.Error(error.toKString())
                        value == null -> BufferGetResult.NotFound
                        size > Int.MAX_VALUE.toULong() -> BufferGetResult.Error("Value size exceeds Int.MAX_VALUE.")
                        else -> {
                            val required = size.toInt()
                            val written = copyValueWindow(value, output[index], values[index], required)
                            BufferGetResult.Found(required, written)
                        }
                    }
                }
            } finally {
                for (index in keys.indices) {
                    results[index]?.let { rocksdb_free(it) }
                    errors[index]?.let { rocksdb_free(it) }
                }
            }
        }
    } finally {
        defaultFamily?.let { rocksdb_column_family_handle_destroy(it) }
    }
}

private fun RocksDB.readBuffers(
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions,
    columnFamily: ColumnFamilyHandle?,
): List<BufferGetResult> = withLifecycleLock {
    checkOpenForRead(readOptions)
    columnFamily?.let(::checkOpenColumnFamily)
    if (keys.isEmpty()) return@withLifecycleLock emptyList()

    val family = columnFamily?.native ?: checkNotNull(rocksdb_get_default_column_family_handle(native))
    try {
        memScoped {
            val slices = allocArray<rocksdb_slice_t>(keys.size)
            keys.forEachIndexed { index, key ->
                slices[index].data = key.pointer() + key.position()
                slices[index].size = key.remaining().asSizeT()
            }
            val destinations = values.map { it.pointer() + it.position() }
            val batch = checkNotNull(
                rocksdb_batched_multi_get_pinned_cf(native, readOptions.native, family, keys.size.asSizeT(), slices, 0u),
            )
            try {
                val value = alloc<CPointerVar<ByteVar>>()
                val valueSize = alloc<size_tVar>()
                val errorMessage = alloc<CPointerVar<ByteVar>>()
                val errorSize = alloc<size_tVar>()
                List(keys.size) { index ->
                    when (rocksdb_pinnable_multi_get_result(batch, index.asSizeT(), value.ptr, valueSize.ptr, errorMessage.ptr, errorSize.ptr).toUInt()) {
                        rocksdb_pinnable_multi_get_found -> {
                            val size = valueSize.value.toULong()
                            if (size > Int.MAX_VALUE.toULong()) {
                                BufferGetResult.Error("Value size exceeds Int.MAX_VALUE.")
                            } else {
                                val written = minOf(size.toInt(), values[index].remaining())
                                if (written > 0) memmove(destinations[index], value.value, written.asSizeT())
                                values[index].position += written
                                BufferGetResult.Found(size.toInt(), written)
                            }
                        }
                        rocksdb_pinnable_multi_get_not_found -> BufferGetResult.NotFound
                        rocksdb_pinnable_multi_get_error -> BufferGetResult.Error(
                            errorMessage.value?.toKString() ?: "RocksDB batched read failed.",
                        )
                        else -> error("Invalid RocksDB batch result index.")
                    }
                }
            } finally {
                rocksdb_pinnable_multi_get_destroy(batch)
            }
        }
    } finally {
        if (columnFamily == null) rocksdb_column_family_handle_destroy(family)
    }
}

actual fun RocksDB.keyExistsInBuffer(
    key: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): Boolean = exactKeyExistsWithBuffer(columnFamily, readOptions, key)

actual fun RocksDB.keyMayExistInBuffer(
    key: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): Boolean = keyMayExistWithBuffer(columnFamily, readOptions, key)

actual fun RocksDB.keyMayExistInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): BufferKeyHint = if (readOptions == null) {
    ReadOptions().use { probeValueInto(key, destination, it, columnFamily) }
} else {
    probeValueInto(key, destination, readOptions, columnFamily)
}

private fun RocksDB.probeValueInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions,
    family: ColumnFamilyHandle?,
): BufferKeyHint = withLifecycleLock {
    checkOpenForRead(readOptions)
    family?.let(::checkOpenColumnFamily)
    val input = key.remainingPointer()
    val output = destination.remainingPointer()
    val length = key.remaining().asSizeT()
    memScoped {
        val value = alloc<CPointerVar<ByteVar>>()
        val size = alloc<size_tVar>()
        val found = alloc<UByteVar>()
        value.value = null
        val mayExist = if (family == null) {
            rocksdb_key_may_exist(native, readOptions.native, input, length, value.ptr, size.ptr, null, 0.asSizeT(), found.ptr)
        } else {
            rocksdb_key_may_exist_cf(
                native, readOptions.native, family.native, input, length, value.ptr, size.ptr, null, 0.asSizeT(), found.ptr,
            )
        }
        try {
            if (mayExist == 0.toUByte()) return@memScoped BufferKeyHint.NotFound
            if (found.value == 0.toUByte()) return@memScoped BufferKeyHint.MayExist
            check(size.value.toULong() <= Int.MAX_VALUE.toULong()) { "Cached value size exceeds Int.MAX_VALUE." }
            val requiredSize = size.value.toInt()
            BufferKeyHint.Cached(requiredSize, copyValueWindow(value.value, output, destination, requiredSize))
        } finally {
            value.value?.let { rocksdb_free(it) }
        }
    }
}

private fun copyValueWindow(
    value: CPointer<ByteVar>?,
    output: CPointer<ByteVar>,
    destination: ByteBuffer,
    requiredSize: Int,
): Int {
    val written = minOf(requiredSize, destination.remaining())
    if (written > 0) memmove(output, checkNotNull(value), written.asSizeT())
    destination.position += written
    return written
}
