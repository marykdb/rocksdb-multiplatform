package maryk.rocksdb

actual fun Options.configureLevelSizeMultipliers(multipliers: IntArray): Options {
    check(isOwningHandle()) { "Options are closed." }
    return setMaxBytesForLevelMultiplierAdditional(levelSizeMultipliers(multipliers))
}

actual fun ColumnFamilyOptions.configureLevelSizeMultipliers(multipliers: IntArray): ColumnFamilyOptions {
    check(isOwningHandle()) { "Column family options are closed." }
    return setMaxBytesForLevelMultiplierAdditional(levelSizeMultipliers(multipliers))
}
