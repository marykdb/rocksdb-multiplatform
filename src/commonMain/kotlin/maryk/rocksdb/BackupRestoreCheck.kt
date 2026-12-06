package maryk.rocksdb

/**
 * Restores [backupId] into a fresh temporary directory, checks its column-family
 * names, then opens it read-only and verifies its SST checksums.
 *
 * Supply a descriptor for every expected column family, including the default
 * family, with the comparator and any other settings needed to open it. The
 * check copies these options and clears their SST placement paths. Keep the
 * source options and their attached resources open and unchanged during the check.
 *
 * The backup engine must restore to the local filesystem. The temporary
 * directory is created under [temporaryParent] or the platform's temporary
 * directory and removed after the restored database is closed, including on failure.
 * On Android Native, pass an app-owned cache directory if the default temporary path is unavailable.
 * The pinned RocksJava binding requires the absolute temporary path to use characters in the
 * Basic Multilingual Plane.
 *
 * @throws IllegalArgumentException if the backup ID, expected names, or temporary parent is invalid.
 * @throws RocksDBException if restore, schema verification, open, or checksum verification fails.
 */
fun BackupEngine.verifyBackupRestore(
    backupId: Int,
    expectedColumnFamilies: List<ColumnFamilyDescriptor>,
    temporaryParent: String? = null,
) = verifyBackupRestore(backupId, expectedColumnFamilies, temporaryParent, manifest = null)

/**
 * Runs recovery preflight before restoring and checking SST checksums in a temporary directory.
 *
 * Supply descriptors for the same families as [expectedManifest], with options matching the
 * declared comparator and merge identities. Keep the options and attached resources open.
 * Serialize this check with changes to the backup repository.
 */
fun BackupEngine.verifyBackupRestore(
    backupId: Int,
    expectedManifest: BackupManifest,
    expectedColumnFamilies: List<ColumnFamilyDescriptor>,
    temporaryParent: String? = null,
) = verifyBackupRestore(backupId, expectedColumnFamilies, temporaryParent, manifest = expectedManifest)

private fun BackupEngine.verifyBackupRestore(
    backupId: Int,
    expectedColumnFamilies: List<ColumnFamilyDescriptor>,
    temporaryParent: String?,
    manifest: BackupManifest?,
) {
    check(isOwningHandle()) { "Backup engine is closed." }
    require(backupId > 0) { "A backup ID must be positive." }
    require(temporaryParent == null || temporaryParent.isNotEmpty() && '\u0000' !in temporaryParent) {
        "The temporary parent path must be nonempty and contain no NUL."
    }
    val expected = expectedColumnFamilies.map {
        val options = it.getOptions()
        check(options.isOwningHandle()) { "Column-family options are closed." }
        ColumnFamilyDescriptor(it.getName().copyOf(), options)
    }
    val names = expected.map { it.getName().toHexString() }.toSet()
    require(names.size == expected.size) { "Expected column-family names must be unique." }
    require(expected.any { it.getName().contentEquals("default".encodeToByteArray()) }) {
        "Expected column families must include the default family."
    }
    if (manifest != null) {
        require(names == manifest.familiesByName.keys) {
            "The restore descriptors must match the expected manifest. " +
                familyNameDifferences(manifest.familiesByName.keys, names)
        }
        preflightBackupRestore(backupId, manifest)
    }

    val path = createBackupRestoreDirectory(temporaryParent)
    withOperationCleanup({ deleteBackupRestoreDirectory(path) }) {
        RestoreOptions(false).use { restore -> restoreDbFromBackup(backupId, path, path, restore) }
        val restoredNames = Options().use { listColumnFamilies(it, path) }.map { it.toHexString() }.toSet()
        if (restoredNames != names) {
            throw RocksDBException(
                "Backup $backupId column families differ from the expected set. " +
                    familyNameDifferences(names, restoredNames),
            )
        }

        loadOwnedOptions(configureColumnFamily = { it.getOptions().clearBackupRestorePaths() }) { _, output ->
            for (descriptor in expected) {
                val copy = descriptor.getOptions().copyOptions()
                output += ColumnFamilyDescriptor(descriptor.getName(), copy)
            }
        }.use { options ->
            openReadOnlyRocksDB(options.dbOptions, path, options.columnFamilyDescriptors, mutableListOf()).use { db ->
                db.verifyChecksum()
            }
        }
    }
}

internal expect fun createBackupRestoreDirectory(parent: String?): String
internal expect fun deleteBackupRestoreDirectory(path: String)
internal expect fun ColumnFamilyOptions.clearBackupRestorePaths()
