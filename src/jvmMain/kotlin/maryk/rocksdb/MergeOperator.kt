package maryk.rocksdb

actual typealias MergeOperator = org.rocksdb.MergeOperator

actual fun Options.setUInt64AddMergeOperator(): Options = setMergeOperatorName("uint64add")

actual fun ColumnFamilyOptions.setUInt64AddMergeOperator(): ColumnFamilyOptions =
    setMergeOperatorName("uint64add")
