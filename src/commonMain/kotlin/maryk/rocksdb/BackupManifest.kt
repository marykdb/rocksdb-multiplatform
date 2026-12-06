package maryk.rocksdb

private const val MANIFEST_PREFIX = "maryk.rocksdb.backup-manifest/"
private const val MANIFEST_HEADER = "${MANIFEST_PREFIX}1"
private const val MAX_MANIFEST_BYTES = 1024 * 1024
private val defaultBackupFamily = "default".encodeToByteArray().toHexString()

/**
 * The binary [name] of a column family and its application-declared ordering and merge identities.
 *
 * Use the comparator's persisted name for [comparatorName]. Use a stable [mergeOperatorName]
 * that identifies the operator and any configuration that changes how it interprets operands.
 * A null merge operator name declares that the family has no merge operator.
 */
class BackupColumnFamily(
    name: ByteArray,
    val comparatorName: String = "leveldb.BytewiseComparator",
    val mergeOperatorName: String? = null,
) {
    internal val nameHex = name.toHexString()
    val name: ByteArray get() = nameHex.hexToByteArray()

    init {
        require(comparatorName.isNotBlank() && '\u0000' !in comparatorName) {
            "A comparator name must be nonblank and contain no NUL."
        }
        require(mergeOperatorName == null || mergeOperatorName.isNotBlank() && '\u0000' !in mergeOperatorName) {
            "A merge operator name must be nonblank and contain no NUL."
        }
    }

    override fun equals(other: Any?): Boolean =
        other is BackupColumnFamily && nameHex == other.nameHex &&
            comparatorName == other.comparatorName && mergeOperatorName == other.mergeOperatorName

    override fun hashCode(): Int =
        31 * (31 * nameHex.hashCode() + comparatorName.hashCode()) + mergeOperatorName.hashCode()
}

/** Expected recovery configuration for every column family, including the default family. */
class BackupManifest(columnFamilies: List<BackupColumnFamily>) {
    internal val familiesByName = columnFamilies.associateBy { it.nameHex }

    /** Column families ordered by their binary names. */
    val columnFamilies: List<BackupColumnFamily>
        get() = familiesByName.values.sortedBy { it.nameHex }

    init {
        require(familiesByName.size == columnFamilies.size) { "Manifest column-family names must be unique." }
        require(defaultBackupFamily in familiesByName) { "The manifest must include the default column family." }
    }

    override fun equals(other: Any?): Boolean =
        other is BackupManifest && familiesByName == other.familiesByName

    override fun hashCode(): Int = familiesByName.hashCode()
}

/**
 * Creates a backup with a versioned [manifest] in its RocksDB application metadata.
 *
 * The manifest's family names must match the source database. Supply the actual configured comparator and
 * merge identities and coordinate this operation with column-family schema changes.
 * As with [BackupEngine.createNewBackupWithMetadata], serialize operations on the backup engine.
 */
fun BackupEngine.createNewBackupWithManifest(
    db: RocksDB,
    manifest: BackupManifest,
    flushBeforeBackup: Boolean = true,
) {
    check(isOwningHandle()) { "Backup engine is closed." }
    check(db.isOwningHandle()) { "Database is closed." }
    val metadata = manifest.encode()
    val sourceNames = Options().use { options ->
        options.setEnv(db.getEnv())
        listColumnFamilies(options, db.getName()).map { it.toHexString() }.toSet()
    }
    require(sourceNames == manifest.familiesByName.keys) {
        "Manifest column families differ from the source database. " +
            familyNameDifferences(sourceNames, manifest.familiesByName.keys)
    }
    createNewBackupWithMetadata(db, metadata, flushBeforeBackup)
}

/**
 * Reads this backup's manifest, or returns null for a backup with no manifest.
 *
 * @throws RocksDBException if a manifest is present but malformed or uses an unsupported version.
 */
fun BackupInfo.backupManifest(): BackupManifest? {
    val metadata = appMetadata() ?: return null
    if (!metadata.startsWith(MANIFEST_PREFIX)) return null
    val header = metadata.substringBefore('\n')
    if (header != MANIFEST_HEADER) {
        throw RocksDBException("Backup ${backupId()} uses an unsupported manifest version.")
    }
    try {
        require(metadata.length <= MAX_MANIFEST_BYTES) { "Manifest exceeds the backup metadata size limit." }
        val rows = metadata.lineSequence().drop(1)
        return BackupManifest(rows.map { row ->
            val fields = row.split(':', limit = 3)
            require(fields.size == 3) { "Invalid column-family record." }
            BackupColumnFamily(
                name = fields[0].hexToByteArray(),
                comparatorName = fields[1].decodeIdentity(),
                mergeOperatorName = fields[2].takeIf { it.isNotEmpty() }?.decodeIdentity(),
            )
        }.toList())
    } catch (e: IllegalArgumentException) {
        throw RocksDBException("Backup ${backupId()} has a malformed manifest. ${e.message}")
    } catch (_: CharacterCodingException) {
        throw RocksDBException("Backup ${backupId()} has an invalid UTF-8 identity in its manifest.")
    }
}

/**
 * Compares the selected backup's manifest with the expected recovery configuration.
 *
 * This reads backup metadata only. Both manifests must describe the same binary family names
 * and the same declared comparator and merge identities, regardless of family order.
 *
 * @throws RocksDBException if the backup or manifest is unavailable or the configuration differs.
 */
fun BackupEngine.preflightBackupRestore(backupId: Int, expectedManifest: BackupManifest) {
    check(isOwningHandle()) { "Backup engine is closed." }
    require(backupId > 0) { "A backup ID must be positive." }
    val info = getBackupInfo().firstOrNull { it.backupId() == backupId }
        ?: throw RocksDBException("Backup $backupId is unavailable.")
    val actual = info.backupManifest() ?: throw RocksDBException("Backup $backupId has no recovery manifest.")
    val expectedFamilies = expectedManifest.familiesByName
    val actualFamilies = actual.familiesByName
    val differences = buildList {
        if (expectedFamilies.keys != actualFamilies.keys) {
            add(familyNameDifferences(expectedFamilies.keys, actualFamilies.keys))
        }
        for (name in expectedFamilies.keys.intersect(actualFamilies.keys).sorted()) {
            val expected = expectedFamilies.getValue(name)
            val recorded = actualFamilies.getValue(name)
            if (expected.comparatorName != recorded.comparatorName) {
                add("Family (hex) '$name' expected comparator '${expected.comparatorName}', " +
                    "recorded '${recorded.comparatorName}'.")
            }
            if (expected.mergeOperatorName != recorded.mergeOperatorName) {
                add("Family (hex) '$name' expected merge operator ${expected.mergeOperatorName.renderIdentity()}, " +
                    "recorded ${recorded.mergeOperatorName.renderIdentity()}.")
            }
        }
    }
    if (differences.isNotEmpty()) {
        throw RocksDBException("Backup $backupId failed recovery preflight. ${differences.joinToString(" ")}")
    }
}

/**
 * Checks the manifest for [backupId] before restoring to [dbDir] and [walDir].
 *
 * Use [verifyBackupRestore] to also exercise a temporary restore and verify SST checksums.
 * Serialize this operation with changes to the backup repository.
 */
fun BackupEngine.restoreDbFromBackup(
    backupId: Int,
    dbDir: String,
    walDir: String,
    restoreOptions: RestoreOptions,
    expectedManifest: BackupManifest,
) {
    check(restoreOptions.isOwningHandle()) { "Restore options are closed." }
    preflightBackupRestore(backupId, expectedManifest)
    restoreDbFromBackup(backupId, dbDir, walDir, restoreOptions)
}

private fun BackupManifest.encode(): String = buildString {
    append(MANIFEST_HEADER)
    for (family in columnFamilies) {
        append('\n')
        append(family.nameHex)
        append(':')
        append(family.comparatorName.encodeIdentity())
        append(':')
        family.mergeOperatorName?.let { append(it.encodeIdentity()) }
        require(length <= MAX_MANIFEST_BYTES) { "Manifest exceeds the backup metadata size limit." }
    }
}

private fun String.encodeIdentity(): String = encodeToByteArray(throwOnInvalidSequence = true).toHexString()
private fun String.decodeIdentity(): String = hexToByteArray().decodeToString(throwOnInvalidSequence = true)
private fun String?.renderIdentity(): String = this?.let { "'$it'" } ?: "(none)"

internal fun familyNameDifferences(expected: Set<String>, actual: Set<String>): String =
    "Missing names (hex) ${(expected - actual).sorted()}, unexpected names (hex) ${(actual - expected).sorted()}."
