package maryk.rocksdb

import maryk.rocksdb.util.ReverseBytewiseComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertEquals

class WriteBatchWithIndexNativeTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun standaloneIndexKeepsItsColumnFamilyComparatorAfterDatabaseClose() {
        val path = createTestDBFolder("WriteBatchWithIndexNativeTest_index_comparator")
        val comparator = ReverseBytewiseComparator(null)
        WriteBatchWithIndex().use { batch ->
            val savedIterator = openRocksDB(path).use { db ->
                ColumnFamilyOptions().setComparator(comparator).use { familyOptions ->
                    val descriptor = ColumnFamilyDescriptor("reverse".encodeToByteArray(), familyOptions)
                    db.createColumnFamily(descriptor).use { family ->
                        batch.put(family, "a".encodeToByteArray(), byteArrayOf(1))
                        batch.put(family, "c".encodeToByteArray(), byteArrayOf(3))
                        batch.newIterator(family)
                    }
                }
            }

            savedIterator.use { iterator ->
                iterator.seek("b".encodeToByteArray())
                iterator.entry().use { entry ->
                    assertEquals("a", entry.getKey().toString())
                }
            }
        }
    }

    @Test
    fun indexedBatchRetainsTheDefaultComparatorFromAnOptimisticBaseView() {
        val path = createTestDBFolder("WriteBatchWithIndexNativeTest_base_comparator")
        WriteBatchWithIndex().use { batch ->
            Options().setCreateIfMissing(true).setComparator(ReverseBytewiseComparator(null)).use { options ->
                openOptimisticTransactionDB(options, path).use { db ->
                    db.getBaseDB().use { base ->
                        base.getDefaultColumnFamily().use { family ->
                            batch.put(family, "a".encodeToByteArray(), byteArrayOf(1))
                            batch.put(family, "c".encodeToByteArray(), byteArrayOf(3))
                        }
                    }
                }
            }

            batch.newIterator().use { iterator ->
                iterator.seek("b".encodeToByteArray())
                iterator.entry().use { entry ->
                    assertEquals("a", entry.getKey().toString())
                }
            }
        }
    }

    @Test
    fun closingAnExplicitFamilyInvalidatesItsNestedMergedIterator() {
        val path = createTestDBFolder("WriteBatchWithIndexNativeTest_family_owner")
        val handles = mutableListOf<ColumnFamilyHandle>()
        DBOptions().setCreateIfMissing(true).use { dbOptions ->
            ColumnFamilyOptions().setMergeOperatorName("stringappend").use { familyOptions ->
                val descriptors = listOf(ColumnFamilyDescriptor(defaultColumnFamily, familyOptions))
                openRocksDB(dbOptions, path, descriptors, handles).use { db ->
                    handles.single().use { family ->
                        val key = "a".encodeToByteArray()
                        db.put(family, key, "base".encodeToByteArray())
                        WriteBatchWithIndex(true).use { inner ->
                            WriteBatchWithIndex(true).use { outer ->
                                inner.merge(family, key, "delta".encodeToByteArray())
                                val base = inner.newIteratorWithBase(family, db.newIterator(family))
                                outer.newIteratorWithBase(base).use { iterator ->
                                    iterator.seekToFirst()
                                    iterator.status()
                                    assertEquals("base,delta", iterator.value().decodeToString())
                                    family.close()
                                    assertFalse(iterator.isOwningHandle())
                                    assertFailsWith<IllegalStateException> { iterator.seekToFirst() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun nestedIteratorRetainsEveryBatchOwner() {
        for (variant in 0..3) {
            for (rollback in listOf(false, true)) {
                val dbPath = createTestDBFolder("WriteBatchWithIndexNativeTest_nested_${variant}_$rollback")
                Options().setCreateIfMissing(true).use { options ->
                    openRocksDB(options, dbPath).use { db ->
                        db.getDefaultColumnFamily().use { cf ->
                            ReadOptions().use { readOptions ->
                                WriteBatchWithIndex().use { inner ->
                                    WriteBatchWithIndex().use { outer ->
                                        inner.setSavePoint()
                                        inner.put("a".encodeToByteArray(), "inner".encodeToByteArray())
                                        outer.put("b".encodeToByteArray(), "outer".encodeToByteArray())
                                        val base = inner.newIteratorWithBase(db.newIterator())
                                        val combined = when (variant) {
                                            0 -> outer.newIteratorWithBase(base)
                                            1 -> outer.newIteratorWithBase(base, readOptions)
                                            2 -> outer.newIteratorWithBase(cf, base)
                                            else -> outer.newIteratorWithBase(cf, base, readOptions)
                                        }
                                        combined.use {
                                            it.seekToFirst()
                                            assertEquals("inner", it.value().decodeToString())
                                            it.next()
                                            assertEquals("outer", it.value().decodeToString())
                                            if (rollback) inner.rollbackToSavePoint() else inner.close()
                                            // Check the wrapper without dereferencing freed native state.
                                            assertFalse(it.isOwningHandle(), "Invalidating any contributing batch must invalidate the iterator")
                                            assertFailsWith<IllegalStateException> { it.seekToFirst() }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun deleteRangeReportsUpstreamUnsupportedOperation() {
        WriteBatchWithIndex().use { batch ->
            assertFailsWith<RocksDBException> {
                batch.deleteRange("a".encodeToByteArray(), "z".encodeToByteArray())
            }
        }
    }

    @Test
    fun iteratorWithBaseRejectsUseAfterRollbackToSavePoint() {
        val dbPath = createTestDBFolder("WriteBatchWithIndexNativeTest_iterator_rollback")
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { db ->
                WriteBatchWithIndex().use { batch ->
                    batch.setSavePoint()
                    batch.put("key".encodeToByteArray(), "value".encodeToByteArray())
                    val iterator = batch.newIteratorWithBase(db.newIterator())

                    batch.rollbackToSavePoint()

                    assertFailsWith<IllegalStateException> {
                        iterator.seekToFirst()
                    }
                }
            }
        }
    }

    @Test
    fun iteratorWithBaseRejectsUseAfterBatchClose() {
        val dbPath = createTestDBFolder("WriteBatchWithIndexNativeTest_iterator_close")
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { db ->
                val batch = WriteBatchWithIndex()
                batch.put("key".encodeToByteArray(), "value".encodeToByteArray())
                val iterator = batch.newIteratorWithBase(db.newIterator())

                batch.close()

                assertFailsWith<IllegalStateException> {
                    iterator.seekToFirst()
                }
            }
        }
    }

    @Test
    fun iteratorWithBaseRejectsUseAfterDbClose() {
        val dbPath = createTestDBFolder("WriteBatchWithIndexNativeTest_iterator_db_close")
        Options().setCreateIfMissing(true).use { options ->
            val db = openRocksDB(options, dbPath)
            WriteBatchWithIndex().use { batch ->
                batch.put("key".encodeToByteArray(), "value".encodeToByteArray())
                val iterator = batch.newIteratorWithBase(db.newIterator())

                db.close()

                assertFailsWith<IllegalStateException> {
                    iterator.seekToFirst()
                }
            }
        }
    }
}
