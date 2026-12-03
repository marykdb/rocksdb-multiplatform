package maryk.rocksdb

import maryk.assertContains
import maryk.assertContainsExactly
import maryk.assertContentEquals
import maryk.doesFolderExist
import maryk.rocksdb.util.BytewiseComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class RocksDBTest {
    init {
        loadRocksDBLibrary()
    }

    private fun createTestFolder() = createTestDBFolder("RocksDBTest")

    @Test
    fun defaultColumnFamilyNameCanBeEditedWithoutChangingOtherCalls() {
        val name = defaultColumnFamily
        val original = name.copyOf()
        try {
            name[0] = 'x'.code.toByte()
            assertContentEquals(original, defaultColumnFamily)
        } finally {
            original.copyInto(name)
        }
    }

    @Test
    fun open() {
        openRocksDB(createTestFolder()).use { db ->
            assertNotNull(db)
        }
    }

    @Test
    fun open_opt() {
        Options().setCreateIfMissing(true).use { opt ->
            openRocksDB(
                opt,
                createTestFolder()
            ).use { db ->
                assertNotNull(db)
            }
        }
    }

    @Test
    fun numericPropertiesPreserveUnsignedValues() {
        openRocksDB(createTestFolder()).use { db ->
            db.getDefaultColumnFamily().use { family ->
                val property = "rocksdb.min-obsolete-sst-number-to-keep"
                assertEquals(ULong.MAX_VALUE, db.getLongProperty(property).toULong())
                assertEquals(ULong.MAX_VALUE, db.getLongProperty(family, property).toULong())
            }
        }
    }

    @Test
    fun missingMapAndNumericPropertiesReportNotFound() {
        openRocksDB(createTestFolder()).use { db ->
            db.getDefaultColumnFamily().use { family ->
                val property = "rocksdb.unknown-property"
                val errors = listOf(
                    assertFailsWith<RocksDBException> { db.getMapProperty(property) },
                    assertFailsWith<RocksDBException> { db.getMapProperty(family, property) },
                    assertFailsWith<RocksDBException> { db.getLongProperty(property) },
                    assertFailsWith<RocksDBException> { db.getLongProperty(family, property) },
                )
                errors.forEach { assertEquals(StatusCode.NotFound, it.getStatus()?.getCode()) }
                assertTrue(db.getMapProperty("rocksdb.cfstats").isNotEmpty())
                assertTrue(db.getMapProperty(family, "rocksdb.cfstats").isNotEmpty())
            }
        }
    }

    @Test
    fun propertyLookupsDoNotTruncateNamesAtNul() {
        openRocksDB(createTestFolder()).use { db ->
            db.getDefaultColumnFamily().use { family ->
                val stringName = "rocksdb.stats\u0000suffix"
                val mapName = "rocksdb.cfstats\u0000suffix"
                val longName = "rocksdb.estimate-num-keys\u0000suffix"
                val errors = listOf(
                    assertFailsWith<RocksDBException> { db.getProperty(stringName) },
                    assertFailsWith<RocksDBException> { db.getProperty(family, stringName) },
                    assertFailsWith<RocksDBException> { db.getMapProperty(mapName) },
                    assertFailsWith<RocksDBException> { db.getMapProperty(family, mapName) },
                    assertFailsWith<RocksDBException> { db.getLongProperty(longName) },
                    assertFailsWith<RocksDBException> { db.getLongProperty(family, longName) },
                )
                errors.forEach { assertEquals(StatusCode.NotFound, it.getStatus()?.getCode()) }
            }
        }
    }

    @Test
    fun openAsSecondary() {
        val dbPath = createTestFolder()
        val secondaryPath = "${dbPath}_secondary"
        val key = "secondary-key".encodeToByteArray()
        val value = "secondary-value".encodeToByteArray()

        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { primary ->
                primary.put(key, value)
                FlushOptions().setWaitForFlush(true).use { flushOptions ->
                    primary.flush(flushOptions)
                }

                openAsSecondaryRocksDB(options, dbPath, secondaryPath).use { secondary ->
                    secondary.tryCatchUpWithPrimary()
                    assertContentEquals(value, secondary[key])
                }
            }
        }
    }

    @Test
    fun openWhenOpen() {
        val dbPath = createTestFolder()

        openRocksDB(dbPath).use {
            try {
                openRocksDB(dbPath).use {
                    fail("Should have thrown an exception when opening the same db twice")
                }
            } catch (e: RocksDBException) {
                assertEquals(StatusCode.IOError, e.getStatus()?.getCode())
                assertEquals(StatusSubCode.None, e.getStatus()?.getSubCode())
                assertTrue(e.getStatus()?.getState()!!.contains("lock "))
            }
        }
    }

    @Test
    fun createColumnFamily() {
        val col1Name = "col1".encodeToByteArray()

        val testFolder = createTestFolder()

        openRocksDB(testFolder).use { db ->
            ColumnFamilyOptions().use { cfOpts ->
                db.createColumnFamily(
                    ColumnFamilyDescriptor(col1Name, cfOpts)
                ).use { col1 ->
                    assertNotNull(col1)
                    assertContentEquals(col1Name, col1.getName())
                }
            }
        }

        val cfHandles = mutableListOf<ColumnFamilyHandle>()
        openRocksDB(
            testFolder,
            listOf(
                ColumnFamilyDescriptor(defaultColumnFamily),
                ColumnFamilyDescriptor(col1Name)
            ),
            cfHandles
        ).use {
            try {
                assertEquals(2, cfHandles.size)
                assertNotNull(cfHandles[1])
                assertContentEquals(col1Name, cfHandles[1].getName())
            } finally {
                for (cfHandle in cfHandles) {
                    cfHandle.close()
                }
            }
        }
    }

    @Test
    fun createColumnFamilies() {
        val col1Name = "col1".encodeToByteArray()
        val col2Name = "col2".encodeToByteArray()

        val testFolder = createTestFolder()

        openRocksDB(testFolder).use { db ->
            ColumnFamilyOptions().use { cfOpts ->
                val cfHandles = db.createColumnFamilies(cfOpts, listOf(col1Name, col2Name))
                try {
                    assertNotNull(cfHandles)
                    assertEquals(2, cfHandles.size)
                    assertContentEquals(col1Name, cfHandles[0].getName())
                    assertContentEquals(col2Name, cfHandles[1].getName())
                } finally {
                    for (cfHandle in cfHandles) {
                        cfHandle.close()
                    }
                }
            }
        }

        val cfHandles = mutableListOf<ColumnFamilyHandle>()
        openRocksDB(
            testFolder,
            listOf(
                ColumnFamilyDescriptor(defaultColumnFamily),
                ColumnFamilyDescriptor(col1Name),
                ColumnFamilyDescriptor(col2Name)
            ),
            cfHandles
        ).use {
            try {
                assertEquals(3, cfHandles.size)
                assertNotNull(cfHandles[1])
                assertContentEquals(col1Name, cfHandles[1].getName())
                assertNotNull(cfHandles[2])
                assertContentEquals(col2Name, cfHandles[2].getName())
            } finally {
                for (cfHandle in cfHandles) {
                    cfHandle.close()
                }
            }
        }
    }

    @Test
    fun failedCreateColumnFamiliesRetainsComparatorForPartialSuccess() {
        val col1Name = "partial_cf".encodeToByteArray()
        val testFolder = createTestFolder()

        openRocksDB(testFolder).use { db ->
            BytewiseComparator(ComparatorOptions()).use { comparator ->
                assertFailsWith<RocksDBException> {
                    ColumnFamilyOptions().setComparator(comparator).use { cfOpts ->
                        db.createColumnFamilies(cfOpts, listOf(col1Name, col1Name))
                    }
                }
            }
        }
    }

    @Test
    fun createColumnFamiliesFromDescriptors() {
        val col1Name = "col1".encodeToByteArray()
        val col2Name = "col2".encodeToByteArray()

        val testFolder = createTestFolder()
        openRocksDB(testFolder).use { db ->
            ColumnFamilyOptions().use { cfOpts ->
                val cfHandles = db.createColumnFamilies(
                    listOf(
                        ColumnFamilyDescriptor(col1Name, cfOpts),
                        ColumnFamilyDescriptor(col2Name, cfOpts)
                    )
                )
                try {
                    assertNotNull(cfHandles)
                    assertEquals(2, cfHandles.size)
                    assertContentEquals(col1Name, cfHandles[0].getName())
                    assertContentEquals(col2Name, cfHandles[1].getName())
                } finally {
                    for (cfHandle in cfHandles) {
                        cfHandle.close()
                    }
                }
            }
        }

        val cfHandles = mutableListOf<ColumnFamilyHandle>()
        openRocksDB(
            testFolder,
            listOf(
                ColumnFamilyDescriptor(defaultColumnFamily),
                ColumnFamilyDescriptor(col1Name),
                ColumnFamilyDescriptor(col2Name)
            ),
            cfHandles
        ).use {
            try {
                assertEquals(3, cfHandles.size)
                assertNotNull(cfHandles[1])
                assertContentEquals(col1Name, cfHandles[1].getName())
                assertNotNull(cfHandles[2])
                assertContentEquals(col2Name, cfHandles[2].getName())
            } finally {
                for (cfHandle in cfHandles) {
                    cfHandle.close()
                }
            }
        }
    }

    @Test
    fun put() {
        openRocksDB(createTestFolder()).use { db ->
            WriteOptions().use { opt ->
                db.put("key1".encodeToByteArray(), "value".encodeToByteArray())
                db.put(opt, "key2".encodeToByteArray(), "12345678".encodeToByteArray())
                assertContentEquals("value".encodeToByteArray(), db["key1".encodeToByteArray()]!!)
                assertContentEquals("12345678".encodeToByteArray(), db["key2".encodeToByteArray()]!!)

                // put
                val key3 = sliceSegment("key3")
                val key4 = sliceSegment("key4")
                val value0 = sliceSegment("value 0")
                val value1 = sliceSegment("value 1")
                db.put(key3.data, key3.offset, key3.len, value0.data, value0.offset, value0.len)
                db.put(opt, key4.data, key4.offset, key4.len, value1.data, value1.offset, value1.len)

                // compare
                assertTrue(value0.isSamePayload(db.get(key3.data, key3.offset, key3.len)))
                assertTrue(value1.isSamePayload(db.get(key4.data, key4.offset, key4.len)))
            }
        }
    }

    @Test
    fun segmentedPutChecksBounds() {
        openRocksDB(createTestFolder()).use { db ->
            val key = "key".encodeToByteArray()
            val value = "value".encodeToByteArray()

            assertFailsWith<IndexOutOfBoundsException> {
                db.put(key, key.size + 1, 1, value, 0, value.size)
            }

            assertFailsWith<IndexOutOfBoundsException> {
                db.put(key, 0, key.size, value, value.size + 1, 1)
            }
        }
    }

    private class Segment(val data: ByteArray, val offset: Int, val len: Int) {
        fun isSamePayload(value: ByteArray?): Boolean {
            if (value == null) {
                return false
            }
            if (value.size != len) {
                return false
            }

            for (i in value.indices) {
                if (data[i + offset] != value[i]) {
                    return false
                }
            }

            return true
        }
    }

    @Test
    fun getWithOutValue() {
        openRocksDB(createTestFolder()).use { db ->
            db.put("key1".encodeToByteArray(), "value".encodeToByteArray())
            db.put("key2".encodeToByteArray(), "12345678".encodeToByteArray())
            val outValue = ByteArray(5)
            // not found value
            var getResult = db.get("keyNotFound".encodeToByteArray(), outValue)
            assertEquals(rocksDBNotFound, getResult)
            // found value which fits in outValue
            getResult = db.get("key1".encodeToByteArray(), outValue)
            assertNotEquals(rocksDBNotFound, getResult)
            assertContentEquals(outValue, "value".encodeToByteArray())
            // found value which fits partially
            getResult = db.get("key2".encodeToByteArray(), outValue)
            assertNotEquals(rocksDBNotFound, getResult)
            assertContentEquals(outValue, "12345".encodeToByteArray())

            val outValue2 = ByteArray(500)
            // not found value
            var getResult2 = db.get("keyNotFound".encodeToByteArray(), 0, "keyNotFound".encodeToByteArray().size, outValue2, 0, outValue2.size)
            assertEquals(rocksDBNotFound, getResult2)
        }
    }

    @Test
    fun getWithOutValueReadOptions() {
        openRocksDB(createTestFolder()).use { db ->
            ReadOptions().use { rOpt ->
                db.put("key1".encodeToByteArray(), "value".encodeToByteArray())
                db.put("key2".encodeToByteArray(), "12345678".encodeToByteArray())
                val outValue = ByteArray(5)
                // not found value
                var getResult = db.get(
                    rOpt, "keyNotFound".encodeToByteArray(),
                    outValue
                )
                assertEquals(rocksDBNotFound, getResult)
                // found value which fits in outValue
                getResult = db.get(rOpt, "key1".encodeToByteArray(), outValue)
                assertNotEquals(rocksDBNotFound, getResult)
                assertContentEquals(outValue, "value".encodeToByteArray())
                // found value which fits partially
                getResult = db.get(rOpt, "key2".encodeToByteArray(), outValue)
                assertNotEquals(rocksDBNotFound, getResult)
                assertContentEquals(outValue, "12345".encodeToByteArray())
            }
        }
    }

    @Test
    fun segmentedGetChecksDestinationBoundsForMissingKeys() {
        openRocksDB(createTestFolder()).use { db ->
            ReadOptions().use { reads ->
                db.getDefaultColumnFamily().use { family ->
                    val missing = "missing".encodeToByteArray()
                    val value = ByteArray(1)
                    assertFailsWith<IndexOutOfBoundsException> { db.get(missing, 0, missing.size, value, 1, 1) }
                    assertFailsWith<IndexOutOfBoundsException> { db.get(reads, missing, 0, missing.size, value, -1, 1) }
                    assertFailsWith<IndexOutOfBoundsException> { db.get(family, missing, 0, missing.size, value, 0, -1) }
                    assertFailsWith<IndexOutOfBoundsException> { db.get(family, reads, missing, 0, missing.size, value, 0, 2) }
                    assertEquals(rocksDBNotFound, db.get(family, reads, missing, 0, missing.size, value, 1, 0))
                }
            }
        }
    }

    @Test
    fun getSupportsEmptyValue() {
        openRocksDB(createTestFolder()).use { db ->
            val key = "empty-value".encodeToByteArray()
            db.put(key, ByteArray(0))

            assertContentEquals(ByteArray(0), db.get(key))

            val outValue = ByteArray(4) { 7 }
            assertEquals(0, db.get(key, outValue))
            assertContentEquals(ByteArray(4) { 7 }, outValue)
        }
    }

    @Test
    fun multiGetAsList() {
        openRocksDB(createTestFolder()).use { db ->
            ReadOptions().use { rOpt ->
                db.put("key1".encodeToByteArray(), "value".encodeToByteArray())
                db.put("key2".encodeToByteArray(), "12345678".encodeToByteArray())
                val lookupKeys = mutableListOf(
                    "key1".encodeToByteArray(),
                    "key2".encodeToByteArray()
                )
                var results = db.multiGetAsList(lookupKeys)
                assertNotNull(results)
                assertEquals(lookupKeys.size, results.size)
                assertContainsExactly(results, "value".encodeToByteArray(), "12345678".encodeToByteArray())
                // test same method with ReadOptions
                results = db.multiGetAsList(rOpt, lookupKeys)
                assertNotNull(results)
                assertContains(results, "value".encodeToByteArray(), "12345678".encodeToByteArray())

                // remove existing key
                lookupKeys.removeAt(1)
                // add non existing key
                lookupKeys.add("key3".encodeToByteArray())
                results = db.multiGetAsList(lookupKeys)
                assertNotNull(results)
                assertContainsExactly(results, "value".encodeToByteArray(), null)
                // test same call with readOptions
                results = db.multiGetAsList(rOpt, lookupKeys)
                assertNotNull(results)
                assertContains(results, "value".encodeToByteArray())
            }
        }
    }

    @Test
    fun multiGetAsListSupportsEmptyKey() {
        openRocksDB(createTestFolder()).use { db ->
            val emptyKey = ByteArray(0)
            val presentKey = "key".encodeToByteArray()
            db.put(emptyKey, "empty".encodeToByteArray())
            db.put(presentKey, "value".encodeToByteArray())

            val results = db.multiGetAsList(listOf(emptyKey, presentKey, "missing".encodeToByteArray()))

            assertContainsExactly(
                results,
                "empty".encodeToByteArray(),
                "value".encodeToByteArray(),
                null,
            )
        }
    }

    @Test
    fun multiGetAsListSupportsEmptyValue() {
        openRocksDB(createTestFolder()).use { db ->
            val emptyValueKey = "empty-value".encodeToByteArray()
            val missingKey = "missing".encodeToByteArray()
            db.put(emptyValueKey, ByteArray(0))

            assertContainsExactly(
                db.multiGetAsList(listOf(emptyValueKey, missingKey)),
                ByteArray(0),
                null,
            )
        }
    }

    @Test
    fun delete() {
        openRocksDB(createTestFolder()).use { db ->
            WriteOptions().use { wOpt ->
                db.put("key1".encodeToByteArray(), "value".encodeToByteArray())
                db.put("key2".encodeToByteArray(), "12345678".encodeToByteArray())
                assertContentEquals("value".encodeToByteArray(), db["key1".encodeToByteArray()])
                assertContentEquals("12345678".encodeToByteArray(), db["key2".encodeToByteArray()])
                db.delete("key1".encodeToByteArray())
                db.delete(wOpt, "key2".encodeToByteArray())
                assertNull(db["key1".encodeToByteArray()])
                assertNull(db["key2".encodeToByteArray()])

                val key3 = sliceSegment("key3")
                val key4 = sliceSegment("key4")
                db.put("key3".encodeToByteArray(), "key3 value".encodeToByteArray())
                db.put("key4".encodeToByteArray(), "key4 value".encodeToByteArray())

                db.delete(key3.data, key3.offset, key3.len)
                db.delete(wOpt, key4.data, key4.offset, key4.len)

                assertNull(db["key3".encodeToByteArray()])
                assertNull(db["key4".encodeToByteArray()])
            }
        }
    }

    @Test
    fun deleteRange() {
        openRocksDB(createTestFolder()).use { db ->
            db.put("key1".encodeToByteArray(), "value".encodeToByteArray())
            db.put("key2".encodeToByteArray(), "12345678".encodeToByteArray())
            db.put("key3".encodeToByteArray(), "abcdefg".encodeToByteArray())
            db.put("key4".encodeToByteArray(), "xyz".encodeToByteArray())
            assertContentEquals("value".encodeToByteArray(), db["key1".encodeToByteArray()])
            assertContentEquals("12345678".encodeToByteArray(), db["key2".encodeToByteArray()])
            assertContentEquals("abcdefg".encodeToByteArray(), db["key3".encodeToByteArray()])
            assertContentEquals("xyz".encodeToByteArray(), db["key4".encodeToByteArray()])
            db.deleteRange("key2".encodeToByteArray(), "key4".encodeToByteArray())
            assertContentEquals("value".encodeToByteArray(), db["key1".encodeToByteArray()])
            assertNull(db["key2".encodeToByteArray()])
            assertNull(db["key3".encodeToByteArray()])
            assertContentEquals("xyz".encodeToByteArray(), db["key4".encodeToByteArray()])
        }
    }

    @Test
    fun getIntProperty() {
        Options().apply {
            setCreateIfMissing(true)
            setMaxWriteBufferNumber(10)
            setMinWriteBufferNumberToMerge(10)
        }.use { options ->
            openRocksDB(
                options,
                createTestFolder()
            ).use { db ->
                WriteOptions().setDisableWAL(true).use { wOpt ->
                    db.put(wOpt, "key1".encodeToByteArray(), "value1".encodeToByteArray())
                    db.put(wOpt, "key2".encodeToByteArray(), "value2".encodeToByteArray())
                    db.put(wOpt, "key3".encodeToByteArray(), "value3".encodeToByteArray())
                    db.put(wOpt, "key4".encodeToByteArray(), "value4".encodeToByteArray())
                    assertTrue(db.getLongProperty("rocksdb.num-entries-active-mem-table") > 0)
                    assertTrue(db.getLongProperty("rocksdb.cur-size-active-mem-table") > 0)
                }
            }
        }
    }

    @Test
    fun getLongPropertyRejectsUnknownProperty() {
        openRocksDB(createTestFolder()).use { db ->
            assertFailsWith<RocksDBException> {
                db.getLongProperty("rocksdb.property-that-does-not-exist")
            }
        }
    }

    @Test
    fun fullCompactRange() {
        Options().apply {
            setCreateIfMissing(true)
            setDisableAutoCompactions(true)
            setCompactionStyle(CompactionStyle.LEVEL)
            setNumLevels(4)
            setWriteBufferSize((100 shl 10).toLong())
            setLevel0FileNumCompactionTrigger(3)
            setTargetFileSizeBase((200 shl 10).toLong())
            setTargetFileSizeMultiplier(1)
            setMaxBytesForLevelBase((500 shl 10).toLong())
            setMaxBytesForLevelMultiplier(1.0)
            setDisableAutoCompactions(false)
        }.use { opt ->
            openRocksDB(
                opt,
                createTestFolder()
            ).use { db ->
                // fill database with key/value pairs
                val b = ByteArray(10000)
                for (i in 0..199) {
                    Random.nextBytes(b)
                    db.put("$i".encodeToByteArray(), b)
                }
                db.compactRange()
            }
        }
    }

    @Test
    fun fullCompactRangeColumnFamily() {
        DBOptions().apply {
            setCreateIfMissing(true)
            setCreateMissingColumnFamilies(true)
        }.use { opt ->
            ColumnFamilyOptions().apply {
                setDisableAutoCompactions(true)
                setCompactionStyle(CompactionStyle.LEVEL)
                setNumLevels(4).setWriteBufferSize((100 shl 10).toLong())
                setLevel0FileNumCompactionTrigger(3)
                setTargetFileSizeBase((200 shl 10).toLong())
                setTargetFileSizeMultiplier(1)
                setMaxBytesForLevelBase((500 shl 10).toLong())
                setMaxBytesForLevelMultiplier(1.0)
                setDisableAutoCompactions(false)
            }.use { new_cf_opts ->
                val columnFamilyDescriptors = listOf(
                    ColumnFamilyDescriptor(defaultColumnFamily),
                    ColumnFamilyDescriptor("new_cf".encodeToByteArray(), new_cf_opts)
                )

                // open database
                val columnFamilyHandles = mutableListOf<ColumnFamilyHandle>()
                openRocksDB(
                    opt,
                    createTestFolder(),
                    columnFamilyDescriptors,
                    columnFamilyHandles
                ).use { db ->
                    try {
                        // fill database with key/value pairs
                        val b = ByteArray(10000)
                        for (i in 0..199) {
                            Random.nextBytes(b)
                            db.put(
                                columnFamilyHandles[1],
                                i.toString().encodeToByteArray(), b
                            )
                        }
                        db.compactRange(columnFamilyHandles[1])
                    } finally {
                        for (handle in columnFamilyHandles) {
                            handle.close()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun compactRangeWithKeys() {
        Options().apply {
            setCreateIfMissing(true)
            setDisableAutoCompactions(true)
            setCompactionStyle(CompactionStyle.LEVEL)
            setNumLevels(4)
            setWriteBufferSize((100 shl 10).toLong())
            setLevel0FileNumCompactionTrigger(3)
            setTargetFileSizeBase((200 shl 10).toLong())
            setTargetFileSizeMultiplier(1)
            setMaxBytesForLevelBase((500 shl 10).toLong())
            setMaxBytesForLevelMultiplier(1.0)
            setDisableAutoCompactions(false)
        }.use { opt ->
            openRocksDB(
                opt,
                createTestFolder()
            ).use { db ->
                // fill database with key/value pairs
                val b = ByteArray(10000)
                for (i in 0..199) {
                    Random.nextBytes(b)
                    db.put(i.toString().encodeToByteArray(), b)
                }
                db.compactRange("0".encodeToByteArray(), "201".encodeToByteArray())
            }
        }
    }

    @Test
    fun compactRangeWithKeysColumnFamily() {
        DBOptions().apply {
            setCreateIfMissing(true)
            setCreateMissingColumnFamilies(true)
        }.use { opt ->
            ColumnFamilyOptions().apply {
                setDisableAutoCompactions(true)
                setCompactionStyle(CompactionStyle.LEVEL)
                setNumLevels(4)
                setWriteBufferSize((100 shl 10).toLong())
                setLevel0FileNumCompactionTrigger(3)
                setTargetFileSizeBase((200 shl 10).toLong())
                setTargetFileSizeMultiplier(1)
                setMaxBytesForLevelBase((500 shl 10).toLong())
                setMaxBytesForLevelMultiplier(1.0)
                setDisableAutoCompactions(false)
            }.use { new_cf_opts ->
                val columnFamilyDescriptors = listOf(
                    ColumnFamilyDescriptor(defaultColumnFamily),
                    ColumnFamilyDescriptor("new_cf".encodeToByteArray(), new_cf_opts)
                )

                // open database
                val columnFamilyHandles = mutableListOf<ColumnFamilyHandle>()
                openRocksDB(
                    opt,
                    createTestFolder(),
                    columnFamilyDescriptors,
                    columnFamilyHandles
                ).use { db ->
                    try {
                        // fill database with key/value pairs
                        val b = ByteArray(10000)
                        for (i in 0..199) {
                            Random.nextBytes(b)
                            db.put(
                                columnFamilyHandles[1],
                                i.toString().encodeToByteArray(), b
                            )
                        }
                        db.compactRange(
                            columnFamilyHandles[1],
                            "0".encodeToByteArray(), "201".encodeToByteArray()
                        )
                    } finally {
                        for (handle in columnFamilyHandles) {
                            handle.close()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun pauseContinueBackgroundWork() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(
                options,
                createTestFolder()
            ).use { db ->
                db.pauseBackgroundWork()
                db.continueBackgroundWork()
                db.pauseBackgroundWork()
                db.continueBackgroundWork()
            }
        }
    }

    @Test
    fun enableDisableFileDeletions() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(
                options,
                createTestFolder()
            ).use { db ->
                db.disableFileDeletions()
                db.enableFileDeletions()
            }
        }
    }

    @Test
    fun destroyDB() {
        Options().setCreateIfMissing(true).use { options ->
            val dbPath = createTestFolder()
            openRocksDB(options, dbPath).use { db ->
                db.put("key1".encodeToByteArray(), "value".encodeToByteArray())
            }
            assertTrue(doesFolderExist(dbPath))
            destroyRocksDB(dbPath, options)
            assertFalse(doesFolderExist(dbPath))
        }
    }

    @Test
    fun destroyDBFailIfOpen() {
        Options().setCreateIfMissing(true).use { options ->
            val dbPath = createTestFolder()
            openRocksDB(options, dbPath).use {
                // Fails as the db is open and locked.
                assertFailsWith<RocksDBException> {
                    destroyRocksDB(dbPath, options)
                }
            }
        }
    }

    @Test
    fun enableAutoCompaction() {
        DBOptions().setCreateIfMissing(true).use { options ->
            val cfDescs = listOf(
                ColumnFamilyDescriptor(defaultColumnFamily)
            )
            val cfHandles = mutableListOf<ColumnFamilyHandle>()
            openRocksDB(options, createTestFolder(), cfDescs, cfHandles).use { db ->
                try {
                    db.enableAutoCompaction(cfHandles)
                } finally {
                    for (cfHandle in cfHandles) {
                        cfHandle.close()
                    }
                }
            }
        }
    }

    @Test
    fun numberLevels() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                assertEquals(7, db.numberLevels())
            }
        }
    }

    @Test
    fun maxMemCompactionLevel() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                assertEquals(0, db.maxMemCompactionLevel())
            }
        }
    }

    @Test
    fun level0StopWriteTrigger() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                assertEquals(36, db.level0StopWriteTrigger())
            }
        }
    }

    @Test
    fun getName() {
        Options().setCreateIfMissing(true).use { options ->
            val dbPath = createTestFolder()
            openRocksDB(options, dbPath).use { db ->
                assertEquals(dbPath, db.getName())
            }
        }
    }

    @Test
    fun getEnv() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                assertEquals(db.getEnv(), getDefaultEnv())
            }
        }
    }

    @Test
    fun flushWal() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db -> db.flushWal(true) }
        }
    }

    @Test
    fun syncWal() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db -> db.syncWal() }
        }
    }

//    @Test
//    fun deleteFilesInRange() {
//        val KEY_SIZE = 20
//        val VALUE_SIZE = 1000
//        val FILE_SIZE = 64_000
//        val NUM_FILES = 10
//        val KEY_INTERVAL = 10_000
//
//        fun padKey(n: Int): ByteArray = n.toString().padStart(KEY_SIZE, '0').encodeToByteArray()
//
//        Options().apply {
//            setCreateIfMissing(true)
//            setCompressionType(CompressionType.NO_COMPRESSION)
//            setTargetFileSizeBase(FILE_SIZE.toLong())
//            setWriteBufferSize((FILE_SIZE / 2).toLong())
//            setDisableAutoCompactions(true)
//            setLevelCompactionDynamicLevelBytes(false)
//        }.use { opt ->
//            openRocksDB(opt, createTestFolder()).use { db ->
//                val records = FILE_SIZE / (KEY_SIZE + VALUE_SIZE)
//
//                // fill database with key/value pairs in interleaved fashion
//                val value = ByteArray(VALUE_SIZE)
//                var keyInit = 0
//                repeat(NUM_FILES) {
//                    var intKey = keyInit++
//                    repeat(records) {
//                        intKey += KEY_INTERVAL
//                        Random.nextBytes(value)
//                        db.put(padKey(intKey), value)
//                    }
//                }
//
//                // Flush all memtables to create L0 files
//                FlushOptions().setWaitForFlush(true).use { flushOptions ->
//                    db.flush(flushOptions)
//                }
//
//                // Compact to ensure files are organized into L1
//                db.compactRange()
//
//                // Ensure there are no L0 files left after compaction
//                assertEquals(0L, db.getLongProperty("rocksdb.num-files-at-level0"))
//
//                // Should be ~10 files at L1; accept ±2
//                var files = db.getLongProperty("rocksdb.num-files-at-level1").toInt()
//                assertTrue(files in 8..12)
//
//                // Delete roughly the lower 60% of the keyspace
//                val endKey = padKey(records * KEY_INTERVAL * 6 / 10)
//                // Our deleteFilesInRanges API expects pairs [from, to]; use empty begin to represent the minimal key
//                db.deleteFilesInRanges(listOf(byteArrayOf(), endKey), includeEnd = false)
//
//                files = db.getLongProperty("rocksdb.num-files-at-level1").toInt()
//                // Expect ~5 files remain; accept ±2. The exact behavior is covered by native tests; here we assert JNI did work.
//                assertTrue(files in 3..7)
//            }
//        }
//    }

    @Test
    fun getColumnFamilyMetaData() {
        DBOptions().apply {
            setCreateIfMissing(true)
        }.use { options ->
            val cfDescs = listOf(
                ColumnFamilyDescriptor(defaultColumnFamily)
            )
            val cfHandles = mutableListOf<ColumnFamilyHandle>()
            openRocksDB(options, "${createTestFolder()}columnFamilies4", cfDescs, cfHandles).use { db ->
                db.put(cfHandles[0], "key1".encodeToByteArray(), "value1".encodeToByteArray())
                try {
                    val cfMetadata = db.getColumnFamilyMetaData(cfHandles[0])
                    assertNotNull(cfMetadata)
                    assertContentEquals(cfMetadata.name(), defaultColumnFamily)
                    assertEquals(7, cfMetadata.levels().size)
                } finally {
                    for (cfHandle in cfHandles) {
                        cfHandle.close()
                    }
                }
            }
        }
    }

    @Test
    fun verifyChecksum() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                db.verifyChecksum()
            }
        }
    }

    @Test
    fun promoteL0() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                db.promoteL0(2)
            }
        }
    }

    private fun sliceSegment(key: String): Segment {
        val rawKey = ByteArray(key.length + 4)
        val keyBytes = key.encodeToByteArray()
        keyBytes.copyInto(rawKey, 2, 0, keyBytes.size)
        return Segment(rawKey, 2, key.length)
    }
}
