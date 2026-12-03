package maryk.rocksdb

/**
 * String append with the established platform behavior.
 *
 * Native preserves the original Kotlin merge operator and its persisted name. RocksJava
 * uses its registered engine operator. Use [portableStringAppendOperator] with new
 * databases that require byte-for-byte, cross-platform append semantics.
 */
expect class StringAppendOperator : MergeOperator {

    /**
     * Constructs a `StringAppendOperator` with a default delimiter `,`.
     *
     * This constructor is useful when a simple comma-separated concatenation is desired.
     */
    constructor()

    /**
     * Constructs a `StringAppendOperator` with the specified character delimiter.
     * Use [portableStringAppendOperator] for portable Unicode delimiters. The RocksJava
     * character overload converts its argument to one byte.
     *
     * @param delim The character delimiter to use between concatenated strings.
     *
     * **Example:**
     *
     * ```kotlin
     * val mergeOperator = StringAppendOperator(';')
     * ```
     */
    constructor(delim: Char)

    /**
     * Constructs a `StringAppendOperator` with the specified string delimiter.
     *
     * @param delim The string delimiter to use between concatenated strings.
     *
     * **Example:**
     *
     * ```kotlin
     * val mergeOperator = StringAppendOperator("||")
     * ```
     */
    constructor(delim: String)
}

/**
 * Concatenates values byte for byte, including empty operands. Delimiters use RocksJava's
 * modified UTF-8. Delimiters that the engine cannot persist losslessly use a Native callback;
 * RocksJava refuses those callbacks when loading OPTIONS. Keep the existing operator for
 * databases with pending operands written using the legacy Native string append semantics.
 */
expect fun portableStringAppendOperator(delimiter: String = ","): StringAppendOperator
