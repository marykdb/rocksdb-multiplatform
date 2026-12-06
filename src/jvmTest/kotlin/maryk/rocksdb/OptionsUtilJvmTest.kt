package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OptionsUtilJvmTest {
    init { loadRocksDBLibrary() }

    @Test
    fun latestLoadExcludesDroppedFamiliesEvenWhenTheyAppearInOptions() =
        assertLatestOptionsUseManifestFamilies(
            readFile = { File(it).readBytes() },
            writeFile = { path, contents -> File(path).writeBytes(contents) },
        )

    @Test
    fun refusesUnresolvedOrLossyMergeOperatorsBeforePublishingOptions() {
        val path = createTestDBFolder("jvm-options-unresolved")
        File(path).mkdirs()
        val file = File(path, "OPTIONS-000001")
        for (setting in listOf(
            "merge_operator=MarykStringAppend_3b",
            "merge_operator=StringAppendOperator",
            "merge_operator.id=UnknownCustomMerge",
            "merge_operator={id=StringAppendOperator;delimiter= A ;}",
        )) {
            file.writeText("[DBOptions]\nmax_open_files=77\n[CFOptions \"default\"]\n$setting\n")
            ConfigOptions().setIgnoreUnknownOptions(true).use { config ->
                DBOptions().setMaxOpenFiles(99).use { dbOptions ->
                    val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                    assertFailsWith<RocksDBException>(setting) {
                        OptionsUtil.loadOptionsFromFile(config, file.path, dbOptions, descriptors)
                    }
                    assertTrue(descriptors.isEmpty())
                    assertEquals(99, dbOptions.maxOpenFiles())
                }
            }
        }
    }

    @Test
    fun loadsDbOptionsAndDescriptorsFromTheSameFileContents() {
        val path = createTestDBFolder("jvm-options-snapshot")
        File(path).mkdirs()
        val file = File(path, "OPTIONS-000001")
        fun replaceFile(maxOpenFiles: Int) {
            file.writeText("[DBOptions]\nmax_open_files=$maxOpenFiles\n[CFOptions \"default\"]\n")
        }
        replaceFile(77)
        val accepted = mutableListOf<ColumnFamilyDescriptor>()
        val descriptors = object : MutableList<ColumnFamilyDescriptor> by accepted {
            override fun add(element: ColumnFamilyDescriptor): Boolean {
                replaceFile(88)
                return accepted.add(element)
            }
        }

        ConfigOptions().use { config ->
            DBOptions().use { dbOptions ->
                try {
                    OptionsUtil.loadOptionsFromFile(config, file.path, dbOptions, descriptors)
                    assertEquals(77, dbOptions.maxOpenFiles())
                    assertContentEquals(defaultColumnFamily, accepted.single().getName())
                    assertTrue(file.readText().contains("max_open_files=88"))
                } finally {
                    accepted.forEach { it.getOptions().close() }
                }
            }
        }
    }

    @Test
    fun rejectsOptionsClosedByAnOutputCallbackBeforeCallingJniAgain() {
        val path = createTestDBFolder("jvm-options-closed-output")
        openRocksDB(path).close()
        for (closeConfig in listOf(false, true)) {
            ConfigOptions().use { config ->
                DBOptions().use { dbOptions ->
                    val accepted = mutableListOf<ColumnFamilyDescriptor>()
                    val descriptors = object : MutableList<ColumnFamilyDescriptor> by accepted {
                        override fun add(element: ColumnFamilyDescriptor): Boolean {
                            if (closeConfig) config.close() else dbOptions.close()
                            return accepted.add(element)
                        }
                    }
                    assertFailsWith<IllegalStateException> {
                        OptionsUtil.loadLatestOptions(config, path, dbOptions, descriptors)
                    }
                    assertTrue(accepted.isEmpty())
                }
            }
        }
    }

    @Test
    fun loadsFromMemEnvWhenTheSamePathExistsOnTheHost() {
        val path = File(createTestDBFolder("jvm-options-memenv")).absolutePath
        Options().setCreateIfMissing(true).setMaxOpenFiles(88).use { host ->
            openRocksDB(host, path).close()
        }
        MemEnv(getDefaultEnv()).use { env ->
            Options().setEnv(env).setCreateIfMissing(true).setMaxOpenFiles(77).use { memory ->
                openRocksDB(memory, path).close()
            }
            ConfigOptions().setEnv(env).use { config ->
                DBOptions().setMaxOpenFiles(99).use { dbOptions ->
                    val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                    assertFailsWith<RocksDBException> {
                        OptionsUtil.loadLatestOptions(config, path, dbOptions, descriptors)
                    }
                    assertTrue(descriptors.isEmpty())
                    assertEquals(99, dbOptions.maxOpenFiles())
                    for (latest in listOf(true, false)) {
                        val loaded = if (latest) {
                            OptionsUtil.loadLatestOptions(config, path, env) {}
                        } else {
                            val file = OptionsUtil.getLatestOptionsFileName(path, env)
                            OptionsUtil.loadOptionsFromFile(config, "$path/$file") {}
                        }
                        loaded.use {
                            assertEquals(77, it.dbOptions.maxOpenFiles())
                            assertContentEquals(defaultColumnFamily, it.columnFamilyDescriptors.single().getName())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun loadsOneMemEnvGenerationWhenTheCallbackPublishesNewOptions() {
        val path = File(createTestDBFolder("jvm-options-memenv-generation")).absolutePath
        MemEnv(getDefaultEnv()).use { env ->
            Options().setEnv(env).setCreateIfMissing(true).setMaxOpenFiles(77).use { options ->
                openRocksDB(options, path).use { db ->
                    ConfigOptions().setEnv(env).use { config ->
                        ColumnFamilyOptions().use { familyOptions ->
                            val oldName = OptionsUtil.getLatestOptionsFileName(path, env)
                            val loaded = OptionsUtil.loadLatestOptions(config, path, env) {
                                val descriptor = ColumnFamilyDescriptor(byteArrayOf(23), familyOptions)
                                db.createColumnFamily(descriptor).close()
                                db.setDBOptions(mutableDBOptionsBuilder().setMaxOpenFiles(88).build())
                            }
                            loaded.use {
                                assertContentEquals(defaultColumnFamily, it.columnFamilyDescriptors.single().getName())
                                assertEquals(77, it.dbOptions.maxOpenFiles())
                            }
                            assertFailsWith<RocksDBException> {
                                OptionsUtil.loadOptionsFromFile(config, "$path/$oldName") {}.close()
                            }
                            OptionsUtil.loadLatestOptions(config, path, env) {}.use {
                                assertEquals(2, it.columnFamilyDescriptors.size)
                                assertEquals(88, it.dbOptions.maxOpenFiles())
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun closesDecodedColumnFamilyOptionsWhenTheConfigurationCallbackFails() {
        val path = createTestDBFolder("jvm-options-failed-callback")
        openRocksDB(path).close()
        ConfigOptions().use { config ->
            var decoded: ColumnFamilyOptions? = null
            assertFailsWith<IllegalStateException> {
                OptionsUtil.loadLatestOptions(config, path, getDefaultEnv()) {
                    decoded = it.getOptions()
                    error("could not restore the callback")
                }.close()
            }
            assertTrue(decoded?.isOwningHandle() == false)
        }
    }

    @Test
    fun loadsRegisteredStringAppendAliasWithItsDefaultDelimiter() {
        val path = createTestDBFolder("jvm-options-merge-alias")
        val key = byteArrayOf(1)
        Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true)
            .setMergeOperatorName("stringappend").use { options ->
                openRocksDB(options, path).use { db ->
                    db.put(key, byteArrayOf(65))
                    db.merge(key, byteArrayOf(66))
                }
            }
        val name = OptionsUtil.getLatestOptionsFileName(path, getDefaultEnv())
        File(path, name).writeText("[DBOptions]\n[CFOptions \"default\"]\nmerge_operator=stringappend\n")
        ConfigOptions().use { config ->
            DBOptions().use { dbOptions ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                val handles = mutableListOf<ColumnFamilyHandle>()
                try {
                    OptionsUtil.loadLatestOptions(config, path, dbOptions, descriptors)
                    openRocksDB(dbOptions, path, descriptors, handles).use { db ->
                        try {
                            assertContentEquals(byteArrayOf(65, 44, 66), db[key])
                        } finally {
                            handles.forEach { it.close() }
                        }
                    }
                } finally {
                    descriptors.forEach { it.getOptions().close() }
                }
            }
        }
    }

    @Test
    fun opensWithRegisteredMergeOperatorAndRecoversWal() {
        val path = createTestDBFolder("jvm-options-registered-merge")
        val key = byteArrayOf(1)
        val merge: StringAppendOperator = org.rocksdb.StringAppendOperator("|")
        merge.use {
            Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true)
                .setMaxOpenFiles(77).setMergeOperator(merge).use { options ->
                    openRocksDB(options, path).use { db ->
                        db.put(key, byteArrayOf(65))
                        db.merge(key, byteArrayOf(66))
                    }
                }
        }
        ConfigOptions().use { config ->
            DBOptions().use { dbOptions ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                try {
                    OptionsUtil.loadLatestOptions(config, path, dbOptions, descriptors)
                    assertEquals(77, dbOptions.maxOpenFiles())
                    openRocksDB(dbOptions, path, descriptors, mutableListOf()).use { db ->
                        assertContentEquals(byteArrayOf(65, 124, 66), db[key])
                    }
                } finally {
                    descriptors.forEach { it.getOptions().close() }
                }
            }
        }
    }
}
