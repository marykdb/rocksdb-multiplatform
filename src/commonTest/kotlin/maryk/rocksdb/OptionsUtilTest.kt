package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OptionsUtilTest {
    init { loadRocksDBLibrary() }

    @Test
    fun rejectedDescriptorDoesNotPublishAPartialResult() {
        val path = createTestDBFolder("options-rejected-descriptor")
        ColumnFamilyOptions().use { options ->
            Options().setCreateIfMissing(true).setMaxOpenFiles(77).use { dbOptions ->
                openRocksDB(dbOptions, path).use { db ->
                    db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(11, 0), options)).close()
                }
            }
        }
        val file = OptionsUtil.getLatestOptionsFileName(path, getDefaultEnv())
        ColumnFamilyOptions().use { existingOptions ->
            val existing = ColumnFamilyDescriptor(byteArrayOf(42), existingOptions)
            for (fromFile in listOf(false, true)) {
                for (throws in listOf(false, true)) {
                    val entries = mutableListOf(existing)
                    var firstAdded: ColumnFamilyDescriptor? = null
                    val rejection = UnsupportedOperationException("Descriptor rejected")
                    val result = object : MutableList<ColumnFamilyDescriptor> by entries {
                        override fun add(element: ColumnFamilyDescriptor): Boolean {
                            if (firstAdded == null) {
                                firstAdded = element
                                return entries.add(element)
                            }
                            if (throws) throw rejection
                            return false
                        }
                    }
                    try {
                        ConfigOptions().use { config ->
                            DBOptions().setMaxOpenFiles(99).use { options ->
                                val load = {
                                    if (fromFile) OptionsUtil.loadOptionsFromFile(config, "$path/$file", options, result)
                                    else OptionsUtil.loadLatestOptions(config, path, options, result)
                                }
                                if (throws) {
                                    assertSame(rejection, assertFailsWith<UnsupportedOperationException> { load() })
                                } else {
                                    assertFailsWith<IllegalStateException> { load() }
                                }
                                assertEquals(99, options.maxOpenFiles())
                            }
                        }
                        assertSame(existing, entries.single())
                        assertTrue(existingOptions.isOwningHandle())
                        assertFalse(assertNotNull(firstAdded).getOptions().isOwningHandle())
                    } finally {
                        firstAdded?.getOptions()?.close()
                    }
                }
            }
        }
    }
}
