package maryk.rocksdb

internal actual fun DBOptions.combinedOptions(columnFamilyOptions: ColumnFamilyOptions): Options {
    check(isOwningHandle() && columnFamilyOptions.isOwningHandle()) { "Options handle is closed." }
    val filter = columnFamilyOptions.compactionFilter().also { it.checkConfiguredCompactionFilter() }
    return Options(this, columnFamilyOptions).also { copy ->
        (walFilter() as? org.rocksdb.AbstractWalFilter)?.let(copy::setWalFilter)
        filter?.let(copy::setCompactionFilter)
    }
}

internal actual fun Options.databaseOptionsComponent(): DBOptions {
    check(isOwningHandle()) { "Options handle is closed." }
    return DBOptions(this).also { copy ->
        getEnv()?.let(copy::setEnv)
        (walFilter() as? org.rocksdb.AbstractWalFilter)?.let(copy::setWalFilter)
    }
}

internal actual fun Options.columnFamilyOptionsComponent(): ColumnFamilyOptions {
    check(isOwningHandle()) { "Options handle is closed." }
    val filter = compactionFilter().also { it.checkConfiguredCompactionFilter() }
    return ColumnFamilyOptions(this).also { copy -> filter?.let(copy::setCompactionFilter) }
}

internal actual fun DBOptions.derivedEnvironmentOptions(): EnvOptions {
    check(isOwningHandle()) { "Options handle is closed." }
    return EnvOptions(this)
}

actual fun ColumnFamilyHandle.readConfiguration(): ColumnFamilyConfiguration {
    check(isOwningHandle() || isLiveBorrowedDefaultFamily()) { "Column-family handle is closed." }
    val descriptor = getDescriptor()
    return descriptor.getOptions().use { it.configurationSnapshot(descriptor.getName()) }
}

actual fun Options.levelCompression(): List<CompressionType> {
    check(isOwningHandle())
    return compressionPerLevel().toList()
}

actual fun ColumnFamilyOptions.levelCompression(): List<CompressionType> {
    check(isOwningHandle())
    return compressionPerLevel().toList()
}

actual fun Options.additionalLevelMultipliers(): IntArray {
    check(isOwningHandle())
    return maxBytesForLevelMultiplierAdditional()
}

actual fun ColumnFamilyOptions.additionalLevelMultipliers(): IntArray {
    check(isOwningHandle())
    return maxBytesForLevelMultiplierAdditional()
}

actual fun Options.memtableFactoryName(): String {
    check(isOwningHandle())
    return memTableFactoryName()
}

actual fun ColumnFamilyOptions.memtableFactoryName(): String {
    check(isOwningHandle())
    return memTableFactoryName()
}

actual fun Options.configuredTableFactoryName(): String {
    check(isOwningHandle())
    return this.tableFactoryName()
}

actual fun ColumnFamilyOptions.configuredTableFactoryName(): String {
    check(isOwningHandle())
    return this.tableFactoryName()
}

actual fun smallDatabaseOptions(): Options = Options().optimizeForSmallDb()
actual fun smallDatabaseDbOptions(): DBOptions = DBOptions().optimizeForSmallDb()
actual fun smallDatabaseColumnFamilyOptions(): ColumnFamilyOptions = ColumnFamilyOptions().optimizeForSmallDb()

actual fun smallDatabaseColumnFamilyOptions(cache: Cache): ColumnFamilyOptions {
    check(cache.isOwningHandle()) { "Cache handle is closed." }
    return ColumnFamilyOptions().optimizeForSmallDb(cache)
}

actual fun legacyOptions(major: Int, minor: Int): Options {
    validateOptionsVersion(major, minor)
    return Options().oldDefaults(major, minor)
}

actual fun legacyColumnFamilyOptions(major: Int, minor: Int): ColumnFamilyOptions {
    validateOptionsVersion(major, minor)
    return ColumnFamilyOptions().oldDefaults(major, minor)
}
