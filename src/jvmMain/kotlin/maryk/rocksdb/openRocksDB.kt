@file:MustUseReturnValues

package maryk.rocksdb

actual fun openRocksDB(path: String) = RocksDB.open(path)

actual fun openRocksDB(options: Options, path: String) = RocksDB.open(options.validateOpenOptions(), path)

actual fun openRocksDB(
    path: String,
    columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
    columnFamilyHandles: MutableList<ColumnFamilyHandle>
) = openWithColumnFamilyHandles(columnFamilyDescriptors, columnFamilyHandles) { handles ->
    RocksDB.open(path, columnFamilyDescriptors, handles)
}

actual fun openRocksDB(
    options: DBOptions,
    path: String,
    columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
    columnFamilyHandles: MutableList<ColumnFamilyHandle>
) = openWithColumnFamilyHandles(columnFamilyDescriptors, columnFamilyHandles) { handles ->
    RocksDB.open(options.validateOpenOptions(columnFamilyDescriptors), path, columnFamilyDescriptors, handles)
}

actual fun openAsSecondaryRocksDB(
    options: Options,
    path: String,
    secondaryPath: String
) = RocksDB.openAsSecondary(options.validateOpenOptions(), path, secondaryPath)

actual fun openAsSecondaryRocksDB(
    options: DBOptions,
    path: String,
    secondaryPath: String,
    columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
    columnFamilyHandles: MutableList<ColumnFamilyHandle>
) = openWithColumnFamilyHandles(columnFamilyDescriptors, columnFamilyHandles) { handles ->
    RocksDB.openAsSecondary(
        options.validateOpenOptions(columnFamilyDescriptors), path, secondaryPath, columnFamilyDescriptors, handles,
    )
}

actual fun openReadOnlyRocksDB(path: String) =
    RocksDB.openReadOnly(path)

actual fun openReadOnlyRocksDB(
    path: String,
    columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
    columnFamilyHandles: MutableList<ColumnFamilyHandle>
) = openWithColumnFamilyHandles(columnFamilyDescriptors, columnFamilyHandles) { handles ->
    RocksDB.openReadOnly(path, columnFamilyDescriptors, handles)
}

actual fun openReadOnlyRocksDB(options: Options, path: String) =
    RocksDB.openReadOnly(options.validateOpenOptions(), path)

actual fun openReadOnlyRocksDB(
    options: DBOptions,
    path: String,
    columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
    columnFamilyHandles: MutableList<ColumnFamilyHandle>
) = openWithColumnFamilyHandles(columnFamilyDescriptors, columnFamilyHandles) { handles ->
    RocksDB.openReadOnly(options.validateOpenOptions(columnFamilyDescriptors), path, columnFamilyDescriptors, handles)
}

internal inline fun <Database : RocksDB> openWithColumnFamilyHandles(
    descriptors: List<ColumnFamilyDescriptor>,
    output: MutableList<ColumnFamilyHandle>,
    open: (MutableList<ColumnFamilyHandle>) -> Database,
): Database {
    for (descriptor in descriptors) {
        val options = descriptor.getOptions()
        check(options.isOwningHandle()) { "Column-family options are closed." }
        options.compactionFilter().checkConfiguredCompactionFilter()
    }
    val outputStartSize = output.size
    // RocksJava takes ownership of all handles in this list and indexes it from zero.
    val handles = ArrayList<ColumnFamilyHandle>()
    val db = open(handles)
    try {
        for (handle in handles) {
            check(output.add(handle)) { "The output list rejected a column family handle." }
        }
        return db
    } catch (failure: Throwable) {
        try {
            while (output.size > outputStartSize) {
                output.removeAt(output.lastIndex)
            }
        } catch (cleanupFailure: Throwable) {
            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
        }
        try {
            db.close()
        } catch (cleanupFailure: Throwable) {
            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}
