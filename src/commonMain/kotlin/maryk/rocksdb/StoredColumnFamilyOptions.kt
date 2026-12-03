package maryk.rocksdb

/** Persisted callbacks may be omitted by the engine OPTIONS loader. */
internal class StoredColumnFamilyOptions {
    var comparatorKey: String? = null
    var comparator: String? = null
    var mergeOperator: ByteArray? = null
    var mergeOperatorKey: String? = null
}

internal fun parseStoredColumnFamilyOptions(bytes: ByteArray, path: String, inspectComparators: Boolean = true): List<StoredColumnFamilyOptions> {
    val families = mutableListOf<StoredColumnFamilyOptions>()
    var current: StoredColumnFamilyOptions? = null
    // The engine preserves the order of the CFOptions sections in its descriptor list.
    // Match by position so that arbitrary binary column-family names need not be decoded.
    // Match ASCII syntax while retaining arbitrary bytes in serialized values.
    // In particular, RocksJava can persist modified UTF-8 merge delimiters.
    val byteText = buildString(bytes.size) {
        for (byte in bytes) append((byte.toInt() and 0xff).toChar())
    }
    // RocksDB's line reader consumes only newline-terminated lines.
    for (rawLine in byteText.substringBeforeLast('\n', "").splitToSequence('\n')) {
        val comment = rawLine.indices.firstOrNull {
            rawLine[it] == '#' && (it == 0 || rawLine[it - 1] != '\\')
        }
        val line = (comment?.let { rawLine.substring(0, it) } ?: rawLine).trimOptionWhitespace()
        if (line.startsWith('[') && line.endsWith(']')) {
            val section = line.substring(1, line.lastIndex).substringBefore('"').trimOptionWhitespace()
            current = if (section == "CFOptions") {
                StoredColumnFamilyOptions().also { families += it }
            } else null
            continue
        }
        val family = current ?: continue
        val value = line.substringAfter('=', "").trimOptionWhitespace()
        val key = line.substringBefore('=').trimOptionWhitespace()
        if (!inspectComparators && (key == "comparator" || key.startsWith("comparator."))) continue
        when (key) {
            "comparator", "comparator.id" -> {
                if (family.comparatorKey == null) {
                    family.comparatorKey = key
                    family.comparator = value
                } else if (family.comparatorKey != key) {
                    throw RocksDBException("Conflicting comparator options in '$path'.")
                }
            }
            "merge_operator", "merge_operator.id" -> {
                if (family.mergeOperatorKey == null) {
                    family.mergeOperatorKey = key
                    family.mergeOperator = ByteArray(value.length) { value[it].code.toByte() }
                } else if (family.mergeOperatorKey != key) {
                    throw RocksDBException("Conflicting merge operator options in '$path'.")
                }
            }
            else -> if (key.startsWith("comparator.") || key.startsWith("merge_operator.")) {
                throw RocksDBException("Cannot restore stored option '$key' in '$path'.")
            }
        }
    }
    return families
}

private fun String.trimOptionWhitespace(): String = trim { it == ' ' || it in '\t'..'\r' }
