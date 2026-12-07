@file:MustUseReturnValues

package maryk.rocksdb

/** RocksDB options exposed through the engine's property parser. */
internal enum class RocksDBBooleanProperty(internal val isDatabaseOption: Boolean) {
    /** Controls whether the database writes a standalone IDENTITY file. */
    WRITE_IDENTITY_FILE(true),

    /** Records synced, closed WALs in the MANIFEST and checks them during recovery. */
    TRACK_AND_VERIFY_WALS_IN_MANIFEST(true),

    /** Checks an SST's unique ID against the MANIFEST when opening supported SSTs. */
    VERIFY_SST_UNIQUE_ID_IN_MANIFEST(true),

    /** Verifies the count of records read against compaction input metadata. */
    COMPACTION_VERIFY_RECORD_COUNT(true),

    /** Requires read options to opt in to iterator prefix seeks. */
    PREFIX_SEEK_OPT_IN_ONLY(true),

    /** Includes the estimated SST tail size when deciding when to split compaction output. */
    TARGET_FILE_SIZE_IS_UPPER_BOUND(false);

    internal val propertyName: String get() = name.lowercase()
}

/**
 * Creates options with the selected boolean properties. Unspecified properties
 * keep their engine defaults. Apply any additional setters before opening and
 * close the returned options after use.
 *
 * @throws RocksDBException if the engine rejects a property.
 */
@Throws(RocksDBException::class)
internal expect fun optionsFromBooleanProperties(properties: Map<RocksDBBooleanProperty, Boolean>): Options
