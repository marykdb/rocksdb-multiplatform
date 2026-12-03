package maryk.rocksdb

import kotlinx.cinterop.toKString
import maryk.ByteBuffer
import maryk.createFolder
import maryk.rocksdb.util.BytewiseComparator
import maryk.rocksdb.util.ReverseBytewiseComparator
import maryk.rocksdb.util.createTestDBFolder
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BuiltinComparatorNativeTest {
    @Test
    fun originalEnumOverloadsReopenLegacyNativeColumnFamilies() {
        for (builtin in BuiltinComparator.entries) {
            val path = createTestDBFolder("native-legacy-enum")
            val key = byteArrayOf(1)
            val value = byteArrayOf(2)
            val reverse = builtin == BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR
            val callback = if (reverse) ReverseBytewiseComparator(null) else BytewiseComparator(null)
            callback.use {
                Options().setCreateIfMissing(true).setComparator(callback).use { options ->
                    openRocksDB(options, path).use { db -> db.put(key, value) }
                }
            }
            Options().setComparator(builtin).use { options ->
                openReadOnlyRocksDB(options, path).use { db ->
                    assertEquals(2, db[key]!!.single().toInt())
                }
            }
            DBOptions().use { options ->
                ColumnFamilyOptions().setComparator(builtin).use { family ->
                    val descriptors = listOf(ColumnFamilyDescriptor(defaultColumnFamily, family))
                    openReadOnlyRocksDB(options, path, descriptors, mutableListOf()).use { db ->
                        assertEquals(2, db[key]!!.single().toInt())
                    }
                }
            }
        }
    }

    @Test
    fun crossPlatformFixtures() {
        val root = getenv("ROCKSDB_COMPARATOR_FIXTURE_ROOT")?.toKString() ?: return
        verifyComparatorFixture("$root/jvm", legacy = false)
        verifyLoadedLegacyComparatorFixture("$root/jvm-custom")
        createComparatorFixture("$root/native", legacy = false)
        createComparatorFixture("$root/native-legacy", legacy = true)
    }

    @Test
    fun optionsLoadingRestoresLegacyCallbacksPerColumnFamily() {
        val path = createTestDBFolder("native-legacy-comparator")
        createComparatorFixture(path, legacy = true)
        verifyLoadedLegacyComparatorFixture(path)
    }

    @Test
    fun optionsLoadingRejectsAnUnregisteredComparator() {
        val path = createTestDBFolder("native-unknown-comparator")
        val comparator = object : AbstractComparator() {
            override fun name() = "maryk.test.UnknownComparator"
            override fun compare(a: ByteBuffer, b: ByteBuffer) = BytewiseComparator.compare(a, b)
        }
        comparator.use {
            Options().setCreateIfMissing(true).setComparator(comparator).use { options ->
                openRocksDB(options, path).close()
            }
        }
        ConfigOptions().setIgnoreUnknownOptions(true).use { config ->
            DBOptions().setCreateIfMissing(true).use { options ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                try {
                    val failure = assertFailsWith<RocksDBException> {
                        OptionsUtil.loadLatestOptions(config, path, options, descriptors)
                    }
                    assertTrue(failure.message.orEmpty().contains(comparator.name()), failure.message)
                    assertTrue(descriptors.isEmpty())
                    assertTrue(options.createIfMissing())
                } finally {
                    descriptors.forEach { it.getOptions().close() }
                }
            }
        }
        assertFailsWith<RocksDBException> { openReadOnlyRocksDB(path).close() }
    }

    @Test
    fun optionsLoadingRecognizesExplicitComparatorIds() {
        val path = createTestDBFolder("native-comparator-options")
        createFolder(path)
        val file = "$path/OPTIONS-000001"
        for (setting in listOf(
            "comparator={id=rocksdb.ReverseBytewiseComparator;}",
            "comparator.id=rocksdb.ReverseBytewiseComparator",
            "comparator.id=maryk.test.UnknownComparator",
        )) {
            val stream = requireNotNull(fopen(file, "wb"))
            try {
                check(fputs("[DBOptions]\n[CFOptions \"default\"]\n$setting\n", stream) >= 0)
            } finally {
                fclose(stream)
            }
            ConfigOptions().use { config ->
                DBOptions().setCreateIfMissing(true).use { options ->
                    val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                    try {
                        if ("UnknownComparator" in setting) {
                            val failure = assertFailsWith<RocksDBException> {
                                OptionsUtil.loadOptionsFromFile(config, file, options, descriptors)
                            }
                            assertTrue(failure.message.orEmpty().contains("maryk.test.UnknownComparator"))
                            assertTrue(descriptors.isEmpty())
                        } else {
                            OptionsUtil.loadOptionsFromFile(config, file, options, descriptors)
                            val dbPath = createTestDBFolder("native-comparator-options-db")
                            options.setCreateIfMissing(true)
                            openRocksDB(options, dbPath, descriptors, mutableListOf()).close()
                            Options().setEngineComparator(BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR).use { reverse ->
                                openReadOnlyRocksDB(reverse, dbPath).close()
                            }
                        }
                    } finally {
                        descriptors.forEach { it.getOptions().close() }
                    }
                }
            }
        }
    }

    @Test
    fun replacingACustomComparatorKeepsOtherOptionsAndTheOpenDatabase() {
        val path = createTestDBFolder("native-compare-replace")
        BytewiseComparator(null).use { comparator ->
            val key = byteArrayOf(1)
            val first = byteArrayOf(2)
            val second = byteArrayOf(3)
            Options().setCreateIfMissing(true).setComparator(comparator).use { options ->
                openRocksDB(options, path).use { db ->
                    StringAppendOperator("|").use(options::setMergeOperator)
                    options.setEngineComparator(BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR)
                    db.put(key, first)
                    assertEquals(2, db[key]!!.single().toInt())
                    openRocksDB(options, "$path-reverse").use { reverse ->
                        reverse.put(key, first)
                        reverse.merge(key, second)
                        assertTrue((first + byteArrayOf(124) + second).contentEquals(reverse[key]))
                    }
                }
            }
        }
    }
}
