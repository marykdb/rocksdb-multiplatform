@file:MustUseReturnValues

package maryk.rocksdb

import java.util.Properties

@Throws(RocksDBException::class)
internal actual fun optionsFromBooleanProperties(properties: Map<RocksDBBooleanProperty, Boolean>): Options {
    if (properties.isEmpty()) return Options()
    loadRocksDBLibrary()

    val database = Properties()
    val columnFamily = Properties()
    for ((property, value) in properties) {
        val target = if (property.isDatabaseOption) database else columnFamily
        target.setProperty(property.propertyName, value.toString())
    }

    val dbOptions = if (database.isEmpty) DBOptions()
        else DBOptions.getDBOptionsFromProps(database) ?: rejectedOptions(database)
    dbOptions.use {
        val cfOptions = if (columnFamily.isEmpty) ColumnFamilyOptions()
            else ColumnFamilyOptions.getColumnFamilyOptionsFromProps(columnFamily)
                ?: rejectedOptions(columnFamily)
        cfOptions.use { return Options(dbOptions, cfOptions) }
    }
}

private fun rejectedOptions(properties: Properties): Nothing =
    throw RocksDBException(
        Status(
            StatusCode.InvalidArgument,
            StatusSubCode.None,
            "RocksDB rejected options ${properties.stringPropertyNames().sorted().joinToString()}",
        ),
    )
