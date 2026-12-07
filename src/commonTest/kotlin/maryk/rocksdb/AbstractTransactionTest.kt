package maryk.rocksdb

import assertBufferEquals
import maryk.ByteBuffer
import maryk.allocateByteBuffer
import maryk.allocateDirectByteBuffer
import maryk.assertContainsExactly
import maryk.assertContentEquals
import maryk.createFolder
import maryk.deleteFolder
import maryk.flip
import maryk.rocksdb.util.createTestDBFolder
import kotlin.random.Random
import kotlin.test.*

val TXN_TEST_COLUMN_FAMILY: ByteArray = "txn_test_cf".encodeToByteArray()

/**
 * Base class of [TransactionTest] and [OptimisticTransactionTest]
 */
abstract class AbstractTransactionTest {
    protected lateinit var dbFolder: String

    protected abstract fun startDb(): DBContainer

    @Test
    fun namedFamilyReadsAndCompositeUntrackedDeletes() {
        val key = byteArrayOf(1, 0)
        val keyParts = arrayOf(byteArrayOf(1), byteArrayOf(), byteArrayOf(0))
        val defaultValue = byteArrayOf(7)
        val emptyValue = byteArrayOf()
        val missing = byteArrayOf(2)
        startDb().use { db ->
            val family = db.getTestColumnFamily()
            ReadOptions().use { read ->
                db.beginTransaction().use { transaction ->
                    transaction.put(key, defaultValue)
                    transaction.put(family, key, emptyValue)
                    assertContentEquals(emptyValue, transaction.get(read, family, key))
                    assertNull(transaction.get(read, family, missing))
                    assertEquals(emptyList(), transaction.multiGetAsList(read, family, emptyList()))
                    val results = transaction.multiGetAsList(read, family, listOf(missing, key, key))
                    assertEquals(3, results.size)
                    assertNull(results[0])
                    assertContentEquals(emptyValue, results[1])
                    assertContentEquals(emptyValue, results[2])
                    transaction.commit()
                }

                db.beginTransaction().use { transaction ->
                    transaction.deleteUntracked(family, keyParts)
                    assertNull(transaction.get(read, family, key))
                    assertContentEquals(defaultValue, transaction.get(read, key))
                    transaction.deleteUntracked(keyParts)
                    assertNull(transaction.get(read, key))
                    transaction.commit()
                }

                db.beginTransaction().use { transaction ->
                    assertNull(transaction.get(read, family, key))
                    assertNull(transaction.get(read, key))
                }
            }
        }
    }

    @Test
    fun transactionMultiGetRejectsFamiliesWithoutKeys() {
        startDb().use { db ->
            ReadOptions().use { readOptions ->
                db.beginTransaction().use { transaction ->
                    val families = listOf(db.getTestColumnFamily())
                    assertEquals(emptyList(), transaction.multiGetAsList(readOptions, emptyList(), emptyList()))
                    assertEquals(emptyList(), transaction.multiGetForUpdateAsList(readOptions, emptyList(), emptyList()))
                    assertFailsWith<IllegalArgumentException> {
                        transaction.multiGetAsList(readOptions, families, emptyList())
                    }
                    assertFailsWith<IllegalArgumentException> {
                        transaction.multiGetForUpdateAsList(readOptions, families, emptyList())
                    }
                }
            }
        }
    }

    @Test
    fun transactionMultiGetPreservesOrderAndMissingValues() {
        val key = byteArrayOf(1, 0)
        val missing = byteArrayOf(2)
        val keys = listOf(missing, key)
        val value = byteArrayOf(0, 3)
        startDb().use { db ->
            ReadOptions().use { readOptions ->
                db.beginTransaction().use { txn ->
                    val cf = db.getTestColumnFamily()
                    val families = listOf(cf, cf)
                    txn.put(key, byteArrayOf())
                    txn.put(cf, key, value)

                    val defaultValues = listOf(
                        txn.multiGetAsList(readOptions, keys),
                        txn.multiGetForUpdateAsList(readOptions, keys),
                    )
                    val cfValues = listOf(
                        txn.multiGetAsList(readOptions, families, keys),
                        txn.multiGetForUpdateAsList(readOptions, families, keys),
                    )
                    defaultValues.forEach { values ->
                        assertEquals(2, values.size)
                        assertNull(values[0])
                        assertContentEquals(byteArrayOf(), values[1])
                    }
                    cfValues.forEach { values ->
                        assertEquals(2, values.size)
                        assertNull(values[0])
                        assertContentEquals(value, values[1])
                    }
                    assertTrue(txn.multiGetAsList(readOptions, emptyList()).isEmpty())
                    assertFailsWith<IllegalArgumentException> { txn.multiGetAsList(readOptions, emptyList(), keys) }
                    assertFailsWith<IllegalArgumentException> { txn.multiGetForUpdateAsList(readOptions, emptyList(), keys) }
                }
            }
        }
    }

    @BeforeTest
    fun setUp() {
        dbFolder = createTestDBFolder("RocksDBTest")
        createFolder(dbFolder)
    }

    @AfterTest
    fun tearDown() {
        deleteFolder(dbFolder)
    }

    @Test
    fun setSnapshot() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.setSnapshot()
            }
        }
    }

    @Test
    fun setSnapshotOnNextOperation() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.setSnapshotOnNextOperation()
                txn.put("key1".encodeToByteArray(), "value1".encodeToByteArray())
            }
        }
    }

    @Test
    fun setSnapshotOnNextOperation_transactionNotifier() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                TestTransactionNotifier().use { notifier ->
                    txn.setSnapshotOnNextOperation(notifier)
                    txn.put("key1".encodeToByteArray(), "value1".encodeToByteArray())

                    txn.setSnapshotOnNextOperation(notifier)
                    txn.put("key2".encodeToByteArray(), "value2".encodeToByteArray())

                    assertEquals(2, notifier.getCreatedSnapshots().size)
                }
            }
        }
    }

    @Test
    fun getSnapshot() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.setSnapshot()
                val snapshot = txn.getSnapshot()
                assertNotNull(snapshot)
            }
        }
    }

    @Test
    fun getSnapshot_null() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                val snapshot = txn.getSnapshot()
                assertNull(snapshot)
            }
        }
    }

    @Test
    fun clearSnapshot() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.setSnapshot()
                txn.clearSnapshot()
            }
        }
    }

    @Test
    fun clearSnapshot_none() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.clearSnapshot()
            }
        }
    }

    @Test
    fun commit() {
        val k1 = "rollback-key1".encodeToByteArray()
        val v1 = "rollback-value1".encodeToByteArray()
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)
                txn.commit()
            }

            dbContainer.beginTransaction().use { txn2 ->
                val readOptions = ReadOptions()
                assertContentEquals(v1, txn2.get(readOptions, k1))
            }
        }
    }

    @Test
    fun rollback() {
        val k1 = "rollback-key1".encodeToByteArray()
        val v1 = "rollback-value1".encodeToByteArray()
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)
                txn.rollback()
            }

            dbContainer.beginTransaction().use { txn2 ->
                val readOptions = ReadOptions()
                assertNull(txn2.get(readOptions, k1))
            }
        }
    }

    @Test
    fun savePoint() {
        val k1 = "savePoint-key1".encodeToByteArray()
        val v1 = "savePoint-value1".encodeToByteArray()
        val k2 = "savePoint-key2".encodeToByteArray()
        val v2 = "savePoint-value2".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)

                assertContentEquals(v1, txn.get(readOptions, k1))

                txn.setSavePoint()

                txn.put(k2, v2)

                assertContentEquals(v1, txn.get(readOptions, k1))
                assertContentEquals(v2, txn.get(readOptions, k2))

                txn.rollbackToSavePoint()

                assertContentEquals(v1, txn.get(readOptions, k1))
                assertNull(txn.get(readOptions, k2))

                txn.commit()
            }

            dbContainer.beginTransaction().use { txn2 ->
                assertContentEquals(v1, txn2.get(readOptions, k1))
                assertNull(txn2.get(readOptions, k2))
            }
        }
    }

    @Test
    fun singleDeleteDefaultColumnFamily() {
        val key = "single-delete-key".encodeToByteArray()
        val value = "single-delete-value".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.put(key, value)
                txn.commit()
            }

            dbContainer.beginTransaction().use { txn ->
                txn.singleDelete(key)
                txn.commit()
            }

            ReadOptions().use { readOptions ->
                dbContainer.beginTransaction().use { txn ->
                    assertNull(txn.get(readOptions, key))
                }
            }
        }
    }

    @Test
    fun singleDeleteColumnFamilyWithKeyParts() {
        val key = "single-delete-cf-key".encodeToByteArray()
        val value = "single-delete-cf-value".encodeToByteArray()

        startDb().use { dbContainer ->
            val testCf = dbContainer.getTestColumnFamily()
            ReadOptions().use { readOptions ->
                dbContainer.beginTransaction().use { txn ->
                    txn.put(testCf, key, value)
                    txn.commit()
                }

                dbContainer.beginTransaction().use { txn ->
                    txn.getForUpdate(readOptions, testCf, key, true)
                    txn.singleDelete(
                        testCf,
                        arrayOf("single-delete-".encodeToByteArray(), "cf-key".encodeToByteArray()),
                        false
                    )
                    txn.commit()
                }

                dbContainer.beginTransaction().use { txn ->
                    assertNull(txn.get(readOptions, testCf, key))
                }
            }
        }
    }

    @Test
    fun getPut_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                assertNull(txn.get(readOptions, testCf, k1))

                txn.put(testCf, k1, v1)

                assertContentEquals(v1, txn.get(readOptions, testCf, k1))
            }
        }
    }

    @Test
    fun getPut() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                assertNull(txn.get(readOptions, k1))
                txn.put(k1, v1)
                assertContentEquals(v1, txn.get(readOptions, k1))
            }
        }
    }

    @Test
    fun getPutTargetBuffer_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                val target = "overwrite1".encodeToByteArray()
                val status = txn.get(readOptions, testCf, k1, target)
                assertEquals(StatusCode.NotFound, status.getStatus().getCode())
                assertEquals(0, status.getRequiredSize())

                txn.put(testCf, k1, v1)
                val statusOk = txn.get(readOptions, testCf, k1, target)
                assertEquals(StatusCode.Ok, statusOk.getStatus().getCode())
                assertEquals(v1.size, statusOk.getRequiredSize())
                assertContentEquals("value1ite1".encodeToByteArray(), target)
            }
        }
    }

    @Test
    fun getPutTargetBuffer() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val target = "overwrite1".encodeToByteArray()
                var status = txn.get(readOptions, k1, target)
                assertEquals(StatusCode.NotFound, status.getStatus().getCode())
                assertEquals(0, status.getRequiredSize())

                txn.put(k1, v1)
                status = txn.get(readOptions, k1, target)
                assertEquals(StatusCode.Ok, status.getStatus().getCode())
                assertEquals(v1.size, status.getRequiredSize())
                assertContentEquals("value1ite1".encodeToByteArray(), target)
            }
        }
    }

    @Test
    fun transactionReadsCanWriteIntoTheKeyBuffer() {
        val key = "key1".encodeToByteArray()
        val value = "value1".encodeToByteArray()
        startDb().use { dbContainer ->
            ReadOptions().use { reads ->
                dbContainer.beginTransaction().use { txn ->
                    txn.put(key, value)
                    for (allocate in listOf(::allocateByteBuffer, ::allocateDirectByteBuffer)) {
                        for (forUpdate in listOf(false, true)) {
                            allocate(key.size) { buffer ->
                                buffer.put(key)
                                buffer.flip()
                                val status = if (forUpdate) {
                                    txn.getForUpdate(reads, buffer, buffer, true)
                                } else {
                                    txn.get(reads, buffer, buffer)
                                }
                                assertEquals(StatusCode.Ok, status.getStatus().getCode())
                                assertEquals(value.size, status.getRequiredSize())
                                assertEquals(key.size, buffer.position())
                                assertContentEquals(value.copyOf(key.size), ByteArray(key.size) { buffer[it] })
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun multiGetPutAsList_cf() {
        val keys = listOf("key1".encodeToByteArray(), "key2".encodeToByteArray())
        val values = listOf("value1".encodeToByteArray(), "value2".encodeToByteArray())

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                val cfList = listOf(testCf, testCf)

                assertContentEquals(listOf<ByteArray?>(null, null), txn.multiGetAsList(readOptions, cfList, keys))

                txn.put(testCf, keys[0], values[0])
                txn.put(testCf, keys[1], values[1])

                assertContainsExactly(values, txn.multiGetAsList(readOptions, cfList, keys))
            }
        }
    }

    @Test
    fun multiGetPutAsList() {
        val keys = listOf("key1".encodeToByteArray(), "key2".encodeToByteArray())
        val values = listOf("value1".encodeToByteArray(), "value2".encodeToByteArray())

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                assertContentEquals(listOf<ByteArray?>(null, null), txn.multiGetAsList(readOptions, keys))

                txn.put(keys[0], values[0])
                txn.put(keys[1], values[1])

                assertContainsExactly(values, txn.multiGetAsList(readOptions, keys))
            }
        }
    }

    @Test
    fun multiGetAsListSupportsEmptyValue() {
        val emptyValueKey = "empty-value".encodeToByteArray()
        val missingKey = "missing".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                txn.put(emptyValueKey, ByteArray(0))
                txn.put(testCf, emptyValueKey, ByteArray(0))

                val defaultResult = txn.multiGetAsList(readOptions, listOf(emptyValueKey, missingKey))
                assertEquals(2, defaultResult.size)
                assertContentEquals(ByteArray(0), defaultResult[0])
                assertEquals(null, defaultResult[1])

                val cfResult = txn.multiGetAsList(readOptions, listOf(testCf, testCf), listOf(emptyValueKey, missingKey))
                assertEquals(2, cfResult.size)
                assertContentEquals(ByteArray(0), cfResult[0])
                assertEquals(null, cfResult[1])
            }
        }
    }

    @Test
    fun getSupportsEmptyValue() {
        val key = "empty-value".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                txn.put(key, ByteArray(0))

                assertContentEquals(ByteArray(0), txn.get(readOptions, key))

                val target = ByteArray(4) { 7 }
                val status = txn.get(readOptions, key, target)
                assertEquals(StatusCode.Ok, status.getStatus().getCode())
                assertEquals(0, status.getRequiredSize())
                assertContentEquals(ByteArray(4) { 7 }, target)
            }
        }
    }

    @Test
    fun getForUpdateSupportsEmptyValue() {
        val key = "empty-value".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                txn.put(key, ByteArray(0))

                assertContentEquals(ByteArray(0), txn.getForUpdate(readOptions, key, true))

                val target = ByteArray(4) { 7 }
                val status = txn.getForUpdate(readOptions, key, target, true)
                assertEquals(StatusCode.Ok, status.getStatus().getCode())
                assertEquals(0, status.getRequiredSize())
                assertContentEquals(ByteArray(4) { 7 }, target)
            }
        }
    }

    @Test
    fun getForUpdate_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                assertNull(txn.getForUpdate(readOptions, testCf, k1, true))
                txn.put(testCf, k1, v1)
                assertContentEquals(v1, txn.getForUpdate(readOptions, testCf, k1, true))
            }
        }
    }

    @Test
    fun getForUpdate() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                assertNull(txn.getForUpdate(readOptions, k1, true))
                txn.put(k1, v1)
                assertContentEquals(v1, txn.getForUpdate(readOptions, k1, true))
            }
        }
    }

    @Test
    fun getForUpdateByteArray_cf_doValidate() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                val vNonExistent = ByteArray(1)
                val sNonExistent = txn.getForUpdate(readOptions, testCf, k1, vNonExistent, true, true)
                assertEquals(StatusCode.NotFound, sNonExistent.getStatus().getCode())

                txn.put(testCf, k1, v1)

                val vPartial = ByteArray(4)
                val sPartial = txn.getForUpdate(readOptions, testCf, k1, vPartial, true, true)
                assertEquals(StatusCode.Ok, sPartial.getStatus().getCode())
                assertEquals(v1.size, sPartial.getRequiredSize())
                assertContentEquals(v1.copyOfRange(0, vPartial.size), vPartial)

                val vTotal = ByteArray(sPartial.getRequiredSize())
                val sTotal = txn.getForUpdate(readOptions, testCf, k1, vTotal, true, true)
                assertEquals(StatusCode.Ok, sTotal.getStatus().getCode())
                assertEquals(v1.size, sTotal.getRequiredSize())
                assertContentEquals(v1, vTotal)
            }
        }
    }

    @Test
    fun getForUpdateByteArray_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                val vNonExistent = ByteArray(1)
                val sNonExistent = txn.getForUpdate(readOptions, testCf, k1, vNonExistent, true)
                assertEquals(StatusCode.NotFound, sNonExistent.getStatus().getCode())

                txn.put(testCf, k1, v1)

                val vPartial = ByteArray(4)
                val sPartial = txn.getForUpdate(readOptions, testCf, k1, vPartial, true)
                assertEquals(StatusCode.Ok, sPartial.getStatus().getCode())
                assertEquals(v1.size, sPartial.getRequiredSize())
                assertContentEquals(v1.copyOfRange(0, vPartial.size), vPartial)

                val vTotal = ByteArray(sPartial.getRequiredSize())
                val sTotal = txn.getForUpdate(readOptions, testCf, k1, vTotal, true)
                assertEquals(StatusCode.Ok, sTotal.getStatus().getCode())
                assertEquals(v1.size, sTotal.getRequiredSize())
                assertContentEquals(v1, vTotal)
            }
        }
    }

    @Test
    fun getForUpdateByteBuffer() {
        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                allocateDirectByteBuffer(20) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()
                    allocateDirectByteBuffer(20) { v1Read1 ->
                        val getStatus1 = txn.getForUpdate(readOptions, k1, v1Read1, true)
                        assertEquals(StatusCode.NotFound, getStatus1.getStatus().getCode())

                        allocateDirectByteBuffer(20) { v1 ->
                            v1.put("value1".encodeToByteArray())
                            v1.flip()
                            txn.put(k1, v1)
                        }

                        allocateDirectByteBuffer(20) { v1Read2 ->
                            val getStatus2 = txn.getForUpdate(readOptions, k1, v1Read2, true)
                            assertEquals(StatusCode.Ok, getStatus2.getStatus().getCode())
                            assertEquals("value1".length, getStatus2.getRequiredSize())

                            allocateDirectByteBuffer(20) { expectedBuffer ->
                                expectedBuffer.put("value1".encodeToByteArray())
                                assertBufferEquals(v1Read2, expectedBuffer)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun getByteBufferReturnsRequiredSizeForSmallDestination() {
        startDb().use { dbContainer ->
            val readOptions = ReadOptions()
            val keyBytes = "key1".encodeToByteArray()
            val valueBytes = "value1".encodeToByteArray()

            dbContainer.beginTransaction().use { txn ->
                txn.put(keyBytes, valueBytes)

                allocateDirectByteBuffer(20) { key ->
                    key.put(keyBytes)
                    key.flip()

                    allocateDirectByteBuffer(3) { value ->
                        val status = txn.get(readOptions, key, value)

                        assertEquals(StatusCode.Ok, status.getStatus().getCode())
                        assertEquals(valueBytes.size, status.getRequiredSize())

                        allocateDirectByteBuffer(3) { expected ->
                            expected.put(valueBytes.copyOfRange(0, 3))
                            assertBufferEquals(expected, value)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun getForUpdateDirectByteBuffer_cf() {
        getForUpdateByteBuffer_cf(::allocateDirectByteBuffer)
    }

    @Test
    fun getForUpdateIndirectByteBuffer_cf() {
        getForUpdateByteBuffer_cf(::allocateByteBuffer)
    }

    private fun getForUpdateByteBuffer_cf(allocateBuffer: (Int, (ByteBuffer) -> Unit) -> Unit) {
        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()

                allocateBuffer(20) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()

                    allocateBuffer(20) { v1Read1 ->
                        val getStatus1 = txn.getForUpdate(readOptions, testCf, k1, v1Read1, true)
                        assertEquals(StatusCode.NotFound, getStatus1.getStatus().getCode())

                        allocateBuffer(20) { v1 ->
                            v1.put("value1".encodeToByteArray())
                            v1.flip()

                            txn.put(testCf, k1, v1)

                            k1.flip()
                            v1.flip()

                            allocateBuffer(20) { k2 ->
                                k2.put("key2".encodeToByteArray())
                                k2.flip()
                                allocateBuffer(20) { v2 ->
                                    v2.put("value2".encodeToByteArray())
                                    v2.flip()

                                    txn.put(testCf, k2, v2)

                                    k2.flip()
                                    v2.flip()
                                }
                            }

                            allocateBuffer(20) { v1Read2 ->
                                val getStatus2 = txn.getForUpdate(readOptions, testCf, k1, v1Read2, true)
                                assertEquals(StatusCode.NotFound, getStatus2.getStatus().getCode())
                            }

                            txn.put(testCf, k1, v1)

                            v1.flip()
                        }

                        allocateBuffer(20) { v1Read3 ->
                            val getStatus3 = txn.getForUpdate(readOptions, testCf, k1, v1Read3, true)
                            assertEquals(StatusCode.Ok, getStatus3.getStatus().getCode())
                            assertEquals("value1".length, getStatus3.getRequiredSize())

                            allocateBuffer(20) { expectedBuffer ->
                                expectedBuffer.put("value1".encodeToByteArray())
                                assertBufferEquals(v1Read3, expectedBuffer)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun multiGetForUpdateAsList_cf() {
        val keys = listOf("key1".encodeToByteArray(), "key2".encodeToByteArray())
        val values = listOf("value1".encodeToByteArray(), "value2".encodeToByteArray())

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                val cfList = listOf(testCf, testCf)

                assertContentEquals(listOf<ByteArray?>(null, null), txn.multiGetForUpdateAsList(readOptions, cfList, keys))

                txn.put(testCf, keys[0], values[0])
                txn.put(testCf, keys[1], values[1])

                val result = txn.multiGetForUpdateAsList(readOptions, cfList, keys)
                assertEquals(values.size, result.size)
                for (i in values.indices) {
                    assertContentEquals(values[i], result[i])
                }
            }
        }
    }

    @Test
    fun multiGetForUpdateAsList() {
        val keys = listOf("key1".encodeToByteArray(), "key2".encodeToByteArray())
        val values = listOf("value1".encodeToByteArray(), "value2".encodeToByteArray())

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val nulls = listOf<ByteArray?>(null, null)
                assertContentEquals(nulls, txn.multiGetForUpdateAsList(readOptions, keys))

                txn.put(keys[0], values[0])
                txn.put(keys[1], values[1])

                val result = txn.multiGetForUpdateAsList(readOptions, keys)
                assertEquals(values.size, result.size)
                for (i in values.indices) {
                    assertContentEquals(values[i], result[i])
                }
            }
        }
    }

    @Test
    fun multiGetForUpdateAsListSupportsEmptyValue() {
        val emptyValueKey = "empty-value".encodeToByteArray()
        val missingKey = "missing".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                txn.put(emptyValueKey, ByteArray(0))
                txn.put(testCf, emptyValueKey, ByteArray(0))

                val defaultResult = txn.multiGetForUpdateAsList(readOptions, listOf(emptyValueKey, missingKey))
                assertEquals(2, defaultResult.size)
                assertContentEquals(ByteArray(0), defaultResult[0])
                assertEquals(null, defaultResult[1])

                val cfResult = txn.multiGetForUpdateAsList(readOptions, listOf(testCf, testCf), listOf(emptyValueKey, missingKey))
                assertEquals(2, cfResult.size)
                assertContentEquals(ByteArray(0), cfResult[0])
                assertEquals(null, cfResult[1])
            }
        }
    }

    @Test
    fun getIterator() {
        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val k1 = "key1".encodeToByteArray()
                val v1 = "value1".encodeToByteArray()

                txn.put(k1, v1)

                txn.getIterator(readOptions).use { iterator ->
                    iterator.seek(k1)
                    assertTrue(iterator.isValid())
                    assertContentEquals(k1, iterator.key())
                    assertContentEquals(v1, iterator.value())
                }

                txn.getIterator().use { iterator ->
                    iterator.seek(k1)
                    assertTrue(iterator.isValid())
                    assertContentEquals(k1, iterator.key())
                    assertContentEquals(v1, iterator.value())
                }
            }
        }
    }

    @Test
    fun getIterator_cf() {
        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                val k1 = "key1".encodeToByteArray()
                val v1 = "value1".encodeToByteArray()

                txn.put(testCf, k1, v1)

                txn.getIterator(readOptions, testCf).use { iterator ->
                    iterator.seek(k1)
                    assertTrue(iterator.isValid())
                    assertContentEquals(k1, iterator.key())
                    assertContentEquals(v1, iterator.value())
                }

                txn.getIterator(testCf).use { iterator ->
                    iterator.seek(k1)
                    assertTrue(iterator.isValid())
                    assertContentEquals(k1, iterator.key())
                    assertContentEquals(v1, iterator.value())
                }
            }
        }
    }

    @Test
    fun merge_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        val v2 = "value2".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                txn.put(testCf, k1, v1)
                txn.merge(testCf, k1, v2)
                assertContentEquals("value1**value2".encodeToByteArray(), txn.get(ReadOptions(), testCf, k1))
            }
        }
    }

    @Test
    fun merge() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        val v2 = "value2".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)
                txn.merge(k1, v2)
                assertContentEquals("value1++value2".encodeToByteArray(), txn.get(ReadOptions(), k1))
            }
        }
    }

    @Test
    fun mergeDirectByteBuffer() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                allocateDirectByteBuffer(100) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()

                    allocateDirectByteBuffer(100) { v1 ->
                        v1.put("value1".encodeToByteArray())
                        v1.flip()

                        txn.put(k1, v1)
                        k1.flip()
                        v1.flip()
                    }
                    allocateDirectByteBuffer(100) { v2 ->
                        v2.put("value2".encodeToByteArray())
                        v2.flip()
                        txn.merge(k1, v2)
                    }
                }

                assertContentEquals("value1++value2".encodeToByteArray(), txn.get(ReadOptions(), "key1".encodeToByteArray()))
            }
        }
    }

    @Test
    fun mergeIndirectByteBuffer() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                allocateByteBuffer(100) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()

                    allocateByteBuffer(100) { v1 ->
                        v1.put("value1".encodeToByteArray())
                        v1.flip()

                        txn.put(k1, v1)
                        k1.flip()
                        v1.flip()
                    }
                    allocateByteBuffer(100) { v2 ->
                        v2.put("value2".encodeToByteArray())
                        v2.flip()

                        txn.merge(k1, v2)
                    }
                }

                assertContentEquals("value1++value2".encodeToByteArray(), txn.get(ReadOptions(), "key1".encodeToByteArray()))
            }
        }
    }

    @Test
    fun defaultFamilyMergeCanReuseBufferPositions() {
        val key = "key".encodeToByteArray()
        val value = "value".encodeToByteArray()
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                for ((index, allocate) in listOf(::allocateByteBuffer, ::allocateDirectByteBuffer).withIndex()) {
                    val distinctKey = key + index.toByte()
                    allocate(distinctKey.size + 1) { keyBuffer ->
                        keyBuffer.put(byteArrayOf(0) + distinctKey)
                        keyBuffer.flip()
                        keyBuffer[ByteArray(1)]
                        allocate(value.size + 1) { valueBuffer ->
                            valueBuffer.put(byteArrayOf(0) + value)
                            valueBuffer.flip()
                            valueBuffer[ByteArray(1)]

                            repeat(2) { txn.merge(keyBuffer, valueBuffer) }
                            assertEquals(1, keyBuffer.position())
                            assertEquals(1, valueBuffer.position())
                        }
                    }
                    ReadOptions().use { options ->
                        assertContentEquals("value++value".encodeToByteArray(), txn.get(options, distinctKey))
                    }
                }
            }
        }
    }

    @Test
    fun mergeDirectByteBuffer_cf() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                allocateDirectByteBuffer(100) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()

                    allocateDirectByteBuffer(100) { v1 ->
                        v1.put("value1".encodeToByteArray())
                        v1.flip()
                        txn.put(testCf, k1, v1)
                        k1.flip()
                        v1.flip()
                    }
                    allocateDirectByteBuffer(100) { v2 ->
                        v2.put("value2".encodeToByteArray())
                        v2.flip()
                        txn.merge(testCf, k1, v2)
                    }
                }
                assertContentEquals("value1**value2".encodeToByteArray(), txn.get(ReadOptions(), testCf, "key1".encodeToByteArray()))
            }
        }
    }

    @Test
    fun mergeIndirectByteBuffer_cf() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                allocateByteBuffer(100) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()

                    allocateByteBuffer(100) { v1 ->
                        v1.put("value1".encodeToByteArray())
                        v1.flip()
                        txn.put(testCf, k1, v1)
                        k1.flip()
                        v1.flip()
                    }
                    allocateByteBuffer(100) { v2 ->
                        v2.put("value2".encodeToByteArray())
                        v2.flip()
                        txn.merge(testCf, k1, v2)
                    }
                }

                assertContentEquals("value1**value2".encodeToByteArray(), txn.get(ReadOptions(), testCf, "key1".encodeToByteArray()))
            }
        }
    }

    @Test
    fun delete_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                txn.put(testCf, k1, v1)
                assertContentEquals(v1, txn.get(readOptions, testCf, k1))

                txn.delete(testCf, k1)
                assertNull(txn.get(readOptions, testCf, k1))
            }
        }
    }

    @Test
    fun delete() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)
                assertContentEquals(v1, txn.get(readOptions, k1))

                txn.delete(k1)
                assertNull(txn.get(readOptions, k1))
            }
        }
    }

    @Test
    fun getPutUntracked_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                assertNull(txn.get(readOptions, testCf, k1))

                txn.putUntracked(testCf, k1, v1)

                assertContentEquals(v1, txn.get(readOptions, testCf, k1))
            }
        }
    }

    @Test
    fun getPutUntracked() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                assertNull(txn.get(readOptions, k1))
                txn.putUntracked(k1, v1)
                assertContentEquals(v1, txn.get(readOptions, k1))
            }
        }
    }

    @Test
    fun multiGetPutUntrackedAsList_cf() {
        val keys = listOf("key1".encodeToByteArray(), "key2".encodeToByteArray())
        val values = listOf("value1".encodeToByteArray(), "value2".encodeToByteArray())

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                val cfList = listOf(testCf, testCf)

                assertContentEquals(listOf<ByteArray?>(null, null), txn.multiGetAsList(readOptions, cfList, keys))
                txn.putUntracked(testCf, keys[0], values[0])
                txn.putUntracked(testCf, keys[1], values[1])
                assertContainsExactly(values, txn.multiGetAsList(readOptions, cfList, keys))
            }
        }
    }

    @Test
    fun multiGetPutAsListUntracked() {
        val keys = listOf("key1".encodeToByteArray(), "key2".encodeToByteArray())
        val values = listOf("value1".encodeToByteArray(), "value2".encodeToByteArray())

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                assertContentEquals(listOf<ByteArray?>(null, null), txn.multiGetAsList(readOptions, keys))
                txn.putUntracked(keys[0], values[0])
                txn.putUntracked(keys[1], values[1])
                assertContainsExactly(values, txn.multiGetAsList(readOptions, keys))
            }
        }
    }

    @Test
    fun mergeUntracked_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        val v2 = "value2".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                txn.mergeUntracked(testCf, k1, v1)
                txn.mergeUntracked(testCf, k1, v2)
                txn.commit()
            }

            dbContainer.beginTransaction().use { txn2 ->
                val testCf = dbContainer.getTestColumnFamily()
                assertContentEquals("value1**value2".encodeToByteArray(), txn2.get(ReadOptions(), testCf, k1))
            }
        }
    }

    @Test
    fun mergeUntracked() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        val v2 = "value2".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.mergeUntracked(k1, v1)
                txn.mergeUntracked(k1, v2)
                txn.commit()
            }

            dbContainer.beginTransaction().use { txn2 ->
                assertContentEquals("value1++value2".encodeToByteArray(), txn2.get(ReadOptions(), k1))
            }
        }
    }

    @Test
    fun mergeUntrackedByteBuffer() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                allocateDirectByteBuffer(100) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()

                    allocateDirectByteBuffer(100) { v1 ->
                        v1.put("value1".encodeToByteArray())
                        v1.flip()

                        txn.mergeUntracked(k1, v1)
                        k1.flip()
                        v1.flip()
                    }

                    allocateDirectByteBuffer(100) { v2 ->
                        v2.put("value2".encodeToByteArray())
                        v2.flip()

                        txn.mergeUntracked(k1, v2)
                    }
                }

                txn.commit()
            }

            dbContainer.beginTransaction().use { txn2 ->
                val result = txn2.get(ReadOptions(), "key1".encodeToByteArray())
                assertContentEquals("value1++value2".encodeToByteArray(), result)
            }
        }
    }

    @Test
    fun mergeUntrackedByteBuffer_cf() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                allocateDirectByteBuffer(100) { k1 ->
                    k1.put("key1".encodeToByteArray())
                    k1.flip()
                    allocateDirectByteBuffer(100) { v1 ->
                        v1.put("value1".encodeToByteArray())
                        v1.flip()

                        txn.mergeUntracked(testCf, k1, v1)
                        k1.flip()
                        v1.flip()
                    }

                    allocateDirectByteBuffer(100) { v2 ->
                        v2.put("value2".encodeToByteArray())
                        v2.flip()

                        txn.mergeUntracked(testCf, k1, v2)
                    }
                }

                txn.commit()
            }

            dbContainer.beginTransaction().use { txn2 ->
                val testCf = dbContainer.getTestColumnFamily()
                assertContentEquals("value1**value2".encodeToByteArray(), txn2.get(ReadOptions(), testCf, "key1".encodeToByteArray()))
            }
        }
    }

    @Test
    fun deleteUntracked_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                txn.put(testCf, k1, v1)
                assertContentEquals(v1, txn.get(readOptions, testCf, k1))

                txn.deleteUntracked(testCf, k1)
                assertNull(txn.get(readOptions, testCf, k1))
            }
        }
    }

    @Test
    fun deleteUntracked() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val readOptions = ReadOptions()

            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)
                assertContentEquals(v1, txn.get(readOptions, k1))

                txn.deleteUntracked(k1)
                assertNull(txn.get(readOptions, k1))
            }
        }
    }

    @Test
    fun putLogData() {
        val blob = "blobby".encodeToByteArray()
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.putLogData(blob)
            }
        }
    }

    @Test
    fun enabledDisableIndexing() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.disableIndexing()
                txn.enableIndexing()
                txn.disableIndexing()
                txn.enableIndexing()
            }
        }
    }

    @Test
    fun numKeys() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        val k2 = "key2".encodeToByteArray()
        val v2 = "value2".encodeToByteArray()
        val k3 = "key3".encodeToByteArray()
        val v3 = "value3".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                val testCf = dbContainer.getTestColumnFamily()
                txn.put(k1, v1)
                txn.put(testCf, k2, v2)
                txn.merge(k3, v3)
                txn.delete(testCf, k2)

                assertEquals(3, txn.getNumKeys())
                assertEquals(2, txn.getNumPuts())
                assertEquals(1, txn.getNumMerges())
                assertEquals(1, txn.getNumDeletes())
            }
        }
    }

//    @Test
//    fun elapsedTime() {
//        val preStartTxnTime = Clock.System.now().toEpochMilliseconds()
//        startDb().use { dbContainer ->
//            dbContainer.beginTransaction().use { txn ->
//                Thread.sleep(2)
//
//                val txnElapsedTime = txn.getElapsedTime()
//                assertTrue(txnElapsedTime < (Clock.System.now().toEpochMilliseconds() - preStartTxnTime))
//                assertTrue(txnElapsedTime > 0)
//            }
//        }
//    }

    @Test
    fun getWriteBatch() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)

                val writeBatch = txn.getWriteBatch()
                assertNotNull(writeBatch)
                assertFalse(writeBatch.isOwningHandle())
                assertEquals(1, writeBatch.count())
                writeBatch.close()
            }
        }
    }

    @Test
    fun setLockTimeout() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.setLockTimeout(1000)
            }
        }
    }

    @Test
    fun writeOptions() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            val writeOptions = WriteOptions().apply {
                setDisableWAL(true)
                setSync(true)
            }

            dbContainer.beginTransaction(writeOptions).use { txn ->
                txn.put(k1, v1)

                val txnWriteOptions = txn.getWriteOptions()
                assertNotNull(txnWriteOptions)
                assertNotSame(writeOptions, txnWriteOptions)
                assertTrue(txnWriteOptions.disableWAL())
                assertTrue(txnWriteOptions.sync())

                txnWriteOptions.setDisableWAL(true)
                txnWriteOptions.setSync(false)
                txn.setWriteOptions(txnWriteOptions)

                val updatedWriteOptions = txn.getWriteOptions()
                assertNotNull(updatedWriteOptions)
                assertNotSame(writeOptions, updatedWriteOptions)
                assertTrue(updatedWriteOptions.disableWAL())
                assertFalse(updatedWriteOptions.sync())
                txnWriteOptions.close()
                updatedWriteOptions.close()
            }
        }
    }

    @Test
    fun undoGetForUpdate_cf() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        startDb().use { dbContainer ->
            ReadOptions().use { readOptions ->
                dbContainer.beginTransaction().use { txn ->
                    val testCf = dbContainer.getTestColumnFamily()
                    assertNull(txn.getForUpdate(readOptions, testCf, k1, true))
                    txn.put(testCf, k1, v1)
                    assertContentEquals(v1, txn.getForUpdate(readOptions, testCf, k1, true))
                    txn.undoGetForUpdate(testCf, k1)
                }
            }
        }
    }

    @Test
    fun undoGetForUpdate() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        startDb().use { dbContainer ->
            ReadOptions().use { readOptions ->
                dbContainer.beginTransaction().use { txn ->
                    assertNull(txn.getForUpdate(readOptions, k1, true))
                    txn.put(k1, v1)
                    assertContentEquals(v1, txn.getForUpdate(readOptions, k1, true))
                    txn.undoGetForUpdate(k1)
                }
            }
        }
    }

    @Test
    fun rebuildFromWriteBatch() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()
        val k2 = "key2".encodeToByteArray()
        val v2 = "value2".encodeToByteArray()
        val k3 = "key3".encodeToByteArray()
        val v3 = "value3".encodeToByteArray()

        startDb().use { dbContainer ->
            ReadOptions().use { readOptions ->
                dbContainer.beginTransaction().use { txn ->
                    txn.put(k1, v1)

                    assertContentEquals(v1, txn.get(readOptions, k1))
                    assertEquals(1, txn.getNumKeys())

                    WriteBatch().use { writeBatch ->
                        writeBatch.put(k2, v2)
                        writeBatch.put(k3, v3)
                        txn.rebuildFromWriteBatch(writeBatch)

                        assertContentEquals(v1, txn.get(readOptions, k1))
                        assertContentEquals(v2, txn.get(readOptions, k2))
                        assertContentEquals(v3, txn.get(readOptions, k3))
                        assertEquals(3, txn.getNumKeys())
                    }
                }
            }
        }
    }

    @Test
    fun getCommitTimeWriteBatch() {
        val k1 = "key1".encodeToByteArray()
        val v1 = "value1".encodeToByteArray()

        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                txn.put(k1, v1)
                val writeBatch = txn.getCommitTimeWriteBatch()

                assertNotNull(writeBatch)
                assertEquals(0, writeBatch.count())
                writeBatch.close()
            }
        }
    }

    @Test
    fun logNumber() {
        startDb().use { dbContainer ->
            dbContainer.beginTransaction().use { txn ->
                assertEquals(0, txn.getLogNumber())
                val logNumber = Random.Default.nextLong(0, Int.MAX_VALUE.toLong())
                txn.setLogNumber(logNumber)
                assertEquals(logNumber, txn.getLogNumber())
            }
        }
    }
}

/**
 * Abstract container class to manage RocksDB resources.
 * Implements AutoCloseable for proper resource management.
 */
abstract class DBContainer(
    val writeOptions: WriteOptions,
    val columnFamilyHandles: List<ColumnFamilyHandle>,
    val columnFamilyOptions: ColumnFamilyOptions,
    val options: DBOptions,
) : AutoCloseable {

    /**
     * Begins a new transaction with default write options.
     *
     * @return A new Transaction instance.
     */
    abstract fun beginTransaction(): Transaction

    /**
     * Begins a new transaction with specified write options.
     *
     * @param writeOptions Write options to use for the transaction.
     * @return A new Transaction instance.
     */
    abstract fun beginTransaction(writeOptions: WriteOptions): Transaction

    /**
     * Retrieves the test column family handle.
     *
     * @return The second column family handle in the list.
     */
    fun getTestColumnFamily(): ColumnFamilyHandle {
        return columnFamilyHandles[1]
    }

    /**
     * Closes all resources managed by the DBContainer.
     * Must be implemented by subclasses to ensure all handles and options are properly closed.
     */
    override abstract fun close()
}

private class TestTransactionNotifier : AbstractTransactionNotifier() {
    private val createdSnapshots = mutableListOf<Snapshot>()

    override fun snapshotCreated(newSnapshot: Snapshot) {
        createdSnapshots.add(newSnapshot)
    }

    fun getCreatedSnapshots(): List<Snapshot> = createdSnapshots
}
