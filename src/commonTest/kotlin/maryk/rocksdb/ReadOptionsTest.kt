package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadOptionsTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun verifyChecksum() {
        ReadOptions().use { opt ->
            val boolValue = Random.nextBoolean()
            opt.setVerifyChecksums(boolValue)
            assertEquals(boolValue, opt.verifyChecksums())
        }
    }

    @Test
    fun fillCache() {
        ReadOptions().use { opt ->
            val boolValue = Random.nextBoolean()
            opt.setFillCache(boolValue)
            assertEquals(boolValue, opt.fillCache())
        }
    }

    @Test
    fun prefixSameAsStart() {
        ReadOptions().use { opt ->
            opt.setPrefixSameAsStart(true)
            assertTrue(opt.prefixSameAsStart())
        }
    }

    @Test
    fun userTimestampsRoundTripAndClear() {
        val upper = byteArrayOf(0, 7, 0)
        val lower = byteArrayOf(0, 2, 0)
        Slice(upper).use { upperSlice ->
            Slice(lower).use { lowerSlice ->
                ReadOptions().use { opt ->
                    assertNull(opt.timestamp())
                    assertNull(opt.iterStartTs())
                    opt.setTimestamp(upperSlice).setIterStartTs(lowerSlice)
                    assertNotNull(opt.timestamp()).use { assertContentEquals(upper, it.data()) }
                    assertNotNull(opt.iterStartTs()).use { assertContentEquals(lower, it.data()) }
                    opt.setTimestamp(null).setIterStartTs(null)
                    assertNull(opt.timestamp())
                    assertNull(opt.iterStartTs())
                }
            }
        }
    }

    @Test
    fun timestampReachesTheEngineAndCanBeCleared() {
        val key = byteArrayOf(0, 1)
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("read-timestamp-on-plain-column")).use { db ->
                db.put(key, key)
                Slice(byteArrayOf(0, 3)).use { timestamp ->
                    ReadOptions().setTimestamp(timestamp).use { readOptions ->
                        assertFailsWith<RocksDBException> { db.get(readOptions, key) }
                        readOptions.setTimestamp(null)
                        assertContentEquals(key, db.get(readOptions, key))
                    }
                }
            }
        }
    }

    @Test
    fun snapshotRoundTrip() {
        val dbPath = createTestDBFolder("ReadOptionsTest_snapshot")
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { db ->
                val snapshot = db.getSnapshot()
                assertNotNull(snapshot)
                try {
                    ReadOptions().use { opt ->
                        assertNull(opt.snapshot())
                        opt.setSnapshot(snapshot)
                        val boundSnapshot = opt.snapshot()
                        assertNotNull(boundSnapshot)
                        assertEquals(snapshot.getSequenceNumber(), boundSnapshot.getSequenceNumber())
                        opt.setSnapshot(null)
                        assertNull(opt.snapshot())
                    }
                } finally {
                    db.releaseSnapshot(snapshot)
                    snapshot.close()
                }
            }
        }
    }

    @Test
    fun iterateBoundsCopyData() {
        ReadOptions().use { opt ->
            assertNull(opt.iterateLowerBound())
            assertNull(opt.iterateUpperBound())

            val lower = Slice("a")
            val upper = Slice("z")

            opt.setIterateLowerBound(lower)
            opt.setIterateUpperBound(upper)

            val storedLower = opt.iterateLowerBound()
            val storedUpper = opt.iterateUpperBound()

            assertNotNull(storedLower)
            assertNotNull(storedUpper)
            assertContentEquals(lower.data(), storedLower.data())
            assertContentEquals(upper.data(), storedUpper.data())
        }
    }

    @Test
    fun iterateBoundsAcceptEmptySlices() {
        ReadOptions().use { opt ->
            val empty = Slice(ByteArray(0))

            opt.setIterateLowerBound(empty)
            opt.setIterateUpperBound(empty)

            assertNotNull(opt.iterateLowerBound())
            assertNotNull(opt.iterateUpperBound())
            assertContentEquals(ByteArray(0), opt.iterateLowerBound()?.data())
            assertContentEquals(ByteArray(0), opt.iterateUpperBound()?.data())
        }
    }

    @Test
    fun readTierSelection() {
        ReadOptions().use { opt ->
            assertEquals(ReadTier.READ_ALL_TIER, opt.readTier())
            opt.setReadTier(ReadTier.BLOCK_CACHE_TIER)
            assertEquals(ReadTier.BLOCK_CACHE_TIER, opt.readTier())
            opt.setReadTier(ReadTier.PERSISTED_TIER)
            assertEquals(ReadTier.PERSISTED_TIER, opt.readTier())
        }
    }

    @Test
    fun tailingToggle() {
        ReadOptions().use { opt ->
            assertFalse(opt.tailing())
            opt.setTailing(true)
            assertTrue(opt.tailing())
            opt.setTailing(false)
            assertFalse(opt.tailing())
        }
    }

    @Test
    fun failSetVerifyChecksumUninitialized() {
        setupUninitializedReadOptions().use { readOptions ->
            assertFailsWith<Throwable> {
                readOptions.setVerifyChecksums(true)
            }
        }
    }

    @Test
    fun failVerifyChecksumUninitialized() {
        setupUninitializedReadOptions().use { readOptions ->
            assertFailsWith<Throwable> {
                readOptions.verifyChecksums()
            }
        }
    }

    @Test
    fun failSetFillCacheUninitialized() {
        setupUninitializedReadOptions().use { readOptions ->
            assertFailsWith<Throwable> {
                readOptions.setFillCache(true)
            }
        }
    }

    @Test
    fun failFillCacheUninitialized() {
        setupUninitializedReadOptions().use { readOptions ->
            assertFailsWith<Throwable> {
                readOptions.fillCache()
            }
        }
    }

    private fun setupUninitializedReadOptions() =
        ReadOptions().apply {
            close()
        }
}
