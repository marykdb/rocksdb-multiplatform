@file:MustUseReturnValues

package maryk.rocksdb

/**
 * Creates column-family options with a block-based table and the built-in
 * Ribbon filter. [bloomEquivalentBitsPerKey] selects the equivalent Bloom
 * false-positive rate and must be between 1 and 100. [bloomBeforeLevel]
 * selects the first level that uses Ribbon. Use -1 to include memtable
 * flushes. Apply remaining column-family settings before opening.
 */
@Throws(RocksDBException::class)
expect fun columnFamilyOptionsWithRibbonFilter(
    bloomEquivalentBitsPerKey: Double = 10.0,
    bloomBeforeLevel: Int = 0,
): ColumnFamilyOptions

internal fun ribbonTableProperty(bitsPerKey: Double, bloomBeforeLevel: Int): String {
    require(bitsPerKey in 1.0..100.0) { "Bloom-equivalent bits per key must be between 1 and 100" }
    require(bloomBeforeLevel >= -1) { "The first Ribbon level must be at least -1" }
    return "{filter_policy=ribbonfilter:$bitsPerKey:$bloomBeforeLevel}"
}
