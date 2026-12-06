package maryk.rocksdb

import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * A copied RocksDB thread status. The database and column-family names are
 * absent when the thread has no associated database or column family.
 * The meaning of each entry in [operationProperties] depends on [operationType].
 */
data class ThreadStatusSnapshot(
    val threadId: Long,
    val threadType: ThreadType,
    val dbName: String?,
    val columnFamilyName: String?,
    val operationType: OperationType,
    val operationElapsedMicros: Long,
    val operationStage: OperationStage,
    val operationProperties: List<Long>,
    val stateType: StateType,
) {
    /** Elapsed time in the current operation, suitable for Kotlin duration formatting. */
    val operationElapsed: Duration get() = operationElapsedMicros.microseconds

    /**
     * Decodes the engine's flush and compaction properties. Other operation types
     * have no named properties. Missing entries in a partial snapshot are omitted.
     */
    fun namedOperationProperties(): Map<String, ULong> = when (operationType) {
        OperationType.OP_FLUSH -> buildMap {
            putProperty(0, "JobID")
            putProperty(1, "BytesMemtables")
            putProperty(2, "BytesWritten")
        }
        OperationType.OP_COMPACTION -> buildMap {
            putProperty(0, "JobID")
            operationProperties.getOrNull(1)?.toULong()?.let { levels ->
                put("BaseInputLevel", levels shr 32)
                put("OutputLevel", levels and 0xffffffffuL)
            }
            operationProperties.getOrNull(2)?.toULong()?.let { flags ->
                put("IsManual", (flags shr 1) and 1uL)
                put("IsDeletion", (flags shr 2) and 1uL)
                put("IsTrivialMove", (flags shr 3) and 1uL)
            }
            putProperty(3, "TotalInputBytes")
            putProperty(4, "BytesRead")
            putProperty(5, "BytesWritten")
        }
        else -> emptyMap()
    }

    private fun MutableMap<String, ULong>.putProperty(index: Int, name: String) {
        operationProperties.getOrNull(index)?.let { put(name, it.toULong()) }
    }

    enum class ThreadType {
        HIGH_PRIORITY,
        LOW_PRIORITY,
        USER,
        BOTTOM_PRIORITY,
        READ_PRIORITY,
    }

    enum class OperationType {
        OP_UNKNOWN,
        OP_COMPACTION,
        OP_FLUSH,
        OP_DBOPEN,
        OP_GET,
        OP_MULTIGET,
        OP_DBITERATOR,
        OP_VERIFY_DB_CHECKSUM,
        OP_VERIFY_FILE_CHECKSUMS,
        OP_GETENTITY,
        OP_MULTIGETENTITY,
        OP_GET_FILE_CHECKSUMS_FROM_CURRENT_MANIFEST,
        OP_LAZY_RESOLVE,
    }

    enum class OperationStage {
        STAGE_UNKNOWN,
        STAGE_FLUSH_RUN,
        STAGE_FLUSH_WRITE_L0,
        STAGE_COMPACTION_PREPARE,
        STAGE_COMPACTION_RUN,
        STAGE_COMPACTION_PROCESS_KV,
        STAGE_COMPACTION_INSTALL,
        STAGE_COMPACTION_SYNC_FILE,
        STAGE_PICK_MEMTABLES_TO_FLUSH,
        STAGE_MEMTABLE_ROLLBACK,
        STAGE_MEMTABLE_INSTALL_FLUSH_RESULTS,
    }

    enum class StateType {
        STATE_UNKNOWN,
        STATE_MUTEX_WAIT,
    }
}

/**
 * Copies the latest snapshot of threads registered with this environment.
 * Enable [Options.setEnableThreadTracking] when opening a database to get
 * operation details for its threads.
 *
 * @throws RocksDBException if the environment cannot provide a thread list.
 */
expect fun Env.threadStatus(): List<ThreadStatusSnapshot>
