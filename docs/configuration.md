# Common configuration examples

This guide covers options structure, resource ownership, and selected configuration patterns in the
common Kotlin API. See the [API source](../src/commonMain/kotlin/maryk/rocksdb) for individual settings.
Examples assume imports from `maryk.rocksdb`.

## Choosing options

| Type | Purpose |
| --- | --- |
| `Options` | Database and default column-family settings for `openRocksDB(options, path)`. |
| `DBOptions` | Database-wide settings when opening with explicit column-family descriptors. |
| `ColumnFamilyOptions` | Settings for one column family, supplied through `ColumnFamilyDescriptor(name, options)`. |
| `BlockBasedTableConfig` | SST table settings, attached to `Options` or `ColumnFamilyOptions` with `setTableFormatConfig(...)`. |

Configure options before opening the database. For a new database, explicitly call
`setCreateIfMissing(true)` when supplying your own options. When opening with descriptors,
`DBOptions.setCreateMissingColumnFamilies(true)` also allows missing column families to be created.
Read-write opens must include descriptors for every existing column family, including the default.
See [ResourceConfigurationTest](../src/commonTest/kotlin/maryk/rocksdb/ResourceConfigurationTest.kt)
for an example using `DBOptions`, descriptors, and column-family handles.

A table configuration is applied when `setTableFormatConfig(...)` creates a table factory. Changing
the configuration object afterward does not update factories already configured from it. Configure
it first, then attach it to the relevant options.

## Resource ownership

Use nested `use` blocks to close the database before its options, and the options before any
caller-owned resources they reference. If a resource is shared across several databases, keep it
open until all those databases and their options have closed.

| Resource | Lifetime and ownership |
| --- | --- |
| Block/row caches, Bloom filters, loggers | Keep open until the databases and options using them have closed. |
| Rate limiters, compaction limiters, SST partitioner factories | Caller-owned resources; keep them outside the options and database `use` blocks. |
| Persistent caches | Factories retain shared ownership of the cache. Its environment and logger must outlive all using databases, options, and caches, even if the caller's cache handle has already closed. |
| Comparators on Native | Options and database/SST/index owners retain separate references. Reusing options preserves the comparator; the native callback is freed after the final owner closes. |
| Merge operators on Native | Attaching an operator transfers ownership to RocksDB. Use a fresh operator instance for each options instance; do not reattach it to other options. |

Use `ColumnFamilyOptions.setCompactionFilterFactory(...)` to create a filter for each compaction.
Prefer a factory for frequently reopened databases using `RemoveEmptyValueCompactionFilter` or
a filter with TTL. RocksDB can retain allocations when persisting `OPTIONS` for these direct filters.

`BlockBasedTableConfig` is a configuration wrapper and does not need a `use` block. Its filters and
caches have their own lifetimes, as shown below.

## Copying and inspecting options

Use `copyOptions()` for an independently owned options object, and keep caller-owned
attachments open while the copy uses them. Use `ColumnFamilyHandle.readConfiguration()`
for a detached snapshot of the live family name, compression, and level sizing. Apply supported
level-sizing changes with `mutableLevelSizingOptionsBuilder(...)` and `RocksDB.setOptions(...)`.

`OptionsUtil.loadLatestOptions(...)` uses RocksDB's current options selection. Load an explicit
OPTIONS file to inspect a historical configuration. Supply the original comparator and merge
callbacks when reopening a database that uses application-defined behavior.

## Block cache

Attach an in-memory block cache through `BlockBasedTableConfig`. The capacity is in bytes; the
64 MiB value below is an example, not a workload-specific recommendation.

```kotlin
LRUCache(64L * 1024 * 1024).use { cache ->
    val tableConfig = BlockBasedTableConfig().setBlockCache(cache)
    Options().setCreateIfMissing(true).setTableFormatConfig(tableConfig).use { options ->
        openRocksDB(options, "path_to_store_on_disk").use { db ->
            val key = "key".encodeToByteArray()
            db.put(key, "value".encodeToByteArray())
            println(db.get(key)?.decodeToString())
        }
    }
}
```

The cache can be shared across table configurations. For a specific column family, attach its
`BlockBasedTableConfig` through `ColumnFamilyOptions.setTableFormatConfig(...)` instead.

`Options.setRowCache(...)` and `DBOptions.setRowCache(...)` configure a separate lookup cache.
`BlockBasedTableConfig.setPersistentCache(...)` configures caching of SST pages on persistent media.
Create a persistent cache with `PersistentCache(env, path, size, logger, optimizedForNvm)` and keep
its environment and logger open according to the ownership rules above. Passing `null` to
`setPersistentCache(...)` detaches it from subsequently configured factories; existing factories
retain their cache. See [PersistentCacheTest](../src/commonTest/kotlin/maryk/rocksdb/PersistentCacheTest.kt)
for a complete setup and factory replacement example.

## Bloom filters

Bloom filters for block-based SST files can be configured from common Kotlin code:

```kotlin
BloomFilter(9.9).use { filter ->
    val tableConfig = BlockBasedTableConfig().setFilterPolicy(filter)
    Options().setCreateIfMissing(true).setTableFormatConfig(tableConfig).use { options ->
        openRocksDB(options, "path_to_store_on_disk").use { db ->
            // Reads automatically consult filters in SST files written with this configuration.
        }
    }
}
```

The same filter can be reused across options. Keep it open until those options and their databases
have closed. Use `setFilterPolicy(null)` to disable filters for subsequently configured table factories;
existing SST files keep their stored filters.

## Capped prefixes and deletion-driven compaction

Use `useCappedPrefixExtractor(n)` on `Options` or `ColumnFamilyOptions` when keys can
be shorter than `n` bytes. A shorter key is its own prefix; the fixed-length
extractor does not include those keys in its prefix domain.

`Options.addCompactOnDeletionCollector(windowSize, deletionTrigger, deletionRatio)`
adds RocksDB's built-in collector without replacing existing collectors. The
collector may mark a newly written SST for later compaction based on a window of
deletion records or the proportion of deletions in the file. The ratio is optional
and defaults to zero (disabled). Configure it before opening the database.

## Built-in and legacy comparators

RocksDB stores a comparator name for each column family in the MANIFEST and checks it
when opening the database. Use the same comparator identity and key order every time
you open that family.

| Selection | Persisted comparator name | Key order |
| --- | --- | --- |
| Implicit default or `setEngineComparator(BuiltinComparator.BYTEWISE_COMPARATOR)` | `leveldb.BytewiseComparator` | Ascending unsigned bytewise |
| `setEngineComparator(BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR)` | `rocksdb.ReverseBytewiseComparator` | Descending unsigned bytewise |
| Explicit `maryk.rocksdb.util.BytewiseComparator` | `rocksdb.java.BytewiseComparator` | Ascending unsigned bytewise |
| Explicit `maryk.rocksdb.util.ReverseBytewiseComparator` | `rocksdb.java.ReverseBytewiseComparator` | Descending unsigned bytewise |
| Explicit `maryk.rocksdb.util.IntComparator` | `rocksdb.java.IntComparator` | Ascending signed 32-bit integers |

Use `setEngineComparator` on `Options` or `ColumnFamilyOptions` to choose an
engine comparator on both JVM and Native for a new database. The original
`setComparator(BuiltinComparator)` overload preserves each platform's existing
behavior. On JVM it selects the engine comparator. On Native it selects the
matching `rocksdb.java.*BytewiseComparator` callback. The implicit Native default
still uses `leveldb.BytewiseComparator`.

When opening a legacy Native database on JVM, explicitly attach
`BytewiseComparator(null)` or `ReverseBytewiseComparator(null)` from
`maryk.rocksdb.util` to the affected families. On Native you can keep your
existing enum configuration or use the same explicit callback. Keep custom
callbacks alive until the database and options are closed.

Native `OptionsUtil` restores the three utility callbacks from host OPTIONS
files and rejects an unrecognized comparator name. For application-defined
comparators, supply the original callback explicitly on the family's options.
RocksJava can leave an unregistered comparator unresolved when loading OPTIONS.
Reattach the original callback before opening. RocksDB checks the persisted
comparator name at open. Give a comparator a new name whenever its ordering
changes.

Checkpoints and backups retain the original comparator identity. Changing an
existing identity to an engine name requires rebuilding the affected families
in a fresh database and validating the copy.

Run `sh test/test-comparator-compatibility.sh macosArm64Test` to verify JVM and Native
against each other's temporary databases. Pass the corresponding Native test task
when running on another host.

## Merge operators, compression, and index search

- When loading host OPTIONS on RocksJava, the library rejects persisted merge
  operators and delimiters that RocksJava would silently omit or change. Use
  a compatible Native reader for a database with a Kotlin merge operator.
  The Native `StringAppendOperator` constructors and host OPTIONS loader preserve
  the legacy Kotlin behavior, including the handling of empty operands. For a new
  database, use `portableStringAppendOperator(delimiter)` to concatenate value bytes
  exactly. Cross-platform OPTIONS recovery requires a delimiter the engine can persist
  losslessly.

- For `MemEnv` and other environments that the bindings cannot inspect, load a
  fixed OPTIONS generation and configure each column family's callbacks explicitly.
  The four-argument loaders fail when they cannot inspect the file. Set the same
  environment on the configuration used to load and on the options used to reopen.
  Latest-options loading follows RocksDB's manifest selection for tracked databases.
  Loading a specific OPTIONS file gives you the column families recorded in that file.

  ```kotlin
  ConfigOptions().setEnv(env).use { config ->
      val loaded = OptionsUtil.loadLatestOptions(config, path, env) { family ->
          if (family.getName().contentEquals(defaultColumnFamily)) {
              StringAppendOperator(";").use(family.getOptions()::setMergeOperator)
          }
      }
      loaded.use {
          val handles = mutableListOf<ColumnFamilyHandle>()
          openRocksDB(it.dbOptions.setEnv(env), path, it.columnFamilyDescriptors, handles).use { db ->
              try {
                  // Use the reopened database here.
              } finally {
                  handles.forEach { handle -> handle.close() }
              }
          }
      }
  }
  ```

  This example restores the default family's original delimiter. Use the original
  comparator and merge operator for every family that needs one. The loaded
  bundle owns the options and must outlive the reopened database.

- `Options.setMergeOperator(...)` configures the default column family's merge operator;
  `ColumnFamilyOptions.setMergeOperator(...)` configures an explicit column family. Both also expose
  `setMergeOperatorName(...)` to select an operator by name. Observe the Native ownership rule above
  when passing an operator instance.
- `Options.setCompressionPerLevel(...)` and `ColumnFamilyOptions.setCompressionPerLevel(...)`
  configure compression by level. Pass an empty list to restore the global compression setting.
- `BlockBasedTableConfig.setIndexSearchType(...)` accepts `IndexSearchType.kBinary`,
  `IndexSearchType.kInterpolation`, or `IndexSearchType.kAuto`. Interpolation and automatic selection
  require the bytewise comparator.

## Shared resource controls

These controls let databases or column families share a resource budget or partitioning policy:

| Control | Attach with | Purpose |
| --- | --- | --- |
| `RateLimiter` | `Options.setRateLimiter(...)` or `DBOptions.setRateLimiter(...)` | Share an I/O rate budget. |
| `ConcurrentTaskLimiterImpl` | `Options.setCompactionThreadLimiter(...)` or `ColumnFamilyOptions.setCompactionThreadLimiter(...)` | Share a compaction concurrency budget. |
| `SstPartitionerFixedPrefixFactory` | `Options.setSstPartitionerFactory(...)` or `ColumnFamilyOptions.setSstPartitionerFactory(...)` | Keep keys with the same byte prefix together when choosing SST boundaries during compaction. |

Keep these resources open until all using databases and options have closed.
[ResourceConfigurationTest](../src/commonTest/kotlin/maryk/rocksdb/ResourceConfigurationTest.kt)
shows their construction and use, including changing a rate limit and a compaction concurrency limit.

## Logging

Use `Options.setLogger(...)` or `DBOptions.setLogger(...)` for a shared callback logger:

```kotlin
val logger = createLogger(InfoLogLevel.INFO_LEVEL) { level, message ->
    println("$level: $message")
}
logger.use {
    Options().setCreateIfMissing(true).use { options ->
        options.setLogger(logger)
        openRocksDB(options, "path_to_store_on_disk").use { db ->
            // Logger callbacks can run on background threads.
        }
    }
}
```

Callbacks passed to `createLogger` must be thread-safe because RocksDB can call them on background
threads. Callback exceptions are contained before returning to RocksDB. Keep the logger open until
all using databases and options have closed, and until any persistent caches using it have closed.
