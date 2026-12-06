package maryk.rocksdb

/**
 * Helpers for reading RocksDB options files into live option instances.
 *
 * Loading fails if the destination list rejects a column-family descriptor.
 *
 * With host OPTIONS files, Native restores known Kotlin callbacks and RocksJava
 * rejects merge operators it cannot safely restore. On RocksJava, reattach
 * application-defined comparators to the loaded options before opening a database.
 *
 * Use the overload with `configureColumnFamily` for environments whose OPTIONS
 * bytes the bindings cannot inspect, such as [MemEnv]. That overload requires
 * the caller to provide any required application callbacks before opening.
 */
expect object OptionsUtil {
    @Throws(RocksDBException::class)
    fun loadLatestOptions(
        configOptions: ConfigOptions,
        dbPath: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>
    )

    @Throws(RocksDBException::class)
    fun loadOptionsFromFile(
        configOptions: ConfigOptions,
        optionsFilePath: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>
    )

    /**
     * Reads one OPTIONS file through the configured environment. The engine can omit
     * unregistered callbacks. Restore the original callbacks for each family in
     * [configureColumnFamily] before opening the database.
     */
    @Throws(RocksDBException::class)
    fun loadOptionsFromFile(
        configOptions: ConfigOptions,
        optionsFilePath: String,
        configureColumnFamily: (ColumnFamilyDescriptor) -> Unit,
    ): LoadedOptions

    /**
     * Loads one OPTIONS generation with RocksDB's latest-file and manifest selection,
     * then configures callbacks. Use the same environment in [configOptions] and [env].
     */
    @Throws(RocksDBException::class)
    fun loadLatestOptions(
        configOptions: ConfigOptions,
        dbPath: String,
        env: Env,
        configureColumnFamily: (ColumnFamilyDescriptor) -> Unit,
    ): LoadedOptions

    @Throws(RocksDBException::class)
    fun getLatestOptionsFileName(dbPath: String, env: Env): String
}

internal fun verifyLatestOptionsFile(expected: String, actual: String, dbPath: String) {
    if (expected != actual) {
        throw RocksDBException("The selected OPTIONS file in '$dbPath' changed while loading.")
    }
}

internal fun verifyLatestOptionsFamilies(selected: Set<String>, loaded: Collection<String>, path: String) {
    if (!loaded.containsAll(selected)) {
        throw RocksDBException("The OPTIONS snapshot at '$path' is missing a selected column family.")
    }
}

/**
 * Owns the DB and column-family options from a single OPTIONS load. Keep this bundle
 * open until any database opened with its options has closed.
 */
class LoadedOptions internal constructor(
    val dbOptions: DBOptions,
    val columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
) : AutoCloseable {
    override fun close() {
        try {
            columnFamilyDescriptors.forEach { it.getOptions().close() }
        } finally {
            dbOptions.close()
        }
    }
}

internal inline fun loadOwnedOptions(
    configureColumnFamily: (ColumnFamilyDescriptor) -> Unit,
    load: (DBOptions, MutableList<ColumnFamilyDescriptor>) -> Unit,
): LoadedOptions {
    val descriptors = mutableListOf<ColumnFamilyDescriptor>()
    val options = LoadedOptions(DBOptions(), descriptors)
    try {
        load(options.dbOptions, descriptors)
        for (descriptor in descriptors) {
            configureColumnFamily(descriptor)
            check(descriptor.getOptions().isOwningHandle()) { "RocksDB column-family options are closed." }
        }
        return options
    } catch (failure: Throwable) {
        try {
            options.close()
        } catch (cleanupFailure: Throwable) {
            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}
