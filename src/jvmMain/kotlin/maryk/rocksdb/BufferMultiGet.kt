package maryk.rocksdb

import maryk.Buffer
import maryk.ByteBuffer

actual fun RocksDB.getInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): BufferGetResult {
    require(!destination.isReadOnly) { "Destination buffer must be writable." }
    checkBufferReadHandles(readOptions, columnFamily)
    return if (readOptions == null) {
        ReadOptions().use { readValueInto(key, destination, it, columnFamily) }
    } else {
        readValueInto(key, destination, readOptions, columnFamily)
    }
}

actual fun RocksDB.multiGetInto(
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): List<BufferGetResult> {
    require(keys.size == values.size) { "Provide one destination buffer per key." }
    require(values.none { it.isReadOnly }) { "Destination buffers must be writable." }
    checkBufferReadHandles(readOptions, columnFamily)
    if (keys.isEmpty()) return emptyList()
    return if (readOptions == null) {
        ReadOptions().use { readBuffers(keys, values, it, listOfNotNull(columnFamily)) }
    } else {
        readBuffers(keys, values, readOptions, listOfNotNull(columnFamily))
    }
}

actual fun RocksDB.multiGetIntoFamilies(
    columnFamilies: List<ColumnFamilyHandle?>,
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions?,
): List<BufferGetResult> {
    require(keys.size == values.size && keys.size == columnFamilies.size) { "Provide one family and destination per key." }
    require(values.none { it.isReadOnly }) { "Destination buffers must be writable." }
    checkBufferReadHandles(readOptions, null)
    if (keys.isEmpty()) return emptyList()
    val families = columnFamilies.map { family ->
        if (family == null) getDefaultColumnFamily()
        else family.also { checkBufferDatabaseHandles(it) }
    }
    return if (readOptions == null) {
        ReadOptions().use { readBuffers(keys, values, it, families) }
    } else {
        readBuffers(keys, values, readOptions, families)
    }
}

private fun RocksDB.readBuffers(
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions,
    families: List<ColumnFamilyHandle>,
): List<BufferGetResult> {
    // RocksJava's batch method treats Incomplete as an oversized value and
    // asserts on the size. Cache-only reads can return Incomplete for a miss.
    if (readOptions.readTier() == ReadTier.BLOCK_CACHE_TIER) {
        return readCachedBuffers(keys, values, readOptions, families)
    }

    val keySlices = keys.map { key ->
        val slice = key.slice()
        when {
            !slice.hasRemaining() -> emptyDirectBuffer()
            slice.isDirect -> slice
            else -> ByteBuffer.allocateDirect(slice.remaining()).apply {
                put(slice)
                (this as Buffer).flip()
            }
        }
    }
    val valueSlices = values.map { destination ->
        when {
            !destination.hasRemaining() -> emptyDirectBuffer()
            destination.isDirect -> destination.slice()
            else -> ByteBuffer.allocateDirect(destination.remaining())
        }
    }
    val results = multiGetByteBuffers(readOptions, families, keySlices, valueSlices)
    return results.mapIndexed { index, result ->
        when (result.status.getCode()) {
            StatusCode.Ok -> {
                val destination = values[index]
                val bytesWritten = result.value.remaining()
                if (destination.isDirect) {
                    (destination as Buffer).position(destination.position() + bytesWritten)
                } else {
                    destination.put(result.value)
                }
                BufferGetResult.Found(result.requiredSize, bytesWritten)
            }
            StatusCode.NotFound -> BufferGetResult.NotFound
            else -> BufferGetResult.Error(result.status.getState() ?: result.status.getCodeString())
        }
    }
}

private fun emptyDirectBuffer(): ByteBuffer =
    ByteBuffer.allocateDirect(1).apply { (this as Buffer).limit(0) }.slice()

private fun RocksDB.readCachedBuffers(
    keys: List<ByteBuffer>,
    values: List<ByteBuffer>,
    readOptions: ReadOptions,
    families: List<ColumnFamilyHandle>,
): List<BufferGetResult> {
    fun readAll(options: ReadOptions) =
        keys.indices.map { index ->
            val family = if (families.size <= 1) families.firstOrNull() else families[index]
            readValueInto(keys[index], values[index], options, family)
        }

    if (keys.size == 1 || readOptions.snapshot() != null) return readAll(readOptions)
    val snapshot = getSnapshot() ?: return if (families.size > 1) {
        List(keys.size) { BufferGetResult.Error("A cache-only mixed-family batch requires a snapshot.") }
    } else {
        readAll(readOptions)
    }
    return try {
        ReadOptions(readOptions).use { options -> readAll(options.setSnapshot(snapshot)) }
    } finally {
        releaseSnapshot(snapshot)
        snapshot.close()
    }
}

private fun RocksDB.readValueInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions,
    family: ColumnFamilyHandle?,
): BufferGetResult {
    try {
        if (key.isDirect && destination.isDirect && readOptions.readTier() != ReadTier.BLOCK_CACHE_TIER) {
            val input = if (key.hasRemaining()) key.slice() else emptyDirectBuffer()
            val output = if (destination.hasRemaining()) destination.slice() else emptyDirectBuffer()
            val size = if (family == null) get(readOptions, input, output) else get(family, readOptions, input, output)
            if (size == RocksDB.NOT_FOUND) return BufferGetResult.NotFound
            if (size < 0) return BufferGetResult.Error("Value size exceeds Int.MAX_VALUE.")
            val written = minOf(size, destination.remaining())
            (destination as Buffer).position(destination.position() + written)
            return BufferGetResult.Found(size, written)
        }
        val keyBytes = key.copyRemaining()
        val value = ByteArray(destination.remaining())
        val size = if (family == null) get(readOptions, keyBytes, value) else get(family, readOptions, keyBytes, value)
        if (size == RocksDB.NOT_FOUND) return BufferGetResult.NotFound
        if (size < 0) return BufferGetResult.Error("Value size exceeds Int.MAX_VALUE.")
        val written = minOf(size, value.size)
        destination.put(value, 0, written)
        return BufferGetResult.Found(size, written)
    } catch (error: RocksDBException) {
        return BufferGetResult.Error(error.message ?: "RocksDB read failed.")
    }
}

actual fun RocksDB.keyExistsInBuffer(
    key: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): Boolean {
    checkBufferReadHandles(readOptions, columnFamily)
    return key.probeKey(
        direct = { keyExists(columnFamily, readOptions, it) },
        array = { bytes, offset, length -> keyExists(columnFamily, readOptions, bytes, offset, length) },
    )
}

actual fun RocksDB.keyMayExistInBuffer(
    key: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): Boolean {
    checkBufferReadHandles(readOptions, columnFamily)
    return key.probeKey(
        direct = { keyMayExist(columnFamily, readOptions, it) },
        array = { bytes, offset, length -> keyMayExist(columnFamily, readOptions, bytes, offset, length, null) },
    )
}

actual fun RocksDB.keyMayExistInto(
    key: ByteBuffer,
    destination: ByteBuffer,
    readOptions: ReadOptions?,
    columnFamily: ColumnFamilyHandle?,
): BufferKeyHint {
    require(!destination.isReadOnly) { "Destination buffer must be writable." }
    checkBufferReadHandles(readOptions, columnFamily)
    val holder = Holder<ByteArray>()
    val bytes = key.copyRemaining()
    if (!keyMayExist(columnFamily, readOptions, bytes, 0, bytes.size, holder)) return BufferKeyHint.NotFound
    val cached = holder.getValue() ?: return BufferKeyHint.MayExist
    val written = minOf(cached.size, destination.remaining())
    destination.put(cached, 0, written)
    return BufferKeyHint.Cached(cached.size, written)
}

private fun RocksDB.checkBufferReadHandles(readOptions: ReadOptions?, columnFamily: ColumnFamilyHandle?) {
    checkBufferDatabaseHandles(columnFamily)
    readOptions?.let { check(it.isOwningHandle()) { "Read options handle is closed" } }
}

internal fun RocksDB.checkBufferDatabaseHandles(columnFamily: ColumnFamilyHandle?) {
    check(isOwningHandle()) { "RocksDB handle is closed or borrowed" }
    columnFamily?.let {
        require(ownsColumnFamily(it)) { "Column family belongs to a different database." }
        check(it.isOwningHandle() || isBorrowedDefaultFamily(it)) { "Column family handle is closed." }
    }
}

private inline fun ByteBuffer.probeKey(
    direct: (ByteBuffer) -> Boolean,
    array: (ByteArray, offset: Int, length: Int) -> Boolean,
): Boolean {
    val length = remaining()
    if (length == 0) return array(ByteArray(0), 0, 0)
    // Both direct JNI lookups start at offset zero. RocksJava's hint method
    // also uses limit as the length and advances the supplied buffer.
    if (isDirect) return direct(slice())
    if (hasArray()) return array(array(), arrayOffset() + position(), length)
    val copy = ByteArray(length)
    duplicate().get(copy)
    return array(copy, 0, length)
}
