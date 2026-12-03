@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package maryk.rocksdb

import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.CPointer
import maryk.rocksdb.util.BytewiseComparator
import maryk.rocksdb.util.ReverseBytewiseComparator
import maryk.wrapWithErrorThrower
import rocksdb.rocksdb_get_options_from_string

actual enum class BuiltinComparator {
    BYTEWISE_COMPARATOR,
    REVERSE_BYTEWISE_COMPARATOR
}

internal const val BYTEWISE_COMPARATOR_NAME = "leveldb.BytewiseComparator"
internal const val REVERSE_BYTEWISE_COMPARATOR_NAME = "rocksdb.ReverseBytewiseComparator"

internal fun BuiltinComparator.installOn(options: CPointer<rocksdb_options_t>) {
    val name = when (this) {
        BuiltinComparator.BYTEWISE_COMPARATOR -> BYTEWISE_COMPARATOR_NAME
        BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR -> REVERSE_BYTEWISE_COMPARATOR_NAME
    }
    // The bundled C API exposes custom comparator handles. The RocksDB options
    // parser resolves these fixed names to the same static comparators as RocksJava.
    wrapWithErrorThrower { error ->
        rocksdb_get_options_from_string(options, "comparator=$name", options, error)
    }
}

internal fun BuiltinComparator.legacyNativeComparator(): AbstractComparator = when (this) {
    BuiltinComparator.BYTEWISE_COMPARATOR -> BytewiseComparator(null)
    BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR -> ReverseBytewiseComparator(null)
}

actual fun Options.setEngineComparator(comparator: BuiltinComparator): Options =
    installEngineComparator(comparator)

actual fun ColumnFamilyOptions.setEngineComparator(comparator: BuiltinComparator): ColumnFamilyOptions =
    installEngineComparator(comparator)
