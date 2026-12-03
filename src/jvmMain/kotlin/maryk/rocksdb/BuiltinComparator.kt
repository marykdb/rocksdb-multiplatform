package maryk.rocksdb

actual typealias BuiltinComparator = org.rocksdb.BuiltinComparator

actual fun Options.setEngineComparator(comparator: BuiltinComparator): Options =
    setComparator(comparator)

actual fun ColumnFamilyOptions.setEngineComparator(comparator: BuiltinComparator): ColumnFamilyOptions =
    setComparator(comparator)
