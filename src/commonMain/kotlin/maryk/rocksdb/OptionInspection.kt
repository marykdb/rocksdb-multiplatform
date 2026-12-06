package maryk.rocksdb

internal fun AbstractCompactionFilter<*>?.checkConfiguredCompactionFilter() {
    check(this == null || isOwningHandle()) { "Compaction filter is closed." }
}

/**
 * Runs [block] with a copy combining these database options and [columnFamilyOptions].
 * Keep both inputs and their attached resources open and unchanged during [block].
 * The combined options and any database opened with them are scoped to [block].
 */
fun <T> DBOptions.withCombinedOptions(
    columnFamilyOptions: ColumnFamilyOptions,
    block: (Options) -> T,
): T = combinedOptions(columnFamilyOptions).use(block)

/**
 * Runs [block] with separate copies of the database and column-family settings.
 * Keep these options and their attached resources open and unchanged during [block].
 * Close any resource opened with the option copies before returning from [block].
 */
fun <T> Options.withOptionComponents(block: (DBOptions, ColumnFamilyOptions) -> T): T =
    databaseOptionsComponent().use { db ->
        columnFamilyOptionsComponent().use { cf -> block(db, cf) }
    }

/**
 * Runs [block] with file I/O settings derived from these database options.
 * Keep the source options and their rate limiter open until [block] returns.
 */
fun <T> DBOptions.withEnvironmentOptions(block: (EnvOptions) -> T): T =
    derivedEnvironmentOptions().use(block)

/** Copied settings read from one live column-family descriptor. */
class ColumnFamilyConfiguration internal constructor(
    name: ByteArray,
    val writeBufferSize: Long,
    val numLevels: Int,
    val compression: CompressionType,
    val memtableFactory: String,
    val tableFactory: String,
    val levelCompactionDynamicLevelBytes: Boolean,
    val maxBytesForLevelBase: Long,
    val maxBytesForLevelMultiplier: Double,
    val targetFileSizeBase: Long,
    val targetFileSizeMultiplier: Int,
    val disableAutoCompactions: Boolean,
    val level0FileNumCompactionTrigger: Int,
    val level0SlowdownWritesTrigger: Int,
    val level0StopWritesTrigger: Int,
    val maxCompactionBytes: Long,
    val softPendingCompactionBytesLimit: Long,
    val hardPendingCompactionBytesLimit: Long,
    compressionLevels: List<CompressionType>,
    levelMultipliers: IntArray,
) {
    private val nameBytes = name.copyOf()
    private val compressionByLevel = compressionLevels.toList()
    private val multipliersByLevel = levelMultipliers.copyOf()

    /** Returns the binary column-family name. */
    fun name(): ByteArray = nameBytes.copyOf()

    /** Returns the configured per-level compression. An empty list means no per-level overrides. */
    fun levelCompression(): List<CompressionType> = compressionByLevel.toList()

    /** Returns the stored additional multipliers for static level sizing. */
    fun additionalLevelMultipliers(): IntArray = multipliersByLevel.copyOf()
}

/**
 * Captures the current settings of an open column family on a primary database.
 * The returned values remain valid after closing the handle and the database.
 * The caller must prevent either from closing during this operation.
 */
expect fun ColumnFamilyHandle.readConfiguration(): ColumnFamilyConfiguration

internal fun ColumnFamilyOptions.configurationSnapshot(name: ByteArray) = ColumnFamilyConfiguration(
    name = name,
    writeBufferSize = writeBufferSize(),
    numLevels = numLevels(),
    compression = compressionType(),
    memtableFactory = memtableFactoryName(),
    tableFactory = configuredTableFactoryName(),
    levelCompactionDynamicLevelBytes = levelCompactionDynamicLevelBytes(),
    maxBytesForLevelBase = maxBytesForLevelBase(),
    maxBytesForLevelMultiplier = maxBytesForLevelMultiplier(),
    targetFileSizeBase = targetFileSizeBase(),
    targetFileSizeMultiplier = targetFileSizeMultiplier(),
    disableAutoCompactions = disableAutoCompactions(),
    level0FileNumCompactionTrigger = level0FileNumCompactionTrigger(),
    level0SlowdownWritesTrigger = level0SlowdownWritesTrigger(),
    level0StopWritesTrigger = level0StopWritesTrigger(),
    maxCompactionBytes = maxCompactionBytes(),
    softPendingCompactionBytesLimit = softPendingCompactionBytesLimit(),
    hardPendingCompactionBytesLimit = hardPendingCompactionBytesLimit(),
    compressionLevels = levelCompression(),
    levelMultipliers = additionalLevelMultipliers(),
)

/** Reads the configured per-level compression types into a detached list. */
expect fun Options.levelCompression(): List<CompressionType>
expect fun ColumnFamilyOptions.levelCompression(): List<CompressionType>

/** Reads the configured extra level-size multipliers into a detached array. */
expect fun Options.additionalLevelMultipliers(): IntArray
expect fun ColumnFamilyOptions.additionalLevelMultipliers(): IntArray

/** Name reported by the configured engine factory. */
expect fun Options.memtableFactoryName(): String
expect fun ColumnFamilyOptions.memtableFactoryName(): String
expect fun Options.configuredTableFactoryName(): String
expect fun ColumnFamilyOptions.configuredTableFactoryName(): String

/** Creates options using the engine's small-database preset. */
expect fun smallDatabaseOptions(): Options
expect fun smallDatabaseDbOptions(): DBOptions
expect fun smallDatabaseColumnFamilyOptions(): ColumnFamilyOptions

/** Creates small-database column-family options using the given block cache. */
expect fun smallDatabaseColumnFamilyOptions(cache: Cache): ColumnFamilyOptions

/** Creates options using the engine defaults for the requested version. */
expect fun legacyOptions(major: Int, minor: Int): Options
expect fun legacyColumnFamilyOptions(major: Int, minor: Int): ColumnFamilyOptions

internal fun validateOptionsVersion(major: Int, minor: Int) {
    require(major > 0 && minor >= 0) { "Invalid RocksDB version $major.$minor" }
}

internal expect fun DBOptions.combinedOptions(columnFamilyOptions: ColumnFamilyOptions): Options
internal expect fun Options.databaseOptionsComponent(): DBOptions
internal expect fun Options.columnFamilyOptionsComponent(): ColumnFamilyOptions
internal expect fun DBOptions.derivedEnvironmentOptions(): EnvOptions
