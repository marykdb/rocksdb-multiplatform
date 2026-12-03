@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.*
import maryk.asSizeT
import maryk.sizeTToInt
import maryk.usePointer
import maryk.wrapWithErrorThrower
import platform.posix.memcpy
import platform.posix.size_t
import platform.posix.size_tVar
import rocksdb.rocksdb_options_set_merge_operator
import rocksdb.rocksdb_options_set_merge_operator_name

actual class StringAppendOperator private constructor(
    private val delimiterBytes: ByteArray,
    private val persistedName: String,
    private val registeredConfiguration: ByteArray? = null,
) : MergeOperator(deferAllocation = true) {
    actual constructor(delim: String) : this(delim.encodeToByteArray(), "$LEGACY_PREFIX$delim)")

    private constructor(delimiter: ByteArray, registeredConfiguration: ByteArray?) :
        this(delimiter, PERSISTED_PREFIX + delimiter.toHexString(), registeredConfiguration)

    internal fun installAppendOperator(options: CPointer<rocksdb_options_t>) {
        checkOwningHandle()
        val configuration = registeredConfiguration
        if (configuration != null) {
            wrapWithErrorThrower { error ->
                configuration.usePointer { pointer ->
                    rocksdb_options_set_merge_operator_name(options, pointer, configuration.size.asSizeT(), error)
                }
            }
        } else {
            // Each options object takes ownership of an independent callback.
            StringAppendOperator(delimiterBytes, persistedName).use { copy ->
                rocksdb_options_set_merge_operator(options, copy.transferOwnershipToNative())
            }
        }
    }

    actual constructor(delim: Char) : this(delim.toString())
    actual constructor() : this(",")

    override fun fullMerge(
        key: CPointer<ByteVarOf<Byte>>?, keyLen: size_t,
        existingValue: CPointer<ByteVarOf<Byte>>?, existingValueLen: size_t,
        operands: CPointer<CPointerVarOf<CPointer<ByteVarOf<Byte>>>>?,
        operandsLengths: CPointer<size_tVar>?, numOperands: Int
    ): Pair<Boolean, Pair<CPointer<ByteVarOf<Byte>>?, size_t>> =
        if (persistedName.startsWith(LEGACY_PREFIX)) {
            legacyAppend(existingValue, existingValueLen, operands, operandsLengths, numOperands, partial = false)
        } else true to appendValues(existingValue, existingValueLen, operands, operandsLengths, numOperands)

    override fun partialMerge(
        key: CPointer<ByteVarOf<Byte>>?, keyLen: size_t,
        operands: CPointer<CPointerVarOf<CPointer<ByteVarOf<Byte>>>>?,
        operandsLengths: CPointer<size_tVar>?, numOperands: Int
    ): Pair<Boolean, Pair<CPointer<ByteVarOf<Byte>>?, size_t>> {
        if (persistedName.startsWith(LEGACY_PREFIX)) {
            return legacyAppend(null, 0.asSizeT(), operands, operandsLengths, numOperands, partial = true)
        }
        if (numOperands == 0) return false to (null to 0.asSizeT())
        return true to appendValues(null, 0.asSizeT(), operands, operandsLengths, numOperands)
    }

    // Pending operands in old databases must use the semantics stored under the old identity.
    private fun legacyAppend(
        existingValue: CPointer<ByteVar>?, existingValueLen: size_t,
        operands: CPointer<CPointerVar<ByteVar>>?,
        operandsLengths: CPointer<size_tVar>?, numOperands: Int,
        partial: Boolean,
    ): Pair<Boolean, Pair<CPointer<ByteVar>?, size_t>> {
        val parts = mutableListOf<String>()
        fun add(pointer: CPointer<ByteVar>?, size: size_t) {
            if (pointer != null && size != 0.asSizeT()) {
                parts += pointer.readBytes(sizeTToInt(size, "legacy merge value")).decodeToString()
            }
        }
        add(existingValue, existingValueLen)
        if (operands != null && operandsLengths != null) {
            for (index in 0 until numOperands) add(operands[index], operandsLengths[index])
        }
        if (partial && parts.isEmpty()) return false to (null to 0.asSizeT())
        val result = parts.joinToString(delimiterBytes.decodeToString()).encodeToByteArray()
        val size = result.size.asSizeT()
        return true to (result.usePointer { copyMergeResult(it, size, "legacy merge result") } to size)
    }

    private fun appendValues(
        existingValue: CPointer<ByteVar>?, existingValueLen: size_t,
        operands: CPointer<CPointerVar<ByteVar>>?,
        operandsLengths: CPointer<size_tVar>?, numOperands: Int,
    ): Pair<CPointer<ByteVar>, size_t> {
        val existingSize = sizeTToInt(existingValueLen, "merge existing value")
        val separatorCount = if (existingValue != null) numOperands else maxOf(0, numOperands - 1)
        var resultSize = existingSize + separatorCount.toLong() * delimiterBytes.size
        for (index in 0 until numOperands) {
            resultSize += sizeTToInt(requireNotNull(operandsLengths)[index], "merge operand")
        }
        require(resultSize <= Int.MAX_VALUE) { "Merged value is too large: $resultSize bytes" }

        val result = nativeHeap.allocArray<ByteVar>(maxOf(1, resultSize.toInt()))
        try {
            if (existingSize > 0) memcpy(result, requireNotNull(existingValue), existingValueLen)
            var offset = existingSize
            delimiterBytes.usePinned { delimiter ->
                val separator = if (delimiterBytes.isEmpty()) null else delimiter.addressOf(0)
                for (index in 0 until numOperands) {
                    if (separator != null && (existingValue != null || index > 0)) {
                        memcpy(result + offset, separator, delimiterBytes.size.asSizeT())
                        offset += delimiterBytes.size
                    }
                    val length = requireNotNull(operandsLengths)[index]
                    if (length != 0.asSizeT()) {
                        val operand = requireNotNull(requireNotNull(operands)[index])
                        memcpy(result + offset, operand, length)
                        offset += length.toInt()
                    }
                }
            }
            return result to resultSize.asSizeT()
        } catch (failure: Throwable) {
            nativeHeap.free(result)
            throw failure
        }
    }

    override fun name(): String = persistedName

    internal companion object {
        const val PERSISTED_PREFIX = "MarykStringAppend_"
        const val LEGACY_PREFIX = "StringAppendOperator("

        fun portable(delimiter: String): StringAppendOperator =
            StringAppendOperator(delimiter.encodeModifiedUtf8(), delimiter.registeredConfiguration())

        fun fromRegisteredOptionsValue(
            value: ByteArray,
            inputStringsEscaped: Boolean,
            onlyIfLossy: Boolean = false,
        ): StringAppendOperator? {
            val prefix = "{id=StringAppendOperator;delimiter=".encodeToByteArray()
            val end = value.size - 2
            if (end < prefix.size || prefix.indices.any { value[it] != prefix[it] } ||
                value[end] != ';'.code.toByte() || value[end + 1] != '}'.code.toByte()
            ) return null
            // An interior separator in a value the engine accepts may introduce another property.
            if (onlyIfLossy && (prefix.size until end).any { value[it] == ';'.code.toByte() }) return null

            // RocksDB's formatter escapes string bytes but leaves option
            // separators in the delimiter, which its parser may reject.
            val delimiter = ByteArray(end - prefix.size)
            var input = prefix.size
            var output = 0
            var containsBackslash = false
            while (input < end) {
                val byte = value[input++]
                delimiter[output++] = if (inputStringsEscaped && byte == '\\'.code.toByte()) {
                    if (input == end) return null
                    when (val escaped = value[input++].toInt()) {
                        'n'.code -> '\n'.code.toByte()
                        'r'.code -> '\r'.code.toByte()
                        '\\'.code -> {
                            containsBackslash = true
                            escaped.toByte()
                        }
                        '#'.code, ':'.code -> escaped.toByte()
                        else -> return null
                    }
                } else byte
            }
            if (onlyIfLossy && !containsBackslash) {
                if (output == 0) return null
                val first = delimiter.first().toInt().toChar()
                val last = delimiter[output - 1].toInt().toChar()
                if (!first.isOptionWhitespace() && !last.isOptionWhitespace()) return null
            }
            return StringAppendOperator(delimiter.copyOf(output), registeredConfiguration = null)
        }

        fun fromPersistedName(name: String): StringAppendOperator = when {
            name.startsWith(PERSISTED_PREFIX) -> {
                val bytes = try {
                    name.removePrefix(PERSISTED_PREFIX).hexToByteArray()
                } catch (_: IllegalArgumentException) {
                    throw RocksDBException("Invalid stored Kotlin string append delimiter.")
                }
                StringAppendOperator(bytes, name)
            }
            name.startsWith(LEGACY_PREFIX) && name.endsWith(')') ->
                StringAppendOperator(name.removePrefix(LEGACY_PREFIX).dropLast(1).encodeToByteArray(), name)
            else -> throw RocksDBException("Cannot restore a truncated Kotlin string append delimiter.")
        }
    }
}

actual fun portableStringAppendOperator(delimiter: String): StringAppendOperator =
    StringAppendOperator.portable(delimiter)

private fun String.registeredConfiguration(): ByteArray? {
    // The pinned options formatter omits empty strings. The parser trims edge
    // whitespace, and nested configurable values do not reliably round-trip
    // every escaped character or embedded field separator.
    if (isEmpty() || first().isOptionWhitespace() || last().isOptionWhitespace() ||
        any { it in "\\;{}" }) return null
    return "{id=StringAppendOperator;delimiter=$this;}".encodeModifiedUtf8()
}

private fun Char.isOptionWhitespace(): Boolean = this == ' ' || this in '\t'..'\r'
