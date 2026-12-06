package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OptionsPropertiesTest {
    @Test
    fun ribbonFilterIsBuiltIntoTheFlushedTable() {
        assertFailsWith<IllegalArgumentException> { columnFamilyOptionsWithRibbonFilter(Double.NaN).close() }
        assertFailsWith<IllegalArgumentException> { columnFamilyOptionsWithRibbonFilter(bloomBeforeLevel = -2).close() }
        DBOptions().setCreateIfMissing(true).use { dbOptions ->
            columnFamilyOptionsWithRibbonFilter(10.25, bloomBeforeLevel = -1).use { familyOptions ->
                openRocksDB(dbOptions, familyOptions, createTestDBFolder("ribbon-properties")).use { db ->
                    repeat(200) { index -> db.put(byteArrayOf(index.toByte(), 0), byteArrayOf(index.toByte())) }
                    FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                    val table = db.tableProperties().values.single()
                    assertEquals("ribbonfilter", table.filterPolicyName())
                    assertTrue(table.filterSize() > 0)
                    assertContentEquals(byteArrayOf(151.toByte()), db.get(byteArrayOf(151.toByte(), 0)))
                }
            }
        }
    }

    @Test
    fun databaseAndFamilyPropertiesReachAnOpenDatabase() {
        optionsFromBooleanProperties(emptyMap()).use { assertFalse(it.createIfMissing()) }
        val properties = mapOf(
            RocksDBBooleanProperty.WRITE_IDENTITY_FILE to false,
            RocksDBBooleanProperty.TRACK_AND_VERIFY_WALS_IN_MANIFEST to true,
            RocksDBBooleanProperty.VERIFY_SST_UNIQUE_ID_IN_MANIFEST to true,
            RocksDBBooleanProperty.COMPACTION_VERIFY_RECORD_COUNT to true,
            RocksDBBooleanProperty.PREFIX_SEEK_OPT_IN_ONLY to true,
            RocksDBBooleanProperty.TARGET_FILE_SIZE_IS_UPPER_BOUND to true,
        )
        optionsFromBooleanProperties(properties).setCreateIfMissing(true).use { options ->
            val path = createTestDBFolder("boolean-properties")
            val key = byteArrayOf(1, 0)
            val value = byteArrayOf(2)
            openRocksDB(options, path).use { db ->
                db.put(key, value)
                FlushOptions().setWaitForFlush(true).use { db.flush(it) }
            }
            openRocksDB(options, path).use { db -> assertContentEquals(value, db.get(key)) }
        }
    }
}
