package maryk.rocksdb

/** Split the RocksDB option grammar without expanding untouched defaults. */
internal fun parsedLiveOptionValues(
    source: String,
    ignoreUnknown: Boolean,
    preserveScalarWhitespace: Boolean = false,
    validate: (String) -> Unit,
): Map<String, String> {
    var input = source.trimOptionWhitespace()
    while (input.length > 2 && input.first() == '{' && input.last() == '}') {
        input = input.substring(1, input.lastIndex).trimOptionWhitespace()
    }
    val values = linkedMapOf<String, String>()
    var position = 0
    while (position < input.length) {
        val equals = input.indexOfAny(charArrayOf('=', '{', '}', ';'), position)
        require(equals >= 0 && input[equals] == '=') { "Expected an option key/value pair" }
        val key = input.substring(position, equals).trimOptionWhitespace()
        require(key.isNotEmpty()) { "Empty option key" }
        var start = equals + 1
        while (start < input.length && input[start].isOptionWhitespace()) start++
        val value: String
        if (start < input.length && input[start] == '{') {
            var depth = 1
            var end = start + 1
            while (end < input.length && depth > 0) {
                when (input[end]) { '{' -> depth++; '}' -> depth-- }
                end++
            }
            require(depth == 0) { "Unbalanced option braces" }
            value = input.substring(start, end)
            position = end
            while (position < input.length && input[position].isOptionWhitespace()) position++
            require(position == input.length || input[position] == ';') { "Unexpected data after option value" }
        } else {
            position = input.indexOf(';', start).let { if (it == -1) input.length else it }
            value = if (preserveScalarWhitespace) input.substring(equals + 1, position)
            else input.substring(start, position).trimOptionWhitespace()
        }
        val supported = if (ignoreUnknown) {
            try {
                validate("$key=$value")
                true
            } catch (_: RocksDBException) {
                false
            }
        } else true
        if (supported) {
            require(!preserveScalarWhitespace || key !in values) { "Duplicate stored option '$key'" }
            values[key] = value
        }
        position++
    }
    return values
}

private fun Char.isOptionWhitespace(): Boolean = this == ' ' || this in '\t'..'\r'

private fun String.trimOptionWhitespace(): String = trim { it.isOptionWhitespace() }
