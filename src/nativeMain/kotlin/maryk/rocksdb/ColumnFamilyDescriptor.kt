package maryk.rocksdb

actual class ColumnFamilyDescriptor actual constructor(
    private val columnFamilyName: ByteArray,
    private val columnFamilyOptions: ColumnFamilyOptions
) {
    actual constructor(columnFamilyName: ByteArray) : this(columnFamilyName, ColumnFamilyOptions())

    actual fun getName() = columnFamilyName

    actual fun getOptions() = columnFamilyOptions

    override fun equals(other: Any?): Boolean =
        other is ColumnFamilyDescriptor &&
            columnFamilyName.contentEquals(other.columnFamilyName) &&
            columnFamilyOptions.native == other.columnFamilyOptions.native

    override fun hashCode(): Int =
        31 * columnFamilyOptions.native.hashCode() + columnFamilyName.contentHashCode()
}
