package maryk.rocksdb

/**
 * Copies the engine configuration into an independently closeable options object.
 * The copy shares configured resources such as caches, statistics, and callbacks.
 * Keep externally managed resources open while either configuration or a database
 * uses them. Do not modify or close the source while copying.
 */
expect fun Options.copyOptions(): Options

/** Copies DB configuration with the shared-resource rules of [Options.copyOptions]. */
expect fun DBOptions.copyOptions(): DBOptions

/** Copies column-family configuration with the shared-resource rules of [Options.copyOptions]. */
expect fun ColumnFamilyOptions.copyOptions(): ColumnFamilyOptions

/** Copies the write settings into an independently closeable object. */
expect fun WriteOptions.copyOptions(): WriteOptions

/**
 * Copies the portable read settings, bounds, timestamps, snapshot, and table
 * filter. Keep any supplied snapshot, slices, and filter open and unmodified
 * for as long as the copy or its iterators use them.
 */
expect fun ReadOptions.copyPortableOptions(): ReadOptions

/**
 * Copies all read settings supported by the current engine binding, including
 * platform-specific settings where present. Keep supplied snapshots, slices,
 * and table filters open and unmodified while the copy or its iterators use them.
 */
expect fun ReadOptions.copyOptions(): ReadOptions
