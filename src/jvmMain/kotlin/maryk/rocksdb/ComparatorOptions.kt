package maryk.rocksdb

actual typealias ComparatorOptions = org.rocksdb.ComparatorOptions

// JNI copies these defaults into each comparator, and callers cannot mutate the shared value.
private val sharedDefaultComparatorOptions by lazy { ComparatorOptions() }

internal actual fun defaultComparatorOptions(): ComparatorOptions? = sharedDefaultComparatorOptions
