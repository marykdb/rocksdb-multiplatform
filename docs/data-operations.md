# Data operations and recovery

## Write batches

Use `WriteBatch` to apply a group of writes together. Use `writeIndexedBatch(...)` to write a
`WriteBatchWithIndex` through the shared Kotlin API.

Use `importWriteBatch(...)` to rebuild a serialized RocksDB batch with an explicit mapping from
source family IDs to destination handles. For transfers between databases, use
`exportPortableWriteBatch(...)` and `replayPortableWriteBatch(...)`. The portable format records
the binary names of the referenced families and includes a checksum. The destination resolves
those names against the open handles supplied by the caller. The default family is implicit.

Keep the schema stable during replay, and remove dropped handles from the destination set even
when a family has been recreated with the same name. Report missing families as errors for a
named-family replay by leaving `WriteOptions.ignoreMissingColumnFamilies()` false.

### Pessimistic transactions

Use `delete` for deletions in batches sent to a pessimistic `TransactionDB`. Use
`singleDelete` on an explicit transaction only when its single-put contract applies. The shared
indexed-write, import, and replay helpers reject batched single deletes for a pessimistic
database. Direct RocksJava batch writes can bypass the key lock for a single delete in the
default family. [RocksDB issue #15511](https://github.com/meta/rocksdb/issues/15511)

## Backups and restore checks

1. Define a `BackupManifest` with every column family, including the default, using binary names,
   persisted comparator names, and stable identifiers for the configured merge operators.
2. Record it with `createNewBackupWithManifest(...)`. Coordinate backup creation with schema
   changes, and serialize operations on the backup engine.
3. Use `preflightBackupRestore(...)` to compare the recorded manifest with the expected recovery
   configuration. Provide that expected manifest to `restoreDbFromBackup(...)` to run the check
   before restoring to the destination.
4. Use `verifyBackupRestore(...)` for a restore drill. It restores to a temporary directory,
   opens the copy read-only with the supplied family descriptors, verifies SST checksums, and
   removes the temporary files. Supply the same comparator and merge configuration used by the
   source. Backups without a manifest can still be tested with the descriptor-only overload.

## Upgrading an existing deployment

- Recompile JVM and Android callers that used the older `TransactionLogIterator.getBatch()`
  return type. The current binding returns `WalIterator.BatchResult`.
- Remove uses of the legacy global sequence-number rewrite setting for SST ingestion. Test
  ingestion with your oldest supported reader if you relied on rewriting SSTs for compatibility.
