package maryk.rocksdb

import maryk.ByteBuffer
import maryk.duplicateByteBuffer
import maryk.position

/**
 * Copies the remaining bytes of [key] and [value] into a put for the default column family.
 * Supports heap and direct buffers. Advances both positions to their limits on success.
 */
fun WriteBatchInterface.putFromBuffers(key: ByteBuffer, value: ByteBuffer) {
    put(key.copyRemaining(), value.copyRemaining())
    key.consumeRemaining()
    value.consumeRemaining()
}

/**
 * Copies the remaining bytes of [key] and [value] into a put for [columnFamily].
 * Supports heap and direct buffers. Advances both positions to their limits on success.
 */
fun WriteBatchInterface.putFromBuffers(columnFamily: ColumnFamilyHandle, key: ByteBuffer, value: ByteBuffer) {
    put(columnFamily, key.copyRemaining(), value.copyRemaining())
    key.consumeRemaining()
    value.consumeRemaining()
}

/**
 * Copies the remaining bytes of [key] into a delete for the default column family.
 * Supports heap and direct buffers. Advances the position to the limit on success.
 */
fun WriteBatchInterface.deleteFromBuffer(key: ByteBuffer) {
    delete(key.copyRemaining())
    key.consumeRemaining()
}

/**
 * Copies the remaining bytes of [key] into a delete for [columnFamily].
 * Supports heap and direct buffers. Advances the position to the limit on success.
 */
fun WriteBatchInterface.deleteFromBuffer(columnFamily: ColumnFamilyHandle, key: ByteBuffer) {
    delete(columnFamily, key.copyRemaining())
    key.consumeRemaining()
}

// RocksJava 11.14.0 discards operation status in the direct batch JNI paths.
// Use the checked byte-array paths so a rejected write cannot consume the inputs.
internal fun ByteBuffer.copyRemaining(): ByteArray =
    ByteArray(remaining()).also { bytes ->
        duplicateByteBuffer(this) { duplicate -> duplicate[bytes] }
    }

internal fun ByteBuffer.consumeRemaining() {
    position(position() + remaining())
}

/** Adds one put using the concatenation of the nonempty lists of key and value parts. */
fun WriteBatchInterface.putParts(
    keyParts: Array<ByteArray>,
    valueParts: Array<ByteArray>,
    columnFamily: ColumnFamilyHandle? = null,
) {
    val key = concatParts(keyParts, "key")
    val value = concatParts(valueParts, "value")
    if (columnFamily == null) put(key, value) else put(columnFamily, key, value)
}

/** Adds one merge using the concatenation of the nonempty lists of key and value parts. */
fun WriteBatchInterface.mergeParts(
    keyParts: Array<ByteArray>,
    valueParts: Array<ByteArray>,
    columnFamily: ColumnFamilyHandle? = null,
) {
    val key = concatParts(keyParts, "key")
    val value = concatParts(valueParts, "value")
    if (columnFamily == null) merge(key, value) else merge(columnFamily, key, value)
}

/** Adds one delete using the concatenation of the nonempty list of key parts. */
fun WriteBatchInterface.deleteParts(keyParts: Array<ByteArray>, columnFamily: ColumnFamilyHandle? = null) {
    val key = concatParts(keyParts, "key")
    if (columnFamily == null) delete(key) else delete(columnFamily, key)
}

internal fun concatParts(parts: Array<ByteArray>, label: String): ByteArray {
    require(parts.isNotEmpty()) { "$label parts must not be empty" }
    var totalSize = 0
    for (part in parts) {
        require(part.size <= Int.MAX_VALUE - totalSize) { "$label parts are too large" }
        totalSize += part.size
    }

    val result = ByteArray(totalSize)
    var offset = 0
    for (part in parts) {
        part.copyInto(result, offset)
        offset += part.size
    }
    return result
}
