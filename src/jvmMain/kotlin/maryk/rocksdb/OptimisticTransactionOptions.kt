package maryk.rocksdb

actual typealias OptimisticTransactionOptions = org.rocksdb.OptimisticTransactionOptions

actual fun OptimisticTransactionOptions.useComparator(comparator: AbstractComparator): OptimisticTransactionOptions {
    check(isOwningHandle() && comparator.isOwningHandle()) { "Transaction options or comparator handle is closed." }
    return setComparator(comparator)
}
