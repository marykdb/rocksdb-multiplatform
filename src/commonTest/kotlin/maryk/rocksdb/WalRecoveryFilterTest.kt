package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WalRecoveryFilterTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun replaysSkipsReplacesAndStopsInLogOrder() {
        val path = createTestDBFolder("wal-recovery-filter")
        val keys = (1..5).map { byteArrayOf(0, it.toByte()) }
        val value = byteArrayOf(1, 0, 2)
        val replacementValue = byteArrayOf(0, 8, 0)
        writeWal(path, keys, value)

        val visited = mutableListOf<Int>()
        var mapsReceived = false
        var escapedReplacement: WalRecoveryBatch? = null
        createWalRecoveryFilter(onColumnFamilies = { logNumbers, familyIds ->
            mapsReceived = familyIds["default"] == 0 && 0 in logNumbers
        }) { record, replacement ->
            check(record.logNumber > 0 && record.logFileName.endsWith(".log"))
            val recordId = readWalKeyId(record)
            visited += recordId
            when (recordId) {
                1 -> WalRecoveryAction.CONTINUE
                2 -> WalRecoveryAction.SKIP
                3 -> {
                    escapedReplacement = replacement
                    replacement.put(keys[2], replacementValue)
                    WalRecoveryAction.REPLACE
                }
                4 -> WalRecoveryAction.STOP
                else -> error("Recovery visited a record after STOP")
            }
        }.use { filter ->
            Options().use { options ->
                assertSame(options, options.setWalRecoveryFilter(filter))
                openRocksDB(options, path).use { db ->
                    assertContentEquals(value, db[keys[0]])
                    assertNull(db[keys[1]])
                    assertContentEquals(replacementValue, db[keys[2]])
                    assertNull(db[keys[3]])
                    assertNull(db[keys[4]])
                }
            }
        }

        assertTrue(mapsReceived)
        assertEquals(listOf(1, 2, 3, 4), visited)
        assertFailsWith<IllegalStateException> {
            assertNotNull(escapedReplacement).put(keys[0], value)
        }
    }

    @Test
    fun callbackExceptionFailsRecoveryUnderAbsoluteConsistency() {
        val path = createTestDBFolder("wal-recovery-filter-error")
        writeWal(path, listOf(byteArrayOf(0, 1)), byteArrayOf(2))
        createWalRecoveryFilter { _, _ -> error("callback failed on purpose") }.use { filter ->
            DBOptions().setWalRecoveryMode(WALRecoveryMode.AbsoluteConsistency).use { options ->
                assertSame(options, options.setWalRecoveryFilter(filter))
                ColumnFamilyOptions().use { defaultOptions ->
                    val descriptors = listOf(ColumnFamilyDescriptor(defaultColumnFamily, defaultOptions))
                    val handles = mutableListOf<ColumnFamilyHandle>()
                    try {
                        assertFailsWith<RocksDBException> {
                            openRocksDB(options, path, descriptors, handles).use { }
                        }
                    } finally {
                        handles.forEach { it.close() }
                    }
                }
            }
        }
        Options().use { options ->
            openRocksDB(options, path).use { db ->
                assertContentEquals(byteArrayOf(2), db[byteArrayOf(0, 1)])
            }
        }
    }

    @Test
    fun unsupportedColumnFamilyNameCannotReachRecoveryCallbacks() {
        val path = createTestDBFolder("wal-recovery-binary-family-name")
        val key = byteArrayOf(1)
        ColumnFamilyOptions().use { cf ->
            val descriptors = listOf(
                ColumnFamilyDescriptor(defaultColumnFamily, cf),
                ColumnFamilyDescriptor("family".encodeToByteArray(), cf),
                ColumnFamilyDescriptor("family\u0000other".encodeToByteArray(), cf),
            )
            DBOptions().setCreateIfMissing(true).setCreateMissingColumnFamilies(true)
                .setAvoidFlushDuringShutdown(true).use { options ->
                    val handles = mutableListOf<ColumnFamilyHandle>()
                    openRocksDB(options, path, descriptors, handles).use { db ->
                        db.put(handles[1], key, byteArrayOf(2))
                        db.put(handles[2], key, byteArrayOf(3))
                        db.flushWal(true)
                    }
                }

            var callbackInvoked = false
            createWalRecoveryFilter(onColumnFamilies = { _, _ -> callbackInvoked = true }) { _, _ ->
                callbackInvoked = true
                WalRecoveryAction.CONTINUE
            }.use { filter ->
                DBOptions().setWalRecoveryMode(WALRecoveryMode.AbsoluteConsistency)
                    .setWalRecoveryFilter(filter).use { options ->
                        assertFailsWith<IllegalArgumentException> {
                            openRocksDB(options, path, descriptors, mutableListOf()).use { }
                        }
                    }
            }
            assertFalse(callbackInvoked)

            DBOptions().use { options ->
                val handles = mutableListOf<ColumnFamilyHandle>()
                openRocksDB(options, path, descriptors, handles).use { db ->
                    assertContentEquals(byteArrayOf(2), db.get(handles[1], key))
                    assertContentEquals(byteArrayOf(3), db.get(handles[2], key))
                }
            }
        }
    }

    @Test
    fun optionCompositionCannotHideAClosedRecoveryFilter() {
        createWalRecoveryFilter { _, _ -> WalRecoveryAction.CONTINUE }.use { filter ->
            DBOptions().setCreateIfMissing(true).setWalRecoveryFilter(filter).use { options ->
                ColumnFamilyOptions().use { columnFamily ->
                    options.withCombinedOptions(columnFamily) { combined ->
                        combined.withOptionComponents { dbPart, cfPart ->
                            filter.close()
                            assertFailsWith<IllegalStateException> {
                                openRocksDB(combined, createTestDBFolder("wal-closed-filter-combined")).use { }
                            }
                            assertFailsWith<IllegalStateException> {
                                openRocksDB(
                                    dbPart, createTestDBFolder("wal-closed-filter-split"),
                                    listOf(ColumnFamilyDescriptor(defaultColumnFamily, cfPart)), mutableListOf(),
                                ).use { }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun writeWal(path: String, keys: List<ByteArray>, value: ByteArray) {
        Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true).use { options ->
            openRocksDB(options, path).use { db ->
                keys.forEach { db.put(it, value) }
                db.flushWal(true)
            }
        }
    }

    private fun readWalKeyId(record: WalRecoveryRecord): Int {
        var recordId: Int? = null
        writeBatchFromData(record.data).use { batch ->
            batch.iterate(object : WriteBatchHandler() {
                override fun put(key: ByteArray, value: ByteArray) {
                    recordId = key[1].toInt()
                }
            })
        }
        return checkNotNull(recordId)
    }
}
