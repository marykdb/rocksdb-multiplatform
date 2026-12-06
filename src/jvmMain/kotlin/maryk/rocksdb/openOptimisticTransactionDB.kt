@file:MustUseReturnValues

package maryk.rocksdb

@Throws(RocksDBException::class)
actual fun openOptimisticTransactionDB(
    dbOptions: DBOptions,
    path: String,
    columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
    columnFamilyHandles: MutableList<ColumnFamilyHandle>
): OptimisticTransactionDB =
    openWithColumnFamilyHandles(columnFamilyDescriptors, columnFamilyHandles) { handles ->
        org.rocksdb.OptimisticTransactionDB.open(
            dbOptions.validateOpenOptions(columnFamilyDescriptors), path, columnFamilyDescriptors, handles,
        )
    }

@Throws(RocksDBException::class)
actual fun openOptimisticTransactionDB(
    options: Options,
    path: String
): OptimisticTransactionDB =
    org.rocksdb.OptimisticTransactionDB.open(options.validateOpenOptions(), path)
