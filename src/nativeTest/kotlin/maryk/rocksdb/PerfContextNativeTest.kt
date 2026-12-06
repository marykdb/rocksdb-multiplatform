package maryk.rocksdb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import maryk.rocksdb.util.createTestDBFolder

class PerfContextNativeTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun invalidPerfLevelsLeaveTheCurrentThreadLevelUnchanged() {
        openRocksDB(createTestDBFolder("invalid-perf-level")).use { db ->
            val original = db.getPerfLevel()
            try {
                db.setPerfLevel(PerfLevel.ENABLE_COUNT)
                for (level in listOf(PerfLevel.UNINITIALIZED, PerfLevel.OUT_OF_BOUNDS)) {
                    assertFailsWith<IllegalArgumentException> { db.setPerfLevel(level) }
                    assertEquals(PerfLevel.ENABLE_COUNT, db.getPerfLevel())
                }
            } finally {
                db.setPerfLevel(original)
            }
        }
    }

    @Test
    fun perfContextAccessRequiresTheCreatingThread() = runBlocking {
        openRocksDB(createTestDBFolder("perf-context-thread")).use { db ->
            db.getPerfContext().use { context ->
                withContext(Dispatchers.Default) {
                    assertFailsWith<IllegalStateException> { context.getReadBytes() }
                    assertFailsWith<IllegalStateException> { context.reset() }
                    assertFailsWith<IllegalStateException> { context.toString(excludeZeroCounters = false) }
                    db.getPerfContext().use { local ->
                        local.reset()
                        assertEquals(0L, local.getReadBytes())
                    }
                }
                context.reset()
                assertEquals(0L, context.getReadBytes())
            }
        }
    }

    @Test
    fun namedCountersMatchTheCurrentRocksDbMetrics() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("PerfContextNativeTest_metrics")).use { db ->
                val oldLevel = db.getPerfLevel()
                try {
                    db.setPerfLevel(PerfLevel.ENABLE_TIME_AND_CPU_TIME_EXCEPT_FOR_MUTEX)
                    val key = byteArrayOf(1)
                    val value = ByteArray(47) { index -> index.toByte() }
                    db.put(key, value)
                    db.getPerfContext().use { context ->
                        context.reset()
                        repeat(12) { assertContentEquals(value, db[key]) }
                        assertEquals(12L * value.size, context.getReadBytes())
                        assertEquals(12L, context.getFromMemtableCount())

                        val report = context.toString(excludeZeroCounters = false)
                        val cpuTime = Regex("(?:^|, )get_cpu_nanos = ([0-9]+)")
                            .find(report)?.groupValues?.get(1)?.toLong()
                        assertEquals(cpuTime, context.getGetCpuNanos())
                    }
                } finally {
                    db.setPerfLevel(oldLevel)
                }
            }
        }
    }

    @Test
    fun blobCacheReadBytesAreTakenFromTheNativeReport() {
        LRUCache(4L * 1024 * 1024).use { cache ->
            Options().setCreateIfMissing(true).setEnableBlobFiles(true).setMinBlobSize(16).use { options ->
                rocksdb.rocksdb_options_set_blob_cache(options.native, cache.native)
                openRocksDB(options, createTestDBFolder("perf-blob-cache")).use { db ->
                    val key = byteArrayOf(1)
                    val value = ByteArray(128) { it.toByte() }
                    db.put(key, value)
                    FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                    assertContentEquals(value, db.get(key))

                    val original = db.getPerfLevel()
                    try {
                        db.setPerfLevel(PerfLevel.ENABLE_COUNT)
                        db.getPerfContext().use { context ->
                            context.reset()
                            assertEquals(0L, context.getBlobCacheReadByte())
                            repeat(2) { assertContentEquals(value, db.get(key)) }
                            assertEquals(2L, context.getBlobCacheHitCount())
                            assertEquals(2L * value.size, context.getBlobCacheReadByte())
                        }
                    } finally {
                        db.setPerfLevel(original)
                    }
                }
            }
        }
    }

    @Test
    fun perfContextReportIsCopiedAndFreed() {
        val dbPath = createTestDBFolder("PerfContextNativeTest_report")

        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { db ->
                db.setPerfLevel(PerfLevel.ENABLE_TIME)
                db.getPerfContext().use { context ->
                    context.reset()
                    db.put("perf-key".encodeToByteArray(), "perf-value".encodeToByteArray())
                    db["perf-key".encodeToByteArray()]

                    assertTrue(context.toString(excludeZeroCounters = false).isNotEmpty())
                    assertTrue(context.toString(excludeZeroCounters = true).isNotEmpty())
                }
            }
        }
    }
}
