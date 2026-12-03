package maryk.rocksdb

actual typealias MutableColumnFamilyOptions = org.rocksdb.MutableColumnFamilyOptions

actual typealias MutableColumnFamilyOptionsBuilder =
    org.rocksdb.MutableColumnFamilyOptions.MutableColumnFamilyOptionsBuilder

private val columnFamilyOptionTypes = mutableOptionTypes(
    org.rocksdb.MutableColumnFamilyOptions.MemtableOption.entries +
        org.rocksdb.MutableColumnFamilyOptions.CompactionOption.entries +
        org.rocksdb.MutableColumnFamilyOptions.BlobOption.entries +
        org.rocksdb.MutableColumnFamilyOptions.MiscOption.entries,
)

actual fun mutableColumnFamilyOptionsBuilder(): MutableColumnFamilyOptionsBuilder =
    org.rocksdb.MutableColumnFamilyOptions.builder()

actual fun parseMutableColumnFamilyOptions(
    str: String,
    ignoreUnknown: Boolean
): MutableColumnFamilyOptionsBuilder {
    val options = str.normalizeMutableOptionValues { name, value ->
        val normalized = normalizeMutableOptionValue(value, columnFamilyOptionTypes[name])
        normalizeCompactionAgeOptionValue(name, normalized)
    }
    return org.rocksdb.MutableColumnFamilyOptions.parse(options, ignoreUnknown)
}
