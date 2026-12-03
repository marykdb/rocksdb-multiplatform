package maryk.rocksdb

import org.rocksdb.MutableOptionKey
import org.rocksdb.MutableOptionKey.ValueType

internal fun mutableOptionTypes(keys: Iterable<MutableOptionKey>): Map<String, ValueType> =
    keys.associate { it.name() to it.valueType }

/** Keep the RocksJava parser in charge of the syntax and adjust top-level option values. */
internal fun String.normalizeMutableOptionValues(normalize: (name: String, value: String) -> String): String {
    val options = this
    return buildString(length) {
        var start = 0
        var depth = 0
        for (index in options.indices) {
            when (options[index]) {
                '{' -> depth++
                '}' -> depth--
                ';' -> if (depth == 0) {
                    append(normalizeOptionEntry(options.substring(start, index), normalize))
                    append(';')
                    start = index + 1
                }
            }
        }
        append(normalizeOptionEntry(options.substring(start), normalize))
    }
}

private fun normalizeOptionEntry(entry: String, normalize: (String, String) -> String): String {
    val equals = entry.indexOf('=')
    if (equals < 0) return entry
    val name = entry.substring(0, equals).trim { Character.isWhitespace(it) }
    val value = entry.substring(equals + 1).trim { Character.isWhitespace(it) }
    val normalized = normalize(name, value)
    if (value == normalized) return entry

    val valueStart = entry.indexOf(value, equals + 1)
    return entry.replaceRange(valueStart, valueStart + value.length, normalized)
}

internal fun normalizeMutableOptionValue(value: String, type: ValueType?): String = when (type) {
    ValueType.BOOLEAN -> if (value == "1") "true" else value
    ValueType.INT, ValueType.LONG -> normalizeScaledInteger(value, type)
    else -> value
}

private fun normalizeScaledInteger(value: String, type: ValueType): String {
    val scale = when (value.lastOrNull()) {
        'k', 'K' -> 1L shl 10
        'm', 'M' -> 1L shl 20
        'g', 'G' -> 1L shl 30
        't', 'T' -> 1L shl 40
        else -> return value
    }
    val number = value.dropLast(1).toLongOrNull() ?: return value
    val min = if (type == ValueType.INT) Int.MIN_VALUE.toLong() else Long.MIN_VALUE
    val max = if (type == ValueType.INT) Int.MAX_VALUE.toLong() else Long.MAX_VALUE
    if (number !in (min / scale)..(max / scale)) return value

    return (number * scale).toString()
}
