@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import maryk.asSizeT
import maryk.wrapWithNullErrorThrower
import platform.posix.size_t
import rocksdb.rocksdb_cf_options_apply_old_defaults
import rocksdb.rocksdb_cf_options_optimize_for_small_db
import rocksdb.rocksdb_column_family_handle_get_options
import rocksdb.rocksdb_db_options_optimize_for_small_db
import rocksdb.rocksdb_envoptions_create_from_db
import rocksdb.rocksdb_options_apply_old_defaults
import rocksdb.rocksdb_options_create_cf_only
import rocksdb.rocksdb_options_create_combined
import rocksdb.rocksdb_options_create_db_only
import rocksdb.rocksdb_options_get_compression_per_level
import rocksdb.rocksdb_options_get_max_bytes_for_level_multiplier_additional
import rocksdb.rocksdb_options_get_memtable_factory_name
import rocksdb.rocksdb_options_get_table_factory_name
import rocksdb.rocksdb_options_optimize_for_small_db

internal actual fun DBOptions.combinedOptions(columnFamilyOptions: ColumnFamilyOptions): Options {
    checkOwningHandle()
    columnFamilyOptions.checkOpenForDescriptor()
    return Options(requireOptions(rocksdb_options_create_combined(native, columnFamilyOptions.native)), getEnv()).also {
        it.configuredWalRecoveryFilter = configuredWalRecoveryFilter
        columnFamilyOptions.compactionFilter()?.let(it::setCompactionFilter)
    }
}

internal actual fun Options.databaseOptionsComponent(): DBOptions {
    checkOwningHandle()
    return DBOptions(requireOptions(rocksdb_options_create_db_only(native)), getEnv()).also {
        it.configuredWalRecoveryFilter = configuredWalRecoveryFilter
    }
}

internal actual fun Options.columnFamilyOptionsComponent(): ColumnFamilyOptions {
    checkOwningHandle()
    val filter = compactionFilter().also { it.checkConfiguredCompactionFilter() }
    return ColumnFamilyOptions.wrap(requireOptions(rocksdb_options_create_cf_only(native)), owning = true).also {
        filter?.let(it::setCompactionFilter)
    }
}

internal actual fun DBOptions.derivedEnvironmentOptions(): EnvOptions {
    checkOwningHandle()
    return EnvOptions(checkNotNull(rocksdb_envoptions_create_from_db(native)) {
        "Unable to allocate RocksDB environment options."
    })
}

actual fun ColumnFamilyHandle.readConfiguration(): ColumnFamilyConfiguration = withOwningDatabase(null) {
    val options = wrapWithNullErrorThrower { error ->
        rocksdb_column_family_handle_get_options(native, error)
    }
    ColumnFamilyOptions.wrap(requireOptions(options), owning = true).use { it.configurationSnapshot(getName()) }
}

actual fun Options.levelCompression(): List<CompressionType> {
    checkOwningHandle()
    return readOptionArray(native, ::rocksdb_options_get_compression_per_level).map { getCompressionType(it.toByte()) }
}

actual fun ColumnFamilyOptions.levelCompression(): List<CompressionType> {
    checkOwningHandle()
    return readOptionArray(native, ::rocksdb_options_get_compression_per_level).map { getCompressionType(it.toByte()) }
}

actual fun Options.additionalLevelMultipliers(): IntArray {
    checkOwningHandle()
    return readOptionArray(native, ::rocksdb_options_get_max_bytes_for_level_multiplier_additional)
}

actual fun ColumnFamilyOptions.additionalLevelMultipliers(): IntArray {
    checkOwningHandle()
    return readOptionArray(native, ::rocksdb_options_get_max_bytes_for_level_multiplier_additional)
}

actual fun Options.memtableFactoryName(): String {
    checkOwningHandle()
    return readMemtableFactoryName(native)
}

actual fun ColumnFamilyOptions.memtableFactoryName(): String {
    checkOwningHandle()
    return readMemtableFactoryName(native)
}

actual fun Options.configuredTableFactoryName(): String {
    checkOwningHandle()
    return checkNotNull(rocksdb_options_get_table_factory_name(native)).toKString()
}

actual fun ColumnFamilyOptions.configuredTableFactoryName(): String {
    checkOwningHandle()
    return checkNotNull(rocksdb_options_get_table_factory_name(native)).toKString()
}

actual fun smallDatabaseOptions(): Options = Options().also { rocksdb_options_optimize_for_small_db(it.native) }
actual fun smallDatabaseDbOptions(): DBOptions = DBOptions().also { rocksdb_db_options_optimize_for_small_db(it.native) }
actual fun smallDatabaseColumnFamilyOptions(): ColumnFamilyOptions =
    ColumnFamilyOptions().also { rocksdb_cf_options_optimize_for_small_db(it.native) }

actual fun smallDatabaseColumnFamilyOptions(cache: Cache): ColumnFamilyOptions {
    cache.checkOwningHandle()
    return ColumnFamilyOptions().also {
        rocksdb.rocksdb_cf_options_optimize_for_small_db_with_cache(it.native, cache.native)
    }
}

actual fun legacyOptions(major: Int, minor: Int): Options {
    validateOptionsVersion(major, minor)
    return Options().also { rocksdb_options_apply_old_defaults(it.native, major, minor) }
}

actual fun legacyColumnFamilyOptions(major: Int, minor: Int): ColumnFamilyOptions {
    validateOptionsVersion(major, minor)
    return ColumnFamilyOptions().also { rocksdb_cf_options_apply_old_defaults(it.native, major, minor) }
}

private fun readMemtableFactoryName(options: CPointer<rocksdb_options_t>): String {
    val name = checkNotNull(rocksdb_options_get_memtable_factory_name(options)).toKString()
    // RocksJava normalizes this historical spelling in both options classes.
    return if (name == "HashLinkListRepFactory") "HashLinkedListRepFactory" else name
}

private fun requireOptions(pointer: CPointer<rocksdb_options_t>?): CPointer<rocksdb_options_t> =
    checkNotNull(pointer) { "Unable to obtain RocksDB options." }

private inline fun readOptionArray(
    options: CPointer<rocksdb_options_t>,
    read: (CPointer<rocksdb_options_t>, CPointer<IntVar>?, size_t) -> size_t,
): IntArray {
    val count = read(options, null, 0.asSizeT()).convert<ULong>()
    check(count <= Int.MAX_VALUE.toULong()) { "Too many values in the RocksDB option." }
    return IntArray(count.toInt()).also { values ->
        if (values.isNotEmpty()) {
            values.usePinned {
                check(read(options, it.addressOf(0), values.size.asSizeT()).convert<ULong>() == count) {
                    "RocksDB options changed while reading."
                }
            }
        }
    }
}
