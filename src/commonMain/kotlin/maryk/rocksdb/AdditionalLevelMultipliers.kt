package maryk.rocksdb

/**
 * Sets positive additional multipliers by level for static level sizing. An empty
 * array restores neutral multipliers. Dynamic level sizing ignores this setting.
 * Read the stored setting from [RocksDB.effectiveColumnFamilyOptions].
 */
expect fun Options.configureLevelSizeMultipliers(multipliers: IntArray): Options

/** Configures the same static level-sizing setting on a named family. */
expect fun ColumnFamilyOptions.configureLevelSizeMultipliers(multipliers: IntArray): ColumnFamilyOptions

/**
 * Starts a partial column-family update with positive, whole-number level sizing.
 * A null argument leaves that setting out of the update. An empty
 * [additionalLevelMultipliers] array resets the additional multipliers to one.
 * RocksDB uses the additional multipliers only with static level sizing.
 *
 * Set any other fields on the returned builder before building and applying
 * the update with [RocksDB.setOptions].
 */
fun mutableLevelSizingOptionsBuilder(
    maxBytesForLevelMultiplier: Int? = null,
    additionalLevelMultipliers: IntArray? = null,
): MutableColumnFamilyOptionsBuilder {
    val options = buildList {
        maxBytesForLevelMultiplier?.let { multiplier ->
            require(multiplier > 0) { "The level size multiplier must be positive." }
            add("max_bytes_for_level_multiplier=$multiplier")
        }
        additionalLevelMultipliers?.let { multipliers ->
            val value = levelSizeMultipliers(multipliers).joinToString(":")
            add("max_bytes_for_level_multiplier_additional=$value")
        }
    }

    // The pinned RocksJava parser accepts integers for the scalar multiplier.
    // Its corresponding typed setter passes a double and rejects the update.
    return if (options.isEmpty()) mutableColumnFamilyOptionsBuilder()
    else parseMutableColumnFamilyOptions(options.joinToString(";"))
}

internal fun levelSizeMultipliers(multipliers: IntArray): IntArray {
    require(multipliers.all { it > 0 }) { "Additional level size multipliers must be positive." }
    return if (multipliers.isEmpty()) intArrayOf(1) else multipliers
}
