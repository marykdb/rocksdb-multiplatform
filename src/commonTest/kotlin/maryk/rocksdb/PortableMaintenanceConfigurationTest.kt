package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PortableMaintenanceConfigurationTest {
    init { loadRocksDBLibrary() }

    @Test
    fun cappedPrefixIncludesShortKeysInTheDefaultAndNamedFamilies() {
        val short = byteArrayOf(1)
        val longer = byteArrayOf(1, 2)
        val value = byteArrayOf(3)

        Options().setCreateIfMissing(true).useCappedPrefixExtractor(2).use { options ->
            openRocksDB(options, createTestDBFolder("capped-prefix")).use { db ->
                ColumnFamilyOptions().useCappedPrefixExtractor(2).use { familyOptions ->
                    db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(65), familyOptions)).use { family ->
                        db.put(short, value)
                        db.put(longer, value)
                        db.put(family, short, value)
                        db.put(family, longer, value)
                        FlushOptions().setWaitForFlush(true).use { db.flush(it, family) }
                        FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                        assertTrue(db.tableProperties().values.single().prefixExtractorName().orEmpty().contains("CappedPrefix"))
                        assertTrue(db.tableProperties(family).values.single().prefixExtractorName().orEmpty().contains("CappedPrefix"))
                        ReadOptions().setPrefixSameAsStart(true).use { read ->
                            db.newIterator(read).use { verifyShortPrefix(it, short) }
                            db.newIterator(family, read).use { verifyShortPrefix(it, short) }
                        }
                    }
                }
            }
        }
    }

    private fun verifyShortPrefix(iterator: RocksIterator, short: ByteArray) {
        iterator.seek(short)
        assertTrue(iterator.isValid())
        assertContentEquals(short, iterator.key())
        iterator.next()
        assertFalse(iterator.isValid())
        iterator.status()
    }

    @Test
    fun compactOnDeletionCollectorIsAttachedToFlushedTables() {
        Options().setCreateIfMissing(true).setDisableAutoCompactions(true).use { options ->
            assertSame(options, options.addCompactOnDeletionCollector(128, 1))
            assertSame(options, options.addCompactOnDeletionCollector(256, 2, 0.5))
            assertSame(options, options.addCompactOnDeletionCollector(0, 0, 0.75))
            openRocksDB(options, createTestDBFolder("compact-on-deletion")).use { db ->
                db.delete(byteArrayOf(1))
                db.put(byteArrayOf(2), byteArrayOf(3))
                FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                val collectorNames = db.tableProperties().values.single().propertyCollectorsNames().orEmpty()
                assertTrue(Regex("CompactOnDeletionCollector").findAll(collectorNames).count() >= 3, collectorNames)
            }
        }
    }

    @Test
    fun invalidCollectorSettingsAreRejectedBeforeCallingTheEngine() {
        Options().use { options ->
            assertFailsWith<IllegalArgumentException> { options.addCompactOnDeletionCollector(0, 1) }
            assertFailsWith<IllegalArgumentException> { options.addCompactOnDeletionCollector(-1, 1, 0.5) }
            assertFailsWith<IllegalArgumentException> { options.addCompactOnDeletionCollector(0, -1, 0.5) }
            assertFailsWith<IllegalArgumentException> { options.addCompactOnDeletionCollector(128, 0) }
            assertFailsWith<IllegalArgumentException> { options.addCompactOnDeletionCollector(128, 1, Double.NaN) }
        }
    }
}
