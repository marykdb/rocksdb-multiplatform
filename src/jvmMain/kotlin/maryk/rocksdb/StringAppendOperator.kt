package maryk.rocksdb

actual typealias StringAppendOperator = org.rocksdb.StringAppendOperator

actual fun portableStringAppendOperator(delimiter: String): StringAppendOperator =
    StringAppendOperator(delimiter)
