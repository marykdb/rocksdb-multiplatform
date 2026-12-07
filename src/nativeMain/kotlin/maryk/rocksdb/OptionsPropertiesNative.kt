@file:MustUseReturnValues

package maryk.rocksdb

import maryk.wrapWithErrorThrower
import rocksdb.rocksdb_get_options_from_string

@Throws(RocksDBException::class)
internal actual fun optionsFromBooleanProperties(properties: Map<RocksDBBooleanProperty, Boolean>): Options {
    val options = Options()
    if (properties.isEmpty()) return options

    try {
        val text = properties.entries.joinToString(";") { (property, value) -> "${property.propertyName}=$value" }
        options.wrapWithErrorThrower { error ->
            rocksdb_get_options_from_string(native, text, native, error)
        }
        return options
    } catch (failure: Throwable) {
        options.close()
        throw failure
    }
}
