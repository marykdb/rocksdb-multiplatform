package maryk.rocksdb

/**
 * Unsigned bytewise key ordering, ascending or descending.
 *
 * Use [setEngineComparator] for new databases that need the same comparator identity
 * on JVM and Native. The original `setComparator` overload keeps the established
 * platform-specific identity for databases already using it.
 */
expect enum class BuiltinComparator {
    BYTEWISE_COMPARATOR,
    REVERSE_BYTEWISE_COMPARATOR
}

/**
 * Selects the engine comparator for the default column family. The persisted names are
 * `leveldb.BytewiseComparator` (ascending) and `rocksdb.ReverseBytewiseComparator` (descending).
 * Reopen existing databases with the same comparator identity used to create them.
 */
expect fun Options.setEngineComparator(comparator: BuiltinComparator): Options

/** Selects the engine comparator for this column family. See [Options.setEngineComparator]. */
expect fun ColumnFamilyOptions.setEngineComparator(comparator: BuiltinComparator): ColumnFamilyOptions
