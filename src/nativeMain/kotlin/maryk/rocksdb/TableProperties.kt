@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_table_properties_t
import cnames.structs.rocksdb_tableproperties_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import maryk.asSizeT
import maryk.sizeTToLong
import maryk.toByteArray
import maryk.toCheckedLong
import platform.posix.size_t
import platform.posix.size_tVar
import rocksdb.*

actual class TableProperties internal constructor(
    private val dataSizeValue: Long,
    private val indexSizeValue: Long,
    private val indexPartitionsValue: Long,
    private val topLevelIndexSizeValue: Long,
    private val indexKeyIsUserKeyValue: Long,
    private val indexValueIsDeltaEncodedValue: Long,
    private val filterSizeValue: Long,
    private val rawKeySizeValue: Long,
    private val rawValueSizeValue: Long,
    private val numDataBlocksValue: Long,
    private val numEntriesValue: Long,
    private val numDeletionsValue: Long,
    private val numMergeOperandsValue: Long,
    private val numRangeDeletionsValue: Long,
    private val formatVersionValue: Long,
    private val fixedKeyLenValue: Long,
    private val columnFamilyIdValue: Long,
    private val columnFamilyNameValue: ByteArray?,
    private val creationTimeValue: Long,
    private val oldestKeyTimeValue: Long,
    private val slowCompressionEstimatedDataSizeValue: Long,
    private val fastCompressionEstimatedDataSizeValue: Long,
    private val filterPolicyNameValue: String?,
    private val comparatorNameValue: String?,
    private val mergeOperatorNameValue: String?,
    private val prefixExtractorNameValue: String?,
    private val propertyCollectorsNamesValue: String?,
    private val compressionNameValue: String?,
    private val userPropertiesValue: Map<String, String>,
    private val readablePropertiesValue: Map<String, String>,
) {
    internal constructor(native: CPointer<rocksdb_tableproperties_t>) : this(
        indexPartitionsValue = rocksdb.rocksdb_tableproperties_get_index_partitions(native).toCheckedLong("table properties indexPartitions"),
        topLevelIndexSizeValue = rocksdb.rocksdb_tableproperties_get_top_level_index_size(native).toCheckedLong("table properties topLevelIndexSize"),
        indexKeyIsUserKeyValue = rocksdb.rocksdb_tableproperties_get_index_key_is_user_key(native).toLong(),
        indexValueIsDeltaEncodedValue = rocksdb.rocksdb_tableproperties_get_index_value_is_delta_encoded(native).toLong(),
        userPropertiesValue = copyTablePropertyMap(native, false),
        readablePropertiesValue = copyTablePropertyMap(native, true),
        dataSizeValue = rocksdb_tableproperties_data_size(native).toCheckedLong("table properties data size"),
        indexSizeValue = rocksdb_tableproperties_index_size(native).toCheckedLong("table properties index size"),
        filterSizeValue = rocksdb_tableproperties_filter_size(native).toCheckedLong("table properties filter size"),
        rawKeySizeValue = rocksdb_tableproperties_raw_key_size(native).toCheckedLong("table properties raw key size"),
        rawValueSizeValue = rocksdb_tableproperties_raw_value_size(native).toCheckedLong("table properties raw value size"),
        numDataBlocksValue = rocksdb_tableproperties_num_data_blocks(native).toCheckedLong("table properties data block count"),
        numEntriesValue = rocksdb_tableproperties_num_entries(native).toCheckedLong("table properties entry count"),
        numDeletionsValue = rocksdb_tableproperties_num_deletions(native).toCheckedLong("table properties deletion count"),
        numMergeOperandsValue = rocksdb_tableproperties_num_merge_operands(native).toCheckedLong("table properties merge operand count"),
        numRangeDeletionsValue = rocksdb_tableproperties_num_range_deletions(native).toCheckedLong("table properties range deletion count"),
        formatVersionValue = rocksdb_tableproperties_format_version(native).toCheckedLong("table properties format version"),
        fixedKeyLenValue = rocksdb_tableproperties_get_fixed_key_len(native).toCheckedLong("table properties fixed key length"),
        columnFamilyIdValue = rocksdb_tableproperties_column_family_id(native).toCheckedLong("table properties column family id"),
        columnFamilyNameValue = memScoped {
            val length = alloc<size_tVar>()
            copyOptionalTablePropertyBytes(
                rocksdb_tableproperties_column_family_name(native, length.ptr),
                length.value,
                "column family name",
            )
        },
        creationTimeValue = rocksdb_tableproperties_creation_time(native).toCheckedLong("table properties creation time"),
        oldestKeyTimeValue = rocksdb_tableproperties_oldest_key_time(native).toCheckedLong("table properties oldest key time"),
        slowCompressionEstimatedDataSizeValue =
            rocksdb_tableproperties_slow_compression_estimated_data_size(native).toCheckedLong("table properties slow compression estimated data size"),
        fastCompressionEstimatedDataSizeValue =
            rocksdb_tableproperties_fast_compression_estimated_data_size(native).toCheckedLong("table properties fast compression estimated data size"),
        filterPolicyNameValue = memScoped {
            val length = alloc<size_tVar>()
            decodeOptionalTablePropertyString(
                rocksdb_tableproperties_filter_policy_name(native, length.ptr),
                length.value,
                "filter policy name",
            )
        },
        comparatorNameValue = memScoped {
            val length = alloc<size_tVar>()
            decodeOptionalTablePropertyString(
                rocksdb_tableproperties_comparator_name(native, length.ptr),
                length.value,
                "comparator name",
            )
        },
        mergeOperatorNameValue = memScoped {
            val length = alloc<size_tVar>()
            decodeOptionalTablePropertyString(
                rocksdb_tableproperties_merge_operator_name(native, length.ptr),
                length.value,
                "merge operator name",
            )
        },
        prefixExtractorNameValue = memScoped {
            val length = alloc<size_tVar>()
            decodeOptionalTablePropertyString(
                rocksdb_tableproperties_prefix_extractor_name(native, length.ptr),
                length.value,
                "prefix extractor name",
            )
        },
        propertyCollectorsNamesValue = memScoped {
            val length = alloc<size_tVar>()
            decodeOptionalTablePropertyString(
                rocksdb_tableproperties_property_collectors_names(native, length.ptr),
                length.value,
                "property collectors names",
            )
        },
        compressionNameValue = memScoped {
            val length = alloc<size_tVar>()
            decodeOptionalTablePropertyString(
                rocksdb_tableproperties_compression_name(native, length.ptr),
                length.value,
                "compression name",
            )
        },
    )

    actual fun dataSize(): Long = dataSizeValue
    actual fun indexSize(): Long = indexSizeValue
    actual fun indexPartitions(): Long = indexPartitionsValue
    actual fun topLevelIndexSize(): Long = topLevelIndexSizeValue
    actual fun indexKeyIsUserKey(): Long = indexKeyIsUserKeyValue
    actual fun indexValueIsDeltaEncoded(): Long = indexValueIsDeltaEncodedValue
    actual fun filterSize(): Long = filterSizeValue
    actual fun rawKeySize(): Long = rawKeySizeValue
    actual fun rawValueSize(): Long = rawValueSizeValue
    actual fun numDataBlocks(): Long = numDataBlocksValue
    actual fun numEntries(): Long = numEntriesValue
    actual fun numDeletions(): Long = numDeletionsValue
    actual fun numMergeOperands(): Long = numMergeOperandsValue
    actual fun numRangeDeletions(): Long = numRangeDeletionsValue
    actual fun fixedKeyLen(): Long = fixedKeyLenValue

    actual fun formatVersion(): Long = formatVersionValue
    actual fun columnFamilyId(): Long = columnFamilyIdValue
    actual fun columnFamilyName(): String? = columnFamilyNameValue?.decodeToString()
    actual fun columnFamilyNameBytes(): ByteArray? = columnFamilyNameValue?.copyOf()
    actual fun creationTime(): Long = creationTimeValue
    actual fun oldestKeyTime(): Long = oldestKeyTimeValue
    actual fun slowCompressionEstimatedDataSize(): Long =
        slowCompressionEstimatedDataSizeValue
    actual fun fastCompressionEstimatedDataSize(): Long =
        fastCompressionEstimatedDataSizeValue
    actual fun filterPolicyName(): String? = filterPolicyNameValue
    actual fun comparatorName(): String? = comparatorNameValue
    actual fun mergeOperatorName(): String? = mergeOperatorNameValue
    actual fun prefixExtractorName(): String? = prefixExtractorNameValue
    actual fun propertyCollectorsNames(): String? = propertyCollectorsNamesValue
    actual fun compressionName(): String? = compressionNameValue
    actual fun userCollectedProperties(): Map<String, String> = userPropertiesValue.toMap()
    actual fun readableProperties(): Map<String, String> = readablePropertiesValue.toMap()
}

private fun decodeOptionalTablePropertyString(
    value: CPointer<ByteVar>?,
    length: size_t,
    label: String,
): String? = copyOptionalTablePropertyBytes(value, length, label)?.decodeToString()

private fun copyOptionalTablePropertyBytes(
    value: CPointer<ByteVar>?,
    length: size_t,
    label: String,
): ByteArray? {
    if (value == null) {
        check(length == 0.asSizeT()) {
            "RocksDB returned null table properties $label for $length bytes"
        }
        return null
    }
    return value.toByteArray(length)
}

private fun copyTablePropertyMap(native: CPointer<rocksdb_tableproperties_t>, readable: Boolean): Map<String, String> {
    val kind: UByte = if (readable) 1u else 0u
    return copyTablePropertyMap(
        rocksdb_tableproperties_property_count(native, kind),
        { index, length -> rocksdb_tableproperties_property_key(native, kind, index, length) },
        { index, length -> rocksdb_tableproperties_property_value(native, kind, index, length) },
    )
}

// Compaction metadata exposes a borrowed view with its own C accessors.
internal fun copyCompactionTableProperties(native: CPointer<rocksdb_table_properties_t>): TableProperties = memScoped {
    val length = alloc<size_tVar>()
    TableProperties(
        dataSizeValue = rocksdb_table_properties_data_size(native).toCheckedLong("table properties data size"),
        indexSizeValue = rocksdb_table_properties_index_size(native).toCheckedLong("table properties index size"),
        indexPartitionsValue = rocksdb_table_properties_index_partitions(native).toCheckedLong("table properties index partitions"),
        topLevelIndexSizeValue = rocksdb_table_properties_top_level_index_size(native).toCheckedLong("table properties top-level index size"),
        indexKeyIsUserKeyValue = rocksdb_table_properties_index_key_is_user_key(native).toLong(),
        indexValueIsDeltaEncodedValue = rocksdb_table_properties_index_value_is_delta_encoded(native).toLong(),
        filterSizeValue = rocksdb_table_properties_filter_size(native).toCheckedLong("table properties filter size"),
        rawKeySizeValue = rocksdb_table_properties_raw_key_size(native).toCheckedLong("table properties raw key size"),
        rawValueSizeValue = rocksdb_table_properties_raw_value_size(native).toCheckedLong("table properties raw value size"),
        numDataBlocksValue = rocksdb_table_properties_num_data_blocks(native).toCheckedLong("table properties data block count"),
        numEntriesValue = rocksdb_table_properties_num_entries(native).toCheckedLong("table properties entry count"),
        numDeletionsValue = rocksdb_table_properties_num_deletions(native).toCheckedLong("table properties deletion count"),
        numMergeOperandsValue = rocksdb_table_properties_num_merge_operands(native).toCheckedLong("table properties merge operand count"),
        numRangeDeletionsValue = rocksdb_table_properties_num_range_deletions(native).toCheckedLong("table properties range deletion count"),
        formatVersionValue = rocksdb_table_properties_format_version(native).toCheckedLong("table properties format version"),
        fixedKeyLenValue = rocksdb_table_properties_fixed_key_len(native).toCheckedLong("table properties fixed key length"),
        columnFamilyIdValue = rocksdb_table_properties_column_family_id(native).toCheckedLong("table properties column family id"),
        columnFamilyNameValue = copyOptionalTablePropertyBytes(
            rocksdb_table_properties_column_family_name(native, length.ptr), length.value, "column family name",
        ),
        creationTimeValue = rocksdb_table_properties_creation_time(native).toCheckedLong("table properties creation time"),
        oldestKeyTimeValue = rocksdb_table_properties_oldest_key_time(native).toCheckedLong("table properties oldest key time"),
        slowCompressionEstimatedDataSizeValue =
            rocksdb_table_properties_slow_compression_estimated_data_size(native).toCheckedLong("table properties slow compression estimated data size"),
        fastCompressionEstimatedDataSizeValue =
            rocksdb_table_properties_fast_compression_estimated_data_size(native).toCheckedLong("table properties fast compression estimated data size"),
        filterPolicyNameValue = decodeOptionalTablePropertyString(
            rocksdb_table_properties_filter_policy_name(native, length.ptr), length.value, "filter policy name",
        ),
        comparatorNameValue = decodeOptionalTablePropertyString(
            rocksdb_table_properties_comparator_name(native, length.ptr), length.value, "comparator name",
        ),
        mergeOperatorNameValue = decodeOptionalTablePropertyString(
            rocksdb_table_properties_merge_operator_name(native, length.ptr), length.value, "merge operator name",
        ),
        prefixExtractorNameValue = decodeOptionalTablePropertyString(
            rocksdb_table_properties_prefix_extractor_name(native, length.ptr), length.value, "prefix extractor name",
        ),
        propertyCollectorsNamesValue = decodeOptionalTablePropertyString(
            rocksdb_table_properties_property_collectors_names(native, length.ptr), length.value, "property collectors names",
        ),
        compressionNameValue = decodeOptionalTablePropertyString(
            rocksdb_table_properties_compression_name(native, length.ptr), length.value, "compression name",
        ),
        userPropertiesValue = copyTablePropertyMap(
            rocksdb_table_properties_user_collected_properties_count(native),
            { index, size -> rocksdb_table_properties_user_collected_properties_key_at(native, index, size) },
            { index, size -> rocksdb_table_properties_user_collected_properties_value_at(native, index, size) },
        ),
        readablePropertiesValue = copyTablePropertyMap(
            rocksdb_table_properties_readable_properties_count(native),
            { index, size -> rocksdb_table_properties_readable_properties_key_at(native, index, size) },
            { index, size -> rocksdb_table_properties_readable_properties_value_at(native, index, size) },
        ),
    )
}

private fun copyTablePropertyMap(
    size: size_t,
    keyAt: (size_t, CPointer<size_tVar>) -> CPointer<ByteVar>?,
    valueAt: (size_t, CPointer<size_tVar>) -> CPointer<ByteVar>?,
): Map<String, String> {
    val count = sizeTToLong(size, "table property count")
    require(count <= Int.MAX_VALUE) { "Too many table properties: $count" }
    return memScoped {
        val length = alloc<size_tVar>()
        buildMap {
            repeat(count.toInt()) { index ->
                val key = decodeOptionalTablePropertyString(
                    keyAt(index.asSizeT(), length.ptr),
                    length.value, "property key",
                ) ?: error("RocksDB returned a null property key")
                val value = decodeOptionalTablePropertyString(
                    valueAt(index.asSizeT(), length.ptr),
                    length.value, "property value",
                ) ?: ""
                // JNI exposes these as NewStringUTF views, which terminate at a raw NUL.
                put(key.substringBefore('\u0000'), value.substringBefore('\u0000'))
            }
        }
    }
}
