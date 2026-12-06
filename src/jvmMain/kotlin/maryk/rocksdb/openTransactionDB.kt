@file:MustUseReturnValues

package maryk.rocksdb

@Throws(RocksDBException::class)
actual fun openTransactionDB(
    dbOptions: DBOptions,
    transactionDbOptions: TransactionDBOptions,
    path: String,
    columnFamilyDescriptors: List<ColumnFamilyDescriptor>,
    columnFamilyHandles: MutableList<ColumnFamilyHandle>
): TransactionDB =
    openWithColumnFamilyHandles(columnFamilyDescriptors, columnFamilyHandles) { handles ->
        check(transactionDbOptions.isOwningHandle()) { "Transaction database options are closed." }
        org.rocksdb.TransactionDB.open(
            dbOptions.validateOpenOptions(columnFamilyDescriptors), transactionDbOptions, path, columnFamilyDescriptors, handles,
        )
    }

@Throws(RocksDBException::class)
actual fun openTransactionDB(
    options: Options,
    transactionDbOptions: TransactionDBOptions,
    path: String
): TransactionDB {
    check(transactionDbOptions.isOwningHandle()) { "Transaction database options are closed." }
    return org.rocksdb.TransactionDB.open(options.validateOpenOptions(), transactionDbOptions, path)
}
