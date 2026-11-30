package maryk.rocksdb

import maryk.createFolder
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TracingNativeTest {
    @Test
    fun databaseCloseFinishesTraceForNativeDatabaseVariants() {
        val path = createTestDBFolder("native-trace-close").also { createFolder(it) }
        Options().setCreateIfMissing(true).use { options ->
            TransactionDBOptions().use { transactionOptions ->
                val databases = listOf(
                    openTransactionDB(options, transactionOptions, "$path/transaction"),
                    openOptimisticTransactionDB(options, "$path/optimistic"),
                    openTtlDB(options, "$path/ttl"),
                )
                try {
                    databases.forEachIndexed { index, db ->
                        val explicitPath = "$path/$index-explicit.trace"
                        val implicitPath = "$path/$index-implicit.trace"
                        db.startTrace(TraceOptions(), explicitPath).use {
                            db.put(byteArrayOf(1), byteArrayOf(2))
                        }
                        val trace = db.startTrace(TraceOptions(), implicitPath)
                        db.put(byteArrayOf(1), byteArrayOf(2))
                        db.close()
                        trace.close()
                        assertTrue(traceFileSize(explicitPath) > 0)
                        assertEquals(traceFileSize(explicitPath), traceFileSize(implicitPath))
                    }
                } finally {
                    databases.forEach { it.close() }
                }
            }
        }
    }

    @Test
    fun borrowedBaseAndOwnerCannotReplaceEachOthersTrace() {
        val path = createTestDBFolder("native-trace-base").also { createFolder(it) }
        Options().setCreateIfMissing(true).use { options ->
            openOptimisticTransactionDB(options, "$path/db").use { db ->
                val ownerTrace = "$path/owner.trace"
                db.startTrace(TraceOptions(), ownerTrace).use {
                    db.getBaseDB().use { base ->
                        assertFailsWith<IllegalStateException> {
                            base.startTrace(TraceOptions(), "$path/replacement.trace").close()
                        }
                    }
                    db.put(byteArrayOf(1), byteArrayOf(2))
                }
                val borrowedTrace = "$path/borrowed.trace"
                db.getBaseDB().use { base ->
                    base.startTrace(TraceOptions(), borrowedTrace)
                    base.put(byteArrayOf(1), byteArrayOf(2))
                }
                assertTrue(traceFileSize(ownerTrace) > 0)
                assertEquals(traceFileSize(ownerTrace), traceFileSize(borrowedTrace))
                val lastTrace = "$path/last.trace"
                db.getBaseDB().use { base ->
                    base.startTrace(TraceOptions(), lastTrace).use {
                        base.put(byteArrayOf(1), byteArrayOf(2))
                        db.close()
                    }
                }
                assertEquals(traceFileSize(ownerTrace), traceFileSize(lastTrace))
            }
        }
    }
}
