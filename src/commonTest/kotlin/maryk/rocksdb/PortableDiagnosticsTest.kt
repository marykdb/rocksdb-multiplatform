package maryk.rocksdb

import maryk.position
import maryk.rocksdb.util.createTestDBFolder
import maryk.wrapByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds

class PortableDiagnosticsTest {
    init { loadRocksDBLibrary() }

    @Test
    fun diagnosticsAndOptionConstructorsUsePortableValues() {
        val version = rocksDBVersion()
        assertTrue(version.major > 0)
        assertEquals("${version.major}.${version.minor}.${version.patch}", version.toString())
        val histogram = createHistogramData(1.0, 2.0, 3.0, 4.0, 5.0, max = 9.0, count = 7, sum = 42, min = 0.5)
        assertEquals(1.0, histogram.getMedian())
        assertEquals(3.0, histogram.getPercentile99())
        assertEquals(0.5, histogram.getMin())
        assertEquals(9.0, histogram.getMax())
        assertEquals(42L, histogram.getSum())
        assertEquals(7L, histogram.getCount())
        assertFailsWith<IllegalArgumentException> { createHistogramData(0.0, 0.0, 0.0, 0.0, 0.0, count = -1) }

        ReadOptions(false, true).use { options ->
            assertFalse(options.verifyChecksums())
            assertTrue(options.fillCache())
        }
        IngestExternalFileOptions(true, false, false, true).use { options ->
            assertTrue(options.moveFiles())
            assertFalse(options.snapshotConsistency())
            assertFalse(options.allowGlobalSeqNo())
            assertTrue(options.allowBlockingFlush())
        }
        val db = openRocksDB(createTestDBFolder("db-lifecycle-query"))
        db.use {
            assertFalse(it.isClosed())
            val databaseTypes = effectiveDBOptionTypes()
            val familyTypes = effectiveColumnFamilyOptionTypes()
            assertEquals(OptionValueType.INT, databaseTypes["max_open_files"])
            assertEquals(OptionValueType.BOOLEAN, databaseTypes["strict_bytes_per_sync"])
            assertEquals(OptionValueType.DOUBLE, familyTypes["memtable_prefix_bloom_size_ratio"])
            assertEquals(OptionValueType.INT_ARRAY, familyTypes["max_bytes_for_level_multiplier_additional"])
            assertTrue(it.effectiveDBOptions().keys.all(databaseTypes::containsKey))
            assertTrue(it.effectiveColumnFamilyOptions().keys.all(familyTypes::containsKey))
        }
        assertTrue(db.isClosed())
    }

    @Test
    fun multipartBatchesAndIndexedBufferSeeks() {
        assertFailsWith<IllegalArgumentException> { createWriteBatch(-1) }
        createWriteBatch(256).use { batch ->
            batch.putParts(arrayOf(byteArrayOf(1), byteArrayOf(0)), arrayOf(byteArrayOf(2)))
            batch.deleteParts(arrayOf(byteArrayOf(4)))
            assertEquals(2, batch.count())
            assertTrue(batch.hasPut())
            assertTrue(batch.hasDelete())
        }
        WriteBatchWithIndex().use { batch ->
            batch.putParts(arrayOf(byteArrayOf(1), byteArrayOf(0)), arrayOf(byteArrayOf(2)))
            batch.mergeParts(arrayOf(byteArrayOf(3)), arrayOf(byteArrayOf(4)))
            batch.newIterator().use { iterator ->
                wrapByteBuffer(byteArrayOf(99, 2)) { input ->
                    input.position(1)
                    iterator.seekFromBuffer(input)
                    assertEquals(2, input.position())
                    iterator.entry().use { assertEquals(3.toByte(), it.getKey()[0]) }
                    input.position(1)
                    iterator.seekForPrevFromBuffer(input)
                    assertEquals(2, input.position())
                    iterator.entry().use { assertEquals(1.toByte(), it.getKey()[0]) }
                }
            }
        }
    }

    @Test
    fun decodesThreadCompactionLevelsAndFlags() {
        val snapshot = ThreadStatusSnapshot(
            threadId = 1, threadType = ThreadStatusSnapshot.ThreadType.LOW_PRIORITY,
            dbName = null, columnFamilyName = null, operationType = ThreadStatusSnapshot.OperationType.OP_COMPACTION,
            operationElapsedMicros = 42, operationStage = ThreadStatusSnapshot.OperationStage.STAGE_COMPACTION_RUN,
            operationProperties = listOf(7, (2L shl 32) or 3, 10, 100, 50, 25),
            stateType = ThreadStatusSnapshot.StateType.STATE_UNKNOWN,
        )
        assertEquals(42.microseconds, snapshot.operationElapsed)
        assertEquals(
            mapOf(
                "JobID" to 7uL, "BaseInputLevel" to 2uL, "OutputLevel" to 3uL, "IsManual" to 1uL,
                "IsDeletion" to 0uL, "IsTrivialMove" to 1uL, "TotalInputBytes" to 100uL,
                "BytesRead" to 50uL, "BytesWritten" to 25uL,
            ),
            snapshot.namedOperationProperties(),
        )
    }

    @Test
    fun integerPropertiesAggregateAcrossColumnFamilies() {
        val property = "rocksdb.num-entries-active-mem-table"
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("aggregated-property")).use { db ->
                ColumnFamilyOptions().use { familyOptions ->
                    db.createColumnFamily(ColumnFamilyDescriptor("other".encodeToByteArray(), familyOptions)).use { family ->
                        db.put(byteArrayOf(1), byteArrayOf(11))
                        db.put(family, byteArrayOf(2), byteArrayOf(22))
                        db.put(family, byteArrayOf(3), byteArrayOf(33))

                        assertEquals(1L, db.getLongProperty(property))
                        assertEquals(2L, db.getLongProperty(family, property))
                        assertEquals(3L, db.getAggregatedLongProperty(property))
                        assertFailsWith<RocksDBException> {
                            db.getAggregatedLongProperty("rocksdb.unknown-property")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun threadStatusSnapshotSurvivesDatabaseClose() {
        val threads = Options().setCreateIfMissing(true).setEnableThreadTracking(true).use { options ->
            openRocksDB(options, createTestDBFolder("thread-status")).use { db ->
                db.put(byteArrayOf(1), byteArrayOf(2))
                FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                getDefaultEnv().threadStatus()
            }
        }

        assertTrue(threads.isNotEmpty())
        assertEquals(threads.size, threads.map { it.threadId }.distinct().size)
        assertTrue(threads.all { it.operationProperties.isNotEmpty() })
    }

    @Test
    fun canceledRangeCompactionCanBeRetriedWithTheSameOptions() {
        val key = byteArrayOf(2)
        val value = byteArrayOf(3)
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("range-compaction-cancellation")).use { db ->
                CompactRangeOptions().use { compaction ->
                    assertFalse(compaction.canceled())
                    assertSame(compaction, compaction.setCanceled(true))
                    assertTrue(compaction.canceled())
                    db.put(key, value)

                    val error = assertFailsWith<RocksDBException> {
                        db.compactRange(null, byteArrayOf(1), byteArrayOf(4), compaction)
                    }
                    assertEquals(StatusCode.Incomplete, error.getStatus()?.getCode())
                    assertTrue(compaction.canceled())

                    assertSame(compaction, compaction.setCanceled(false))
                    assertFalse(compaction.canceled())
                    db.compactRange(null, null, null, compaction)
                    assertContentEquals(value, db.get(key))
                }
            }
        }
    }
}
