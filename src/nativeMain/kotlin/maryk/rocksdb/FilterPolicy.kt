@file:MustUseReturnValues

package maryk.rocksdb

import cnames.structs.rocksdb_filterpolicy_t
import kotlinx.cinterop.CPointer
import maryk.wrapWithErrorThrower
import rocksdb.rocksdb_get_options_from_string

actual abstract class FilterPolicy : RocksObject() {
    /** Creates a separate policy whose ownership is transferred to the table options. */
    internal open fun createNativeCopy(): CPointer<rocksdb_filterpolicy_t> =
        error("This filter policy does not provide a Native policy factory")
}

@Throws(RocksDBException::class)
actual fun columnFamilyOptionsWithRibbonFilter(
    bloomEquivalentBitsPerKey: Double,
    bloomBeforeLevel: Int,
): ColumnFamilyOptions {
    val table = ribbonTableProperty(bloomEquivalentBitsPerKey, bloomBeforeLevel)
    val options = ColumnFamilyOptions()
    try {
        options.wrapWithErrorThrower { error ->
            rocksdb_get_options_from_string(native, "block_based_table_factory=$table", native, error)
        }
        return options
    } catch (failure: Throwable) {
        options.close()
        throw failure
    }
}
