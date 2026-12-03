package maryk.rocksdb

/** Use the same JNI modified UTF-8 encoding as RocksJava. */
internal fun String.encodeModifiedUtf8(): ByteArray {
    val byteCount = sumOf { modifiedUtf8Width(it.code).toLong() }
    require(byteCount <= Int.MAX_VALUE) { "String is too large to encode as modified UTF-8" }
    val bytes = ByteArray(byteCount.toInt())
    var offset = 0
    for (unit in this) {
        val code = unit.code
        when (modifiedUtf8Width(code)) {
            1 -> bytes[offset++] = code.toByte()
            2 -> {
                bytes[offset++] = (0xc0 or (code ushr 6)).toByte()
                bytes[offset++] = (0x80 or (code and 0x3f)).toByte()
            }
            3 -> {
                bytes[offset++] = (0xe0 or (code ushr 12)).toByte()
                bytes[offset++] = (0x80 or ((code ushr 6) and 0x3f)).toByte()
                bytes[offset++] = (0x80 or (code and 0x3f)).toByte()
            }
        }
    }
    return bytes
}

private fun modifiedUtf8Width(code: Int): Int = when (code) {
    in 1..0x7f -> 1
    in 0..0x7ff -> 2
    else -> 3
}

/** Older Native data used standard UTF-8. Modified UTF-8's NUL and surrogate encodings cannot occur there. */
internal fun ByteArray.decodeUtf8OrModifiedUtf8(): String = buildString {
    val bytes = this@decodeUtf8OrModifiedUtf8
    var start = 0
    var index = 0
    while (index < bytes.lastIndex) {
        val first = bytes[index].toInt() and 0xff
        val second = bytes[index + 1].toInt() and 0xff
        val code = when {
            first == 0xc0 && second == 0x80 -> 0
            first == 0xed && second in 0xa0..0xbf && index + 2 < bytes.size -> {
                val third = bytes[index + 2].toInt() and 0xff
                if (third in 0x80..0xbf) 0xd000 or ((second and 0x3f) shl 6) or (third and 0x3f) else -1
            }
            else -> -1
        }
        if (code < 0) {
            index++
            continue
        }
        append(bytes.decodeToString(start, index))
        append(code.toChar())
        index += if (code == 0) 2 else 3
        start = index
    }
    append(bytes.decodeToString(start, bytes.size))
}
