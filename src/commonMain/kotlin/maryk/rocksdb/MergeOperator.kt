package maryk.rocksdb

/**
 * MergeOperator holds an operator to be applied when compacting
 * two merge operands held under the same key in order to obtain a single
 * value.
 */
expect abstract class MergeOperator : RocksObject

/** Installs RocksDB's built-in sum of unsigned 64-bit little-endian values. */
expect fun Options.setUInt64AddMergeOperator(): Options

/** Installs RocksDB's built-in sum of unsigned 64-bit little-endian values. */
expect fun ColumnFamilyOptions.setUInt64AddMergeOperator(): ColumnFamilyOptions
