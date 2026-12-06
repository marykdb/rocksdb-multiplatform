@file:MustUseReturnValues

package maryk.rocksdb

import java.util.Properties

/**
 * Filters are stored in rocksdb and are consulted automatically
 * by rocksdb to decide whether or not to read some
 * information from disk. In many cases, a filter can cut down the
 * number of disk seeks form a handful to a single disk seek per
 * DB::Get() call.
 */
actual typealias FilterPolicy = org.rocksdb.Filter

@Throws(RocksDBException::class)
actual fun columnFamilyOptionsWithRibbonFilter(
    bloomEquivalentBitsPerKey: Double,
    bloomBeforeLevel: Int,
): ColumnFamilyOptions {
    val table = ribbonTableProperty(bloomEquivalentBitsPerKey, bloomBeforeLevel)
    loadRocksDBLibrary()
    val properties = Properties().apply { setProperty("block_based_table_factory", table) }
    return ColumnFamilyOptions.getColumnFamilyOptionsFromProps(properties)
        ?: throw RocksDBException("RocksDB rejected the Ribbon filter configuration.")
}
