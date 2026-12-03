package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EffectiveOptionsJvmTest {
    init { loadRocksDBLibrary() }

    @Test
    fun optimisticDatabaseAcceptsColumnFamiliesFromItsBorrowedBaseHandle() {
        val path = createTestDBFolder("effective-options-optimistic-base")
        val otherPath = createTestDBFolder("effective-options-other-optimistic-base")
        Options().setCreateIfMissing(true).use { options ->
            openOptimisticTransactionDB(options, path).use { db ->
                openOptimisticTransactionDB(options, otherPath).use { otherDb ->
                    db.getBaseDB().use { base ->
                        ColumnFamilyOptions().setWriteBufferSize(123456).use { familyOptions ->
                            val descriptor = ColumnFamilyDescriptor(byteArrayOf(23), familyOptions)
                            val family = base.createColumnFamily(descriptor)
                            family.use {
                                assertEquals("123456", db.effectiveColumnFamilyOptions(family)["write_buffer_size"])
                                assertFailsWith<IllegalArgumentException> { otherDb.effectiveColumnFamilyOptions(family) }
                            }
                            assertFailsWith<IllegalStateException> { db.effectiveColumnFamilyOptions(family) }
                        }
                    }
                }
            }
        }
    }
}
