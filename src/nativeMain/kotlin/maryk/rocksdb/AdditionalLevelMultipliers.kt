package maryk.rocksdb

import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.CPointer
import maryk.wrapWithErrorThrower
import rocksdb.rocksdb_get_options_from_string

actual fun Options.configureLevelSizeMultipliers(multipliers: IntArray): Options {
    checkOwningHandle()
    setAdditionalLevelMultipliers(native, multipliers)
    return this
}

actual fun ColumnFamilyOptions.configureLevelSizeMultipliers(multipliers: IntArray): ColumnFamilyOptions {
    checkOwningHandle()
    setAdditionalLevelMultipliers(native, multipliers)
    return this
}

private fun setAdditionalLevelMultipliers(options: CPointer<rocksdb_options_t>, multipliers: IntArray) {
    val serialized = levelSizeMultipliers(multipliers).joinToString(separator = ":", prefix = "{", postfix = "}")
    Unit.wrapWithErrorThrower { error ->
        rocksdb_get_options_from_string(options, "max_bytes_for_level_multiplier_additional=$serialized", options, error)
    }
}
