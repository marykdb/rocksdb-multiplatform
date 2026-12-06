@file:MustUseReturnValues

package maryk.rocksdb

/**
 * Opens a database containing only the default column family, with separate
 * database and column-family options. The database owns the default handle.
 */
@Throws(RocksDBException::class)
fun openRocksDB(dbOptions: DBOptions, columnFamilyOptions: ColumnFamilyOptions, path: String): RocksDB =
    openRocksDB(
        dbOptions, path,
        listOf(ColumnFamilyDescriptor(defaultColumnFamily, columnFamilyOptions)),
        mutableListOf(),
    )
