package maryk.rocksdb

actual typealias MutableDBOptions = org.rocksdb.MutableDBOptions

actual typealias MutableDBOptionsBuilder =
    org.rocksdb.MutableDBOptions.MutableDBOptionsBuilder

private val databaseOptionTypes = mutableOptionTypes(org.rocksdb.MutableDBOptions.DBOption.entries)

actual fun mutableDBOptionsBuilder(): MutableDBOptionsBuilder =
    org.rocksdb.MutableDBOptions.builder()

actual fun parseMutableDBOptions(
    str: String,
    ignoreUnknown: Boolean
): MutableDBOptionsBuilder {
    val options = str.normalizeMutableOptionValues { name, value ->
        normalizeMutableOptionValue(value, databaseOptionTypes[name])
    }
    return org.rocksdb.MutableDBOptions.parse(options, ignoreUnknown)
}
