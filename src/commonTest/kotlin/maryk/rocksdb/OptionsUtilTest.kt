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
    fun latestOptionsLookupRejectsAClosedEnvironment() {
        val env = MemEnv(getDefaultEnv()).also { it.close() }
        assertFailsWith<IllegalStateException> {
            OptionsUtil.getLatestOptionsFileName(createTestDBFolder("options-closed-env"), env)
        }
    }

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

internal fun assertLatestOptionsUseManifestFamilies(
    readFile: (String) -> ByteArray,
    writeFile: (String, ByteArray) -> Unit,
) {
    val path = createTestDBFolder("options-manifest-families")
    val env = getDefaultEnv()
    val retiredName = byteArrayOf(113, 0, -4)
    val liveName = byteArrayOf(114, -8, 0)
    val oldContents = Options().setCreateIfMissing(true).setTrackOptionsFileNumberInManifest(true).use { options ->
        openRocksDB(options, path).use { db ->
            ColumnFamilyOptions().setWriteBufferSize(3L * 1024 * 1024).use { familyOptions ->
                db.createColumnFamily(ColumnFamilyDescriptor(liveName, familyOptions)).close()
                db.createColumnFamily(ColumnFamilyDescriptor(retiredName, familyOptions)).use { retired ->
                    val oldFile = OptionsUtil.getLatestOptionsFileName(path, env)
                    readFile("$path/$oldFile").also { db.dropColumnFamily(retired) }
                }
            }
        }
    }

    val file = OptionsUtil.getLatestOptionsFileName(path, env)
    val optionsPath = "$path/$file"
    writeFile(optionsPath, oldContents)
    val expected = setOf(defaultColumnFamily.toHexString(), liveName.toHexString())
    fun List<ColumnFamilyDescriptor>.names() = map { it.getName().toHexString() }.toSet()
    ConfigOptions().setEnv(env).use { config ->
        OptionsUtil.loadOptionsFromFile(config, optionsPath) {}.use {
            assertEquals(expected + retiredName.toHexString(), it.columnFamilyDescriptors.names())
        }
        OptionsUtil.loadLatestOptions(config, path, env) {}.use {
            assertEquals(expected, it.columnFamilyDescriptors.names())
        }
        DBOptions().use { options ->
            val descriptors = mutableListOf<ColumnFamilyDescriptor>()
            try {
                OptionsUtil.loadLatestOptions(config, path, options, descriptors)
                assertEquals(expected, descriptors.names())
                val live = descriptors.single { it.getName().contentEquals(liveName) }
                assertEquals(3L * 1024 * 1024, live.getOptions().writeBufferSize())
            } finally {
                descriptors.forEach { it.getOptions().close() }
            }
        }
    }
}
