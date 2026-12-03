package maryk.rocksdb

import maryk.asSizeT
import maryk.rocksdb.util.createTestDBFolder
import maryk.usePointer
import maryk.wrapWithErrorThrower
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class PreparedTransactionNameNativeTest {
    private val name = "prepared\u0000café😀"

    @Test
    fun legacyNameSurvivesRecoveryAndReservesTheLogicalName() {
        val path = createTestDBFolder("legacy-prepared-name")
        val key = byteArrayOf(1)
        val value = byteArrayOf(2)
        withTransactionDb(path, create = true) { db ->
            prepareWithRawName(db, name.encodeToByteArray(), key, value)
        }
        withTransactionDb(path, create = false) { db ->
            WriteOptions().use { writes ->
                db.beginTransaction(writes).use { duplicate ->
                    val error = assertFailsWith<RocksDBException> { duplicate.setName(name) }
                    assertEquals(StatusCode.InvalidArgument, error.getStatus()?.getCode())
                }
            }
            assertNotNull(db.getTransactionByName(name)).use { recovered ->
                assertEquals(name, recovered.getName())
                recovered.commit()
            }
            assertContentEquals(value, db[key])
        }
    }

    @Test
    fun lookupRejectsAmbiguousNamesInExistingPreparedTransactions() {
        val path = createTestDBFolder("ambiguous-prepared-name")
        withTransactionDb(path, create = true) { db ->
            prepareWithRawName(db, name.encodeToByteArray(), byteArrayOf(1), byteArrayOf(2))
            prepareWithRawName(db, name.encodeModifiedUtf8(), byteArrayOf(3), byteArrayOf(4))
        }
        withTransactionDb(path, create = false) { db ->
            val error = assertFailsWith<RocksDBException> { db.getTransactionByName(name) }
            assertEquals(StatusCode.InvalidArgument, error.getStatus()?.getCode())
            val prepared = db.getAllPreparedTransactions()
            assertEquals(2, prepared.size)
            prepared.forEach { transaction -> transaction.use { it.rollback() } }
        }
    }

    @Test
    fun previouslyValidNativeNamesStillFitTheEngineLimit() {
        val path = createTestDBFolder("long-prepared-name")
        val longName = "😀".repeat(90)
        withTransactionDb(path, create = true) { db ->
            WriteOptions().use { writes ->
                db.beginTransaction(writes).use { transaction ->
                    transaction.setName(longName)
                    assertContentEquals(longName.encodeToByteArray(), transaction.getNativeName())
                    assertNotNull(db.getTransactionByName(longName)).use { found ->
                        assertEquals(longName, found.getName())
                    }
                }
            }
        }
    }

    private fun withTransactionDb(path: String, create: Boolean, block: (TransactionDB) -> Unit) {
        Options().setCreateIfMissing(create).use { options ->
            TransactionDBOptions().use { transactionOptions ->
                openTransactionDB(options, transactionOptions, path).use(block)
            }
        }
    }

    private fun prepareWithRawName(db: TransactionDB, name: ByteArray, key: ByteArray, value: ByteArray) {
        WriteOptions().setSync(true).use { writes ->
            db.beginTransaction(writes).use { transaction ->
                Unit.wrapWithErrorThrower { error ->
                    name.usePointer { pointer ->
                        rocksdb.rocksdb_transaction_set_name(transaction.native, pointer, name.size.asSizeT(), error)
                    }
                }
                transaction.put(key, value)
                transaction.prepare()
                db.flushWal(true)
            }
        }
    }
}
