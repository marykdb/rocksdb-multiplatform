@file:OptIn(ExperimentalForeignApi::class)

package maryk.rocksdb

import cnames.structs.rocksdb_perfcontext_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import maryk.toCheckedLong
import rocksdb.rocksdb_free
import rocksdb.rocksdb_perfcontext_create
import rocksdb.rocksdb_perfcontext_destroy
import rocksdb.rocksdb_perfcontext_metric
import rocksdb.rocksdb_perfcontext_report
import rocksdb.rocksdb_perfcontext_reset
import kotlin.native.concurrent.ThreadLocal

@ThreadLocal
private val perfContextThreadToken = Any()

actual class PerfContext internal constructor(
    internal val native: CPointer<rocksdb_perfcontext_t>,
) : RocksObject() {
    private val ownerThread = perfContextThreadToken

    constructor() : this(requireNotNull(rocksdb_perfcontext_create()) { "Unable to allocate RocksDB perf context" })

    override fun close() {
        if (tryClose()) {
            rocksdb_perfcontext_destroy(native)
            super.close()
        }
    }

    private fun checkOwnerThread() {
        checkOwningHandle()
        check(ownerThread === perfContextThreadToken) { "Use the perf context on the thread that obtained it." }
    }

    actual fun reset() {
        checkOwnerThread()
        rocksdb_perfcontext_reset(native)
    }

    private fun metric(metric: PerfContextMetric): Long {
        checkOwnerThread()
        val name = "perf context metric ${metric.name}"
        val id = metric.id
        if (id != null) return rocksdb_perfcontext_metric(native, id).toCheckedLong(name)

        // RocksDB reports these counters by name even when the numeric C getter omits them.
        val field = metric.name.lowercase()
        val entry = toString(excludeZeroCounters = true).splitToSequence(',').firstOrNull {
            it.substringBefore('=').trim() == field
        } ?: return 0L
        return entry.substringAfter('=').trim().toULong().toCheckedLong(name)
    }

    actual fun getUserKeyComparisonCount(): Long = metric(PerfContextMetric.USER_KEY_COMPARISON_COUNT)

    actual fun getBlockCacheHitCount(): Long = metric(PerfContextMetric.BLOCK_CACHE_HIT_COUNT)

    actual fun getBlockReadCount(): Long = metric(PerfContextMetric.BLOCK_READ_COUNT)

    actual fun getBlockReadByte(): Long = metric(PerfContextMetric.BLOCK_READ_BYTE)

    actual fun getBlockReadTime(): Long = metric(PerfContextMetric.BLOCK_READ_TIME)

    actual fun getBlockReadCpuTime(): Long = metric(PerfContextMetric.BLOCK_READ_CPU_TIME)

    actual fun getBlockCacheIndexHitCount(): Long = metric(PerfContextMetric.BLOCK_CACHE_INDEX_HIT_COUNT)

    actual fun getBlockCacheStandaloneHandleCount(): Long =
        metric(PerfContextMetric.BLOCK_CACHE_STANDALONE_HANDLE_COUNT)

    actual fun getBlockCacheRealHandleCount(): Long =
        metric(PerfContextMetric.BLOCK_CACHE_REAL_HANDLE_COUNT)

    actual fun getIndexBlockReadCount(): Long = metric(PerfContextMetric.INDEX_BLOCK_READ_COUNT)

    actual fun getBlockCacheFilterHitCount(): Long = metric(PerfContextMetric.BLOCK_CACHE_FILTER_HIT_COUNT)

    actual fun getFilterBlockReadCount(): Long = metric(PerfContextMetric.FILTER_BLOCK_READ_COUNT)

    actual fun getCompressionDictBlockReadCount(): Long =
        metric(PerfContextMetric.COMPRESSION_DICT_BLOCK_READ_COUNT)

    actual fun getSecondaryCacheHitCount(): Long = metric(PerfContextMetric.SECONDARY_CACHE_HIT_COUNT)

    actual fun getCompressedSecCacheInsertRealCount(): Long =
        metric(PerfContextMetric.COMPRESSED_SEC_CACHE_INSERT_REAL_COUNT)

    actual fun getCompressedSecCacheInsertDummyCount(): Long =
        metric(PerfContextMetric.COMPRESSED_SEC_CACHE_INSERT_DUMMY_COUNT)

    actual fun getCompressedSecCacheUncompressedBytes(): Long =
        metric(PerfContextMetric.COMPRESSED_SEC_CACHE_UNCOMPRESSED_BYTES)

    actual fun getCompressedSecCacheCompressedBytes(): Long =
        metric(PerfContextMetric.COMPRESSED_SEC_CACHE_COMPRESSED_BYTES)

    actual fun getBlockChecksumTime(): Long = metric(PerfContextMetric.BLOCK_CHECKSUM_TIME)

    actual fun getBlockDecompressTime(): Long = metric(PerfContextMetric.BLOCK_DECOMPRESS_TIME)

    actual fun getReadBytes(): Long = metric(PerfContextMetric.GET_READ_BYTES)

    actual fun getMultigetReadBytes(): Long = metric(PerfContextMetric.MULTIGET_READ_BYTES)

    actual fun getIterReadBytes(): Long = metric(PerfContextMetric.ITER_READ_BYTES)

    actual fun getBlobCacheHitCount(): Long = metric(PerfContextMetric.BLOB_CACHE_HIT_COUNT)

    actual fun getBlobCacheReadByte(): Long = metric(PerfContextMetric.BLOB_CACHE_READ_BYTE)

    actual fun getBlobReadCount(): Long = metric(PerfContextMetric.BLOB_READ_COUNT)

    actual fun getBlobReadByte(): Long = metric(PerfContextMetric.BLOB_READ_BYTE)

    actual fun getBlobReadTime(): Long = metric(PerfContextMetric.BLOB_READ_TIME)

    actual fun getBlobChecksumTime(): Long = metric(PerfContextMetric.BLOB_CHECKSUM_TIME)

    actual fun getBlobDecompressTime(): Long = metric(PerfContextMetric.BLOB_DECOMPRESS_TIME)

    actual fun getInternalKeySkippedCount(): Long = metric(PerfContextMetric.INTERNAL_KEY_SKIPPED_COUNT)

    actual fun getInternalDeleteSkippedCount(): Long = metric(PerfContextMetric.INTERNAL_DELETE_SKIPPED_COUNT)

    actual fun getInternalRecentSkippedCount(): Long = metric(PerfContextMetric.INTERNAL_RECENT_SKIPPED_COUNT)

    actual fun getInternalMergeCount(): Long = metric(PerfContextMetric.INTERNAL_MERGE_COUNT)

    actual fun getInternalMergePointLookupCount(): Long =
        metric(PerfContextMetric.INTERNAL_MERGE_POINT_LOOKUP_COUNT)

    actual fun getInternalRangeDelReseekCount(): Long =
        metric(PerfContextMetric.INTERNAL_RANGE_DEL_RESEEK_COUNT)

    actual fun getSnapshotTime(): Long = metric(PerfContextMetric.GET_SNAPSHOT_TIME)

    actual fun getFromMemtableTime(): Long = metric(PerfContextMetric.GET_FROM_MEMTABLE_TIME)

    actual fun getFromMemtableCount(): Long = metric(PerfContextMetric.GET_FROM_MEMTABLE_COUNT)

    actual fun getPostProcessTime(): Long = metric(PerfContextMetric.GET_POST_PROCESS_TIME)

    actual fun getFromOutputFilesTime(): Long = metric(PerfContextMetric.GET_FROM_OUTPUT_FILES_TIME)

    actual fun getSeekOnMemtableTime(): Long = metric(PerfContextMetric.SEEK_ON_MEMTABLE_TIME)

    actual fun getSeekOnMemtableCount(): Long = metric(PerfContextMetric.SEEK_ON_MEMTABLE_COUNT)

    actual fun getNextOnMemtableCount(): Long = metric(PerfContextMetric.NEXT_ON_MEMTABLE_COUNT)

    actual fun getPrevOnMemtableCount(): Long = metric(PerfContextMetric.PREV_ON_MEMTABLE_COUNT)

    actual fun getSeekChildSeekTime(): Long = metric(PerfContextMetric.SEEK_CHILD_SEEK_TIME)

    actual fun getSeekChildSeekCount(): Long = metric(PerfContextMetric.SEEK_CHILD_SEEK_COUNT)

    actual fun getSeekMinHeapTime(): Long = metric(PerfContextMetric.SEEK_MIN_HEAP_TIME)

    actual fun getSeekMaxHeapTime(): Long = metric(PerfContextMetric.SEEK_MAX_HEAP_TIME)

    actual fun getSeekInternalSeekTime(): Long = metric(PerfContextMetric.SEEK_INTERNAL_SEEK_TIME)

    actual fun getFindNextUserEntryTime(): Long = metric(PerfContextMetric.FIND_NEXT_USER_ENTRY_TIME)

    actual fun getWriteWalTime(): Long = metric(PerfContextMetric.WRITE_WAL_TIME)

    actual fun getWriteMemtableTime(): Long = metric(PerfContextMetric.WRITE_MEMTABLE_TIME)

    actual fun getWriteDelayTime(): Long = metric(PerfContextMetric.WRITE_DELAY_TIME)

    actual fun getWriteSchedulingFlushesCompactionsTime(): Long =
        metric(PerfContextMetric.WRITE_SCHEDULING_FLUSHES_COMPACTIONS_TIME)

    actual fun getWritePreAndPostProcessTime(): Long =
        metric(PerfContextMetric.WRITE_PRE_AND_POST_PROCESS_TIME)

    actual fun getWriteThreadWaitNanos(): Long = metric(PerfContextMetric.WRITE_THREAD_WAIT_NANOS)

    actual fun getDbMutexLockNanos(): Long = metric(PerfContextMetric.DB_MUTEX_LOCK_NANOS)

    actual fun getDbConditionWaitNanos(): Long = metric(PerfContextMetric.DB_CONDITION_WAIT_NANOS)

    actual fun getMergeOperatorTimeNanos(): Long = metric(PerfContextMetric.MERGE_OPERATOR_TIME_NANOS)

    actual fun getReadIndexBlockNanos(): Long = metric(PerfContextMetric.READ_INDEX_BLOCK_NANOS)

    actual fun getReadFilterBlockNanos(): Long = metric(PerfContextMetric.READ_FILTER_BLOCK_NANOS)

    actual fun getNewTableBlockIterNanos(): Long = metric(PerfContextMetric.NEW_TABLE_BLOCK_ITER_NANOS)

    actual fun getNewTableIteratorNanos(): Long = metric(PerfContextMetric.NEW_TABLE_ITERATOR_NANOS)

    actual fun getBlockSeekNanos(): Long = metric(PerfContextMetric.BLOCK_SEEK_NANOS)

    actual fun getFindTableNanos(): Long = metric(PerfContextMetric.FIND_TABLE_NANOS)

    actual fun getBloomMemtableHitCount(): Long = metric(PerfContextMetric.BLOOM_MEMTABLE_HIT_COUNT)

    actual fun getBloomMemtableMissCount(): Long = metric(PerfContextMetric.BLOOM_MEMTABLE_MISS_COUNT)

    actual fun getBloomSstHitCount(): Long = metric(PerfContextMetric.BLOOM_SST_HIT_COUNT)

    actual fun getBloomSstMissCount(): Long = metric(PerfContextMetric.BLOOM_SST_MISS_COUNT)

    actual fun getKeyLockWaitTime(): Long = metric(PerfContextMetric.KEY_LOCK_WAIT_TIME)

    actual fun getKeyLockWaitCount(): Long = metric(PerfContextMetric.KEY_LOCK_WAIT_COUNT)

    actual fun getEnvNewSequentialFileNanos(): Long = metric(PerfContextMetric.ENV_NEW_SEQUENTIAL_FILE_NANOS)

    actual fun getEnvNewRandomAccessFileNanos(): Long =
        metric(PerfContextMetric.ENV_NEW_RANDOM_ACCESS_FILE_NANOS)

    actual fun getEnvNewWritableFileNanos(): Long = metric(PerfContextMetric.ENV_NEW_WRITABLE_FILE_NANOS)

    actual fun getEnvReuseWritableFileNanos(): Long = metric(PerfContextMetric.ENV_REUSE_WRITABLE_FILE_NANOS)

    actual fun getEnvNewRandomRwFileNanos(): Long = metric(PerfContextMetric.ENV_NEW_RANDOM_RW_FILE_NANOS)

    actual fun getEnvNewDirectoryNanos(): Long = metric(PerfContextMetric.ENV_NEW_DIRECTORY_NANOS)

    actual fun getEnvFileExistsNanos(): Long = metric(PerfContextMetric.ENV_FILE_EXISTS_NANOS)

    actual fun getEnvGetChildrenNanos(): Long = metric(PerfContextMetric.ENV_GET_CHILDREN_NANOS)

    actual fun getEnvGetChildrenFileAttributesNanos(): Long =
        metric(PerfContextMetric.ENV_GET_CHILDREN_FILE_ATTRIBUTES_NANOS)

    actual fun getEnvDeleteFileNanos(): Long = metric(PerfContextMetric.ENV_DELETE_FILE_NANOS)

    actual fun getEnvCreateDirNanos(): Long = metric(PerfContextMetric.ENV_CREATE_DIR_NANOS)

    actual fun getEnvCreateDirIfMissingNanos(): Long = metric(PerfContextMetric.ENV_CREATE_DIR_IF_MISSING_NANOS)

    actual fun getEnvDeleteDirNanos(): Long = metric(PerfContextMetric.ENV_DELETE_DIR_NANOS)

    actual fun getEnvGetFileSizeNanos(): Long = metric(PerfContextMetric.ENV_GET_FILE_SIZE_NANOS)

    actual fun getEnvGetFileModificationTimeNanos(): Long =
        metric(PerfContextMetric.ENV_GET_FILE_MODIFICATION_TIME_NANOS)

    actual fun getEnvRenameFileNanos(): Long = metric(PerfContextMetric.ENV_RENAME_FILE_NANOS)

    actual fun getEnvLinkFileNanos(): Long = metric(PerfContextMetric.ENV_LINK_FILE_NANOS)

    actual fun getEnvLockFileNanos(): Long = metric(PerfContextMetric.ENV_LOCK_FILE_NANOS)

    actual fun getEnvUnlockFileNanos(): Long = metric(PerfContextMetric.ENV_UNLOCK_FILE_NANOS)

    actual fun getEnvNewLoggerNanos(): Long = metric(PerfContextMetric.ENV_NEW_LOGGER_NANOS)

    actual fun getGetCpuNanos(): Long = metric(PerfContextMetric.GET_CPU_NANOS)

    actual fun getIterNextCpuNanos(): Long = metric(PerfContextMetric.ITER_NEXT_CPU_NANOS)

    actual fun getIterPrevCpuNanos(): Long = metric(PerfContextMetric.ITER_PREV_CPU_NANOS)

    actual fun getIterSeekCpuNanos(): Long = metric(PerfContextMetric.ITER_SEEK_CPU_NANOS)

    actual fun getEncryptDataNanos(): Long = metric(PerfContextMetric.ENCRYPT_DATA_NANOS)

    actual fun getDecryptDataNanos(): Long = metric(PerfContextMetric.DECRYPT_DATA_NANOS)

    actual fun getNumberAsyncSeek(): Long = metric(PerfContextMetric.NUMBER_ASYNC_SEEK)

    actual fun toString(excludeZeroCounters: Boolean): String {
        checkOwnerThread()
        val raw = requireNotNull(rocksdb_perfcontext_report(native, if (excludeZeroCounters) 1u else 0u)) {
            "RocksDB returned null perf context report"
        }
        return try {
            raw.toKString()
        } finally {
            rocksdb_free(raw)
        }
    }

    private enum class PerfContextMetric(val id: Int? = null) {
        USER_KEY_COMPARISON_COUNT(rocksdb.rocksdb_user_key_comparison_count.toInt()),
        BLOCK_CACHE_HIT_COUNT(rocksdb.rocksdb_block_cache_hit_count.toInt()),
        BLOCK_READ_COUNT(rocksdb.rocksdb_block_read_count.toInt()),
        BLOCK_READ_BYTE(rocksdb.rocksdb_block_read_byte.toInt()),
        BLOCK_READ_TIME(rocksdb.rocksdb_block_read_time.toInt()),
        BLOCK_READ_CPU_TIME(rocksdb.rocksdb_block_read_cpu_time.toInt()),
        BLOCK_CACHE_INDEX_HIT_COUNT,
        BLOCK_CACHE_STANDALONE_HANDLE_COUNT,
        BLOCK_CACHE_REAL_HANDLE_COUNT,
        INDEX_BLOCK_READ_COUNT,
        BLOCK_CACHE_FILTER_HIT_COUNT,
        FILTER_BLOCK_READ_COUNT,
        COMPRESSION_DICT_BLOCK_READ_COUNT,
        SECONDARY_CACHE_HIT_COUNT,
        COMPRESSED_SEC_CACHE_INSERT_REAL_COUNT,
        COMPRESSED_SEC_CACHE_INSERT_DUMMY_COUNT,
        COMPRESSED_SEC_CACHE_UNCOMPRESSED_BYTES,
        COMPRESSED_SEC_CACHE_COMPRESSED_BYTES,
        BLOCK_CHECKSUM_TIME(rocksdb.rocksdb_block_checksum_time.toInt()),
        BLOCK_DECOMPRESS_TIME(rocksdb.rocksdb_block_decompress_time.toInt()),
        GET_READ_BYTES(rocksdb.rocksdb_get_read_bytes.toInt()),
        MULTIGET_READ_BYTES(rocksdb.rocksdb_multiget_read_bytes.toInt()),
        ITER_READ_BYTES(rocksdb.rocksdb_iter_read_bytes.toInt()),
        BLOB_CACHE_HIT_COUNT(rocksdb.rocksdb_blob_cache_hit_count.toInt()),
        BLOB_CACHE_READ_BYTE(null),
        BLOB_READ_COUNT(rocksdb.rocksdb_blob_read_count.toInt()),
        BLOB_READ_BYTE(rocksdb.rocksdb_blob_read_byte.toInt()),
        BLOB_READ_TIME(rocksdb.rocksdb_blob_read_time.toInt()),
        BLOB_CHECKSUM_TIME(rocksdb.rocksdb_blob_checksum_time.toInt()),
        BLOB_DECOMPRESS_TIME(rocksdb.rocksdb_blob_decompress_time.toInt()),
        INTERNAL_KEY_SKIPPED_COUNT(rocksdb.rocksdb_internal_key_skipped_count.toInt()),
        INTERNAL_DELETE_SKIPPED_COUNT(rocksdb.rocksdb_internal_delete_skipped_count.toInt()),
        INTERNAL_RECENT_SKIPPED_COUNT(rocksdb.rocksdb_internal_recent_skipped_count.toInt()),
        INTERNAL_MERGE_COUNT(rocksdb.rocksdb_internal_merge_count.toInt()),
        INTERNAL_MERGE_POINT_LOOKUP_COUNT(rocksdb.rocksdb_internal_merge_point_lookup_count.toInt()),
        INTERNAL_RANGE_DEL_RESEEK_COUNT(rocksdb.rocksdb_internal_range_del_reseek_count.toInt()),
        GET_SNAPSHOT_TIME(rocksdb.rocksdb_get_snapshot_time.toInt()),
        GET_FROM_MEMTABLE_TIME(rocksdb.rocksdb_get_from_memtable_time.toInt()),
        GET_FROM_MEMTABLE_COUNT(rocksdb.rocksdb_get_from_memtable_count.toInt()),
        GET_POST_PROCESS_TIME(rocksdb.rocksdb_get_post_process_time.toInt()),
        GET_FROM_OUTPUT_FILES_TIME(rocksdb.rocksdb_get_from_output_files_time.toInt()),
        SEEK_ON_MEMTABLE_TIME(rocksdb.rocksdb_seek_on_memtable_time.toInt()),
        SEEK_ON_MEMTABLE_COUNT(rocksdb.rocksdb_seek_on_memtable_count.toInt()),
        NEXT_ON_MEMTABLE_COUNT(rocksdb.rocksdb_next_on_memtable_count.toInt()),
        PREV_ON_MEMTABLE_COUNT(rocksdb.rocksdb_prev_on_memtable_count.toInt()),
        SEEK_CHILD_SEEK_TIME(rocksdb.rocksdb_seek_child_seek_time.toInt()),
        SEEK_CHILD_SEEK_COUNT(rocksdb.rocksdb_seek_child_seek_count.toInt()),
        SEEK_MIN_HEAP_TIME(rocksdb.rocksdb_seek_min_heap_time.toInt()),
        SEEK_MAX_HEAP_TIME(rocksdb.rocksdb_seek_max_heap_time.toInt()),
        SEEK_INTERNAL_SEEK_TIME(rocksdb.rocksdb_seek_internal_seek_time.toInt()),
        FIND_NEXT_USER_ENTRY_TIME(rocksdb.rocksdb_find_next_user_entry_time.toInt()),
        WRITE_WAL_TIME(rocksdb.rocksdb_write_wal_time.toInt()),
        WRITE_MEMTABLE_TIME(rocksdb.rocksdb_write_memtable_time.toInt()),
        WRITE_DELAY_TIME(rocksdb.rocksdb_write_delay_time.toInt()),
        WRITE_SCHEDULING_FLUSHES_COMPACTIONS_TIME,
        WRITE_PRE_AND_POST_PROCESS_TIME(rocksdb.rocksdb_write_pre_and_post_process_time.toInt()),
        WRITE_THREAD_WAIT_NANOS,
        DB_MUTEX_LOCK_NANOS(rocksdb.rocksdb_db_mutex_lock_nanos.toInt()),
        DB_CONDITION_WAIT_NANOS(rocksdb.rocksdb_db_condition_wait_nanos.toInt()),
        MERGE_OPERATOR_TIME_NANOS(rocksdb.rocksdb_merge_operator_time_nanos.toInt()),
        READ_INDEX_BLOCK_NANOS(rocksdb.rocksdb_read_index_block_nanos.toInt()),
        READ_FILTER_BLOCK_NANOS(rocksdb.rocksdb_read_filter_block_nanos.toInt()),
        NEW_TABLE_BLOCK_ITER_NANOS(rocksdb.rocksdb_new_table_block_iter_nanos.toInt()),
        NEW_TABLE_ITERATOR_NANOS(rocksdb.rocksdb_new_table_iterator_nanos.toInt()),
        BLOCK_SEEK_NANOS(rocksdb.rocksdb_block_seek_nanos.toInt()),
        FIND_TABLE_NANOS(rocksdb.rocksdb_find_table_nanos.toInt()),
        BLOOM_MEMTABLE_HIT_COUNT(rocksdb.rocksdb_bloom_memtable_hit_count.toInt()),
        BLOOM_MEMTABLE_MISS_COUNT(rocksdb.rocksdb_bloom_memtable_miss_count.toInt()),
        BLOOM_SST_HIT_COUNT(rocksdb.rocksdb_bloom_sst_hit_count.toInt()),
        BLOOM_SST_MISS_COUNT(rocksdb.rocksdb_bloom_sst_miss_count.toInt()),
        KEY_LOCK_WAIT_TIME(rocksdb.rocksdb_key_lock_wait_time.toInt()),
        KEY_LOCK_WAIT_COUNT(rocksdb.rocksdb_key_lock_wait_count.toInt()),
        ENV_NEW_SEQUENTIAL_FILE_NANOS(rocksdb.rocksdb_env_new_sequential_file_nanos.toInt()),
        ENV_NEW_RANDOM_ACCESS_FILE_NANOS(rocksdb.rocksdb_env_new_random_access_file_nanos.toInt()),
        ENV_NEW_WRITABLE_FILE_NANOS(rocksdb.rocksdb_env_new_writable_file_nanos.toInt()),
        ENV_REUSE_WRITABLE_FILE_NANOS(rocksdb.rocksdb_env_reuse_writable_file_nanos.toInt()),
        ENV_NEW_RANDOM_RW_FILE_NANOS(rocksdb.rocksdb_env_new_random_rw_file_nanos.toInt()),
        ENV_NEW_DIRECTORY_NANOS(rocksdb.rocksdb_env_new_directory_nanos.toInt()),
        ENV_FILE_EXISTS_NANOS(rocksdb.rocksdb_env_file_exists_nanos.toInt()),
        ENV_GET_CHILDREN_NANOS(rocksdb.rocksdb_env_get_children_nanos.toInt()),
        ENV_GET_CHILDREN_FILE_ATTRIBUTES_NANOS(rocksdb.rocksdb_env_get_children_file_attributes_nanos.toInt()),
        ENV_DELETE_FILE_NANOS(rocksdb.rocksdb_env_delete_file_nanos.toInt()),
        ENV_CREATE_DIR_NANOS(rocksdb.rocksdb_env_create_dir_nanos.toInt()),
        ENV_CREATE_DIR_IF_MISSING_NANOS(rocksdb.rocksdb_env_create_dir_if_missing_nanos.toInt()),
        ENV_DELETE_DIR_NANOS(rocksdb.rocksdb_env_delete_dir_nanos.toInt()),
        ENV_GET_FILE_SIZE_NANOS(rocksdb.rocksdb_env_get_file_size_nanos.toInt()),
        ENV_GET_FILE_MODIFICATION_TIME_NANOS(rocksdb.rocksdb_env_get_file_modification_time_nanos.toInt()),
        ENV_RENAME_FILE_NANOS(rocksdb.rocksdb_env_rename_file_nanos.toInt()),
        ENV_LINK_FILE_NANOS(rocksdb.rocksdb_env_link_file_nanos.toInt()),
        ENV_LOCK_FILE_NANOS(rocksdb.rocksdb_env_lock_file_nanos.toInt()),
        ENV_UNLOCK_FILE_NANOS(rocksdb.rocksdb_env_unlock_file_nanos.toInt()),
        ENV_NEW_LOGGER_NANOS(rocksdb.rocksdb_env_new_logger_nanos.toInt()),
        GET_CPU_NANOS,
        ITER_NEXT_CPU_NANOS,
        ITER_PREV_CPU_NANOS,
        ITER_SEEK_CPU_NANOS,
        ENCRYPT_DATA_NANOS,
        DECRYPT_DATA_NANOS,
        NUMBER_ASYNC_SEEK(rocksdb.rocksdb_number_async_seek.toInt());
    }
}
