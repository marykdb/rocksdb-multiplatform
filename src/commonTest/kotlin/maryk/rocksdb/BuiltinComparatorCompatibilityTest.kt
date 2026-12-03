package maryk.rocksdb

import maryk.rocksdb.util.BytewiseComparator
import maryk.rocksdb.util.ReverseBytewiseComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BuiltinComparatorCompatibilityTest {
    init { loadRocksDBLibrary() }

    @Test
    fun singleColumnFamilyDefaultAndExplicitBuiltins() {
        for (builtin in listOf(null) + BuiltinComparator.entries) {
            val path = createTestDBFolder("builtin-comparator")
            val reverse = builtin == BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR
            val name = if (reverse) REVERSE_NAME else BYTEWISE_NAME
            Options().setCreateIfMissing(true).use { options ->
                if (builtin != null) options.setEngineComparator(builtin)
                openRocksDB(options, path).use { db ->
                    writeKeys(db, null)
                    verifyKeys(db, null, name, reverse)
                }
            }
            // The default and explicit bytewise forms are interchangeable.
            Options().use { options ->
                when (builtin) {
                    null -> options.setEngineComparator(BuiltinComparator.BYTEWISE_COMPARATOR)
                    BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR -> options.setEngineComparator(builtin)
                    BuiltinComparator.BYTEWISE_COMPARATOR -> Unit
                }
                openReadOnlyRocksDB(options, path).use { db -> verifyKeys(db, null, name, reverse) }
            }
            val opposite = if (reverse) BuiltinComparator.BYTEWISE_COMPARATOR
                else BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR
            Options().setEngineComparator(opposite).use { options ->
                assertComparatorMismatch(name) { openReadOnlyRocksDB(options, path).close() }
            }
        }
    }

    @Test
    fun multipleColumnFamiliesReopenWithExplicitAndLoadedOptions() {
        val path = createTestDBFolder("builtin-column-families")
        createComparatorFixture(path, legacy = false)
        verifyComparatorFixture(path, legacy = false)
    }

    @Test
    fun legacyColumnFamiliesRequireTheirOriginalComparatorNames() {
        val path = createTestDBFolder("legacy-column-families")
        createComparatorFixture(path, legacy = true)
        verifyComparatorFixture(path, legacy = true)
    }

    @Test
    fun legacyDefaultColumnFamilyReopensThroughTheCustomOverload() {
        val path = createTestDBFolder("legacy-default-comparator")
        ReverseBytewiseComparator(null).use { comparator ->
            Options().setCreateIfMissing(true).setComparator(comparator).use { options ->
                openRocksDB(options, path).use { db -> writeKeys(db, null) }
            }
        }
        ReverseBytewiseComparator(null).use { comparator ->
            Options().setComparator(comparator).use { options ->
                openReadOnlyRocksDB(options, path).use { db ->
                    verifyKeys(db, null, LEGACY_REVERSE_NAME, reverse = true)
                }
            }
        }
        Options().setEngineComparator(BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR).use { options ->
            assertComparatorMismatch(LEGACY_REVERSE_NAME) { openReadOnlyRocksDB(options, path).close() }
        }
    }
}

private const val BYTEWISE_NAME = "leveldb.BytewiseComparator"
private const val REVERSE_NAME = "rocksdb.ReverseBytewiseComparator"
private const val LEGACY_BYTEWISE_NAME = "rocksdb.java.BytewiseComparator"
private const val LEGACY_REVERSE_NAME = "rocksdb.java.ReverseBytewiseComparator"
private val familyNames = listOf(defaultColumnFamily, "forward".encodeToByteArray(), "reverse".encodeToByteArray())
private val unsignedKeys = listOf(
    byteArrayOf(), byteArrayOf(0), byteArrayOf(0, -1), byteArrayOf(127), byteArrayOf(-128), byteArrayOf(-1),
)

internal fun createComparatorFixture(path: String, legacy: Boolean) {
    withExplicitDescriptors(legacy) { descriptors ->
        DBOptions().setCreateIfMissing(true).setErrorIfExists(true).setCreateMissingColumnFamilies(true).use { options ->
            val handles = mutableListOf<ColumnFamilyHandle>()
            openRocksDB(options, path, descriptors, handles).use { db ->
                for (handle in handles) writeKeys(db, handle)
            }
        }
    }
}

internal fun verifyComparatorFixture(path: String, legacy: Boolean) {
    if (legacy) {
        withExplicitDescriptors(legacy = false) { builtins ->
            DBOptions().use { options ->
                assertComparatorMismatch(LEGACY_BYTEWISE_NAME) {
                    openReadOnlyRocksDB(options, path, builtins, mutableListOf()).close()
                }
            }
        }
    } else {
        ConfigOptions().use { config ->
            DBOptions().use { options ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                try {
                    OptionsUtil.loadLatestOptions(config, path, options, descriptors)
                    verifyColumnFamilies(path, options, descriptors, legacy = false)
                    descriptors.forEach { it.getOptions().close() }
                    descriptors.clear()
                    val file = OptionsUtil.getLatestOptionsFileName(path, getDefaultEnv())
                    OptionsUtil.loadOptionsFromFile(config, "$path/$file", options, descriptors)
                    verifyColumnFamilies(path, options, descriptors, legacy = false)
                } finally {
                    descriptors.forEach { it.getOptions().close() }
                }
            }
        }
    }
    withExplicitDescriptors(legacy) { descriptors ->
        DBOptions().use { options ->
            verifyColumnFamilies(path, options, descriptors, legacy, readOnly = false)
        }
    }
}

internal fun verifyLoadedLegacyComparatorFixture(
    path: String, configure: (List<ColumnFamilyDescriptor>) -> Unit = {},
) {
    ConfigOptions().use { config ->
        DBOptions().use { options ->
            val descriptors = mutableListOf<ColumnFamilyDescriptor>()
            try {
                OptionsUtil.loadLatestOptions(config, path, options, descriptors)
                configure(descriptors)
                verifyColumnFamilies(path, options, descriptors, legacy = true)
            } finally {
                descriptors.forEach { it.getOptions().close() }
            }
        }
    }
}

private fun withExplicitDescriptors(legacy: Boolean, block: (List<ColumnFamilyDescriptor>) -> Unit) {
    ColumnFamilyOptions().use { defaults ->
        ColumnFamilyOptions().use { forward ->
            ColumnFamilyOptions().use { reverse ->
                val descriptors = familyNames.zip(listOf(defaults, forward, reverse), ::ColumnFamilyDescriptor)
                if (legacy) {
                    // The old Native enum overload installed these same utility callbacks.
                    BytewiseComparator(null).use { legacyForward ->
                        ReverseBytewiseComparator(null).use { legacyReverse ->
                            forward.setComparator(legacyForward)
                            reverse.setComparator(legacyReverse)
                            block(descriptors)
                        }
                    }
                } else {
                    forward.setEngineComparator(BuiltinComparator.BYTEWISE_COMPARATOR)
                    reverse.setEngineComparator(BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR)
                    block(descriptors)
                }
            }
        }
    }
}

private fun verifyColumnFamilies(
    path: String, options: DBOptions, descriptors: List<ColumnFamilyDescriptor>, legacy: Boolean,
    readOnly: Boolean = true,
) {
    val handles = mutableListOf<ColumnFamilyHandle>()
    val db = if (readOnly) openReadOnlyRocksDB(options, path, descriptors, handles)
        else openRocksDB(options, path, descriptors, handles)
    db.use {
        val names = listOf(
            BYTEWISE_NAME,
            if (legacy) LEGACY_BYTEWISE_NAME else BYTEWISE_NAME,
            if (legacy) LEGACY_REVERSE_NAME else REVERSE_NAME,
        )
        assertEquals(familyNames.size, handles.size)
        for ((index, handle) in handles.withIndex()) {
            assertContentEquals(familyNames[index], handle.getName())
            verifyKeys(db, handle, names[index], reverse = index == 2)
        }
    }
}

private fun writeKeys(db: RocksDB, handle: ColumnFamilyHandle?) {
    for ((index, key) in unsignedKeys.withIndex().reversed()) {
        val value = byteArrayOf(index.toByte())
        if (handle == null) db.put(key, value) else db.put(handle, key, value)
    }
    FlushOptions().setWaitForFlush(true).use {
        if (handle == null) db.flush(it) else db.flush(it, handle)
    }
}

private fun verifyKeys(db: RocksDB, handle: ColumnFamilyHandle?, name: String, reverse: Boolean) {
    assertEquals(setOf(name), db.tableProperties(handle).values.map { it.comparatorName() }.toSet())
    val keys = if (reverse) unsignedKeys.asReversed() else unsignedKeys
    (if (handle == null) db.newIterator() else db.newIterator(handle)).use { iterator ->
        iterator.seekToFirst()
        for (key in keys) {
            assertTrue(iterator.isValid())
            assertContentEquals(key, iterator.key())
            val value = if (handle == null) db[key] else db.get(handle, key)
            assertContentEquals(byteArrayOf(unsignedKeys.indexOf(key).toByte()), value)
            iterator.next()
        }
        assertFalse(iterator.isValid())
        val missing = byteArrayOf(0, 127)
        iterator.seek(missing)
        assertContentEquals(if (reverse) byteArrayOf(0) else byteArrayOf(0, -1), iterator.key())
        iterator.seekForPrev(missing)
        assertContentEquals(if (reverse) byteArrayOf(0, -1) else byteArrayOf(0), iterator.key())
        iterator.status()
    }
}

private fun assertComparatorMismatch(name: String, open: () -> Unit) {
    val failure = assertFailsWith<RocksDBException>(block = open)
    assertTrue(failure.message.orEmpty().contains(name), failure.message)
}
