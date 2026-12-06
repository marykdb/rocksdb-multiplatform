package maryk.rocksdb

import maryk.rocksdb.util.IntComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OptionCopiesTest {
    init { loadRocksDBLibrary() }

    @Test
    fun optionsCopyRetainsComparatorAndCompressionAfterSourceCloses() {
        val negative = byteArrayOf(-1, -1, -1, -1)
        val positive = byteArrayOf(0, 0, 0, 1)
        IntComparator(null).use { comparator ->
            CompressionOptions().setLevel(3).use { compression ->
                val copy = Options().setCreateIfMissing(true).setComparator(comparator).use { source ->
                    source.configureCompressionOptions(compression)
                    source.copyOptions().also { source.setCreateIfMissing(false) }
                }
                copy.use { options ->
                    assertTrue(options.createIfMissing())
                    options.copyConfiguredCompressionOptions()?.use { assertEquals(3, it.level()) }
                        ?: error("The compression configuration was lost.")
                    openRocksDB(options, createTestDBFolder("options-copy-comparator")).use { db ->
                        db.put(positive, byteArrayOf(1))
                        db.put(negative, byteArrayOf(2))
                        db.newIterator().use { iterator ->
                            iterator.seekToFirst()
                            assertContentEquals(negative, iterator.key())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun databaseOptionsCloneKeepsStatisticsReachableAfterSourceAndSiblingClose() {
        Statistics().use { statistics ->
            val original = DBOptions().setCreateIfMissing(true).setStatistics(statistics)
            val clone = original.use { source ->
                source.copyOptions().use { intermediate -> intermediate.copyOptions() }
            }
            clone.use { databaseOptions ->
                val family = ColumnFamilyOptions().setNumLevels(5).use { source ->
                    source.copyOptions().also { source.setNumLevels(7) }
                }
                family.use { familyOptions ->
                    assertEquals(5, familyOptions.numLevels())
                    openRocksDB(databaseOptions, familyOptions, createTestDBFolder("db-options-copy-stats")).use { db ->
                        db.put(byteArrayOf(1), byteArrayOf(2))
                        assertTrue(statistics.getTickerCount(TickerType.NUMBER_KEYS_WRITTEN) > 0)
                    }
                }
            }
        }
    }

    @Test
    fun clonesAreIndependentlyWritableAndRejectClosedSources() {
        val source = WriteOptions().setSync(true).setLowPri(true).setNoSlowdown(true)
            .setIgnoreMissingColumnFamilies(true).setMemtableInsertHintPerBatch(true)
        val clone = source.use { it.copyOptions() }
        clone.use {
            assertTrue(it.sync())
            assertTrue(it.lowPri())
            assertTrue(it.noSlowdown())
            assertTrue(it.ignoreMissingColumnFamilies())
            assertTrue(it.memtableInsertHintPerBatch())
            assertFalse(it.disableWAL())
            it.setSync(false)
            assertFalse(it.sync())
        }
        assertFailsWith<IllegalStateException> { source.copyOptions() }
        Options().also { it.close() }.let { assertFailsWith<IllegalStateException> { it.copyOptions() } }
        DBOptions().also { it.close() }.let { assertFailsWith<IllegalStateException> { it.copyOptions() } }
        ColumnFamilyOptions().also { it.close() }.let { assertFailsWith<IllegalStateException> { it.copyOptions() } }
    }

    @Test
    fun readOptionsCopyRetainsBoundsSnapshotAndTableFilter() =
        assertReadOptionsCopyRetainsAttachments(ReadOptions::copyOptions)

    @Test
    fun portableReadOptionsCopyRetainsBoundsSnapshotAndTableFilter() =
        assertReadOptionsCopyRetainsAttachments(ReadOptions::copyPortableOptions)

    private fun assertReadOptionsCopyRetainsAttachments(copy: (ReadOptions) -> ReadOptions) {
        openRocksDB(createTestDBFolder("read-options-copy")).use { db ->
            for (key in 1..3) db.put(byteArrayOf(key.toByte()), byteArrayOf(4))
            FlushOptions().setWaitForFlush(true).use { db.flush(it) }
            db.withSnapshot { snapshotRead ->
                db.put(byteArrayOf(2), byteArrayOf(7))
                Slice(byteArrayOf(2)).use { lower ->
                    Slice(byteArrayOf(3)).use { upper ->
                        var tableChecks = 0
                        val filter = object : AbstractTableFilter() {
                            override fun filter(tableProperties: TableProperties): Boolean {
                                tableChecks++
                                return true
                            }
                        }
                        filter.use {
                            val copied = ReadOptions(false, false).use { original ->
                                original.setSnapshot(snapshotRead.snapshot())
                                    .setIterateLowerBound(lower)
                                    .setIterateUpperBound(upper)
                                    .setTableFilter(filter)
                                copy(original)
                            }
                            copied.use { read ->
                                assertFalse(read.verifyChecksums())
                                assertFalse(read.fillCache())
                                db.newIterator(read).use { iterator ->
                                    iterator.seekToFirst()
                                    assertContentEquals(byteArrayOf(2), iterator.key())
                                    assertContentEquals(byteArrayOf(4), iterator.value())
                                    iterator.next()
                                    assertFalse(iterator.isValid())
                                }
                                assertTrue(tableChecks > 0)
                            }
                        }
                    }
                }
            }
        }
    }
}
