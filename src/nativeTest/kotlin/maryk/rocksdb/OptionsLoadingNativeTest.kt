package maryk.rocksdb

import kotlinx.cinterop.UnsafeNumber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import maryk.asSizeT
import maryk.createFolder
import maryk.rocksdb.util.IntComparator
import maryk.rocksdb.util.createTestDBFolder
import maryk.usePointer
import maryk.wrapWithErrorThrower
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.fwrite
import rocksdb.rocksdb_options_set_merge_operator_name
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class OptionsLoadingNativeTest {
    @OptIn(UnsafeNumber::class)
    @Test
    fun latestLoadExcludesDroppedFamiliesEvenWhenTheyAppearInOptions() =
        assertLatestOptionsUseManifestFamilies(
            readFile = ::readStoredOptionsBytes,
            writeFile = { path, contents ->
                val file = checkNotNull(fopen(path, "wb"))
                try {
                    contents.usePointer { pointer ->
                        assertEquals(contents.size.asSizeT(), fwrite(pointer, 1.asSizeT(), contents.size.asSizeT(), file))
                    }
                } finally {
                    assertEquals(0, fclose(file))
                }
            },
        )

    @Test
    fun storedCallbacksAreRestoredBeforeOpeningWithUnflushedMerges() {
        val a = byteArrayOf(65)
        val b = byteArrayOf(66)
        val c = byteArrayOf(67)
        val firstKey = byteArrayOf(1)
        val lastKey = byteArrayOf(2)
        val binaryKey = byteArrayOf(3)
        val cases = listOf(
            ({ StringAppendOperator("🙂") }) to "🙂".encodeToByteArray(),
            ({ portableStringAppendOperator(";#\u0000\n🙂") }) to ";#\u0000\n🙂".encodeModifiedUtf8(),
        )
        for ((index, case) in cases.withIndex()) {
            val (createOperator, delimiter) = case
            val path = createTestDBFolder("OptionsLoadingNativeTest_callback_$index")
            createOperator().use { operator ->
                Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true)
                    .setComparator(BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR)
                    .setMergeOperator(operator).use { options ->
                        openRocksDB(options, path).use { db ->
                            db.put(firstKey, a)
                            db.put(lastKey, a)
                            db.merge(lastKey, byteArrayOf())
                            db.merge(lastKey, b)
                            db.put(binaryKey, byteArrayOf(-1))
                            db.merge(binaryKey, b)
                        }
                    }
            }

            val descriptors = mutableListOf<ColumnFamilyDescriptor>()
            val handles = mutableListOf<ColumnFamilyHandle>()
            ConfigOptions().use { config ->
                DBOptions().use { dbOptions ->
                    try {
                        if (index == 0) {
                            OptionsUtil.loadLatestOptions(config, path, dbOptions, descriptors)
                        } else {
                            val file = OptionsUtil.getLatestOptionsFileName(path, getDefaultEnv())
                            OptionsUtil.loadOptionsFromFile(config, "$path/$file", dbOptions, descriptors)
                        }
                        openRocksDB(dbOptions, path, descriptors, handles).use { db ->
                            try {
                                val merged = if (index == 0) a + delimiter + b else a + delimiter + delimiter + b
                                val binary = if (index == 0) "\uFFFD".encodeToByteArray() else byteArrayOf(-1)
                                assertContentEquals(merged, db[lastKey])
                                assertContentEquals(binary + delimiter + b, db[binaryKey])
                                db.merge(lastKey, c)
                                assertContentEquals(merged + delimiter + c, db[lastKey])
                                db.newIterator().use { iterator ->
                                    iterator.seekToFirst()
                                    assertContentEquals(binaryKey, iterator.key())
                                }
                            } finally {
                                handles.forEach { it.close() }
                                handles.clear()
                            }
                        }
                    } finally {
                        handles.forEach { it.close() }
                        descriptors.forEach { it.getOptions().close() }
                    }
                }
            }
        }
    }

    @Test
    fun explicitLegacyStringAppendReplaysUnflushedOperandsWithTheOriginalSemantics() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_explicitLegacyMerge")
        val emptyOperandKey = byteArrayOf(1)
        val invalidByteKey = byteArrayOf(2)
        val b = byteArrayOf(66)
        StringAppendOperator().use { operator ->
            Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true)
                .setMergeOperator(operator).use { options ->
                    openRocksDB(options, path).use { db ->
                        db.put(emptyOperandKey, byteArrayOf(65))
                        db.merge(emptyOperandKey, byteArrayOf())
                        db.merge(emptyOperandKey, b)
                        db.put(invalidByteKey, byteArrayOf(-1))
                        db.merge(invalidByteKey, b)
                    }
                }
        }
        StringAppendOperator(",").use { operator ->
            Options().setMergeOperator(operator).use { options ->
                openRocksDB(options, path).use { db ->
                    assertContentEquals("A,B".encodeToByteArray(), db[emptyOperandKey])
                    assertContentEquals("\uFFFD,B".encodeToByteArray(), db[invalidByteKey])
                }
            }
        }
    }

    @Test
    fun portableStringAppendUsesTheSameOptionsFormatAsRocksJava() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_portableMerge")
        val key = byteArrayOf(1)
        val a = byteArrayOf(65)
        val b = byteArrayOf(66)
        val delimiter = ",🙂\u0000#:\nx"
        portableStringAppendOperator(delimiter).use { operator ->
            Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true)
                .setMergeOperator(operator).use { options ->
                    openRocksDB(options, path).use { db ->
                        db.put(key, a)
                        db.merge(key, b)
                        assertContentEquals(a + delimiter.encodeModifiedUtf8() + b, db[key])
                    }
                }
        }
        val file = OptionsUtil.getLatestOptionsFileName(path, getDefaultEnv())
        val optionsPath = "$path/$file"
        val merge = parseStoredColumnFamilyOptions(readStoredOptionsBytes(optionsPath), optionsPath).single().mergeOperator
        val expected = "{id=StringAppendOperator;delimiter=".encodeToByteArray() +
            ",🙂\u0000\\#\\:\\nx;}".encodeModifiedUtf8()
        assertContentEquals(expected, merge)
    }

    @Test
    fun storedIntComparatorIsRestoredWithSignedOrdering() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_intComparator")
        val minusOne = byteArrayOf(-1, -1, -1, -1)
        val zero = ByteArray(4)
        IntComparator(null).use { comparator ->
            Options().setCreateIfMissing(true).setComparator(comparator).use { options ->
                openRocksDB(options, path).use { db ->
                    db.put(minusOne, byteArrayOf(1))
                    db.put(zero, byteArrayOf(2))
                    FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                }
            }
        }

        ConfigOptions().use { config ->
            DBOptions().use { loaded ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                val handles = mutableListOf<ColumnFamilyHandle>()
                try {
                    OptionsUtil.loadLatestOptions(config, path, loaded, descriptors)
                    openRocksDB(loaded, path, descriptors, handles).use { db ->
                        try {
                            assertContentEquals(byteArrayOf(1), db[minusOne])
                            assertContentEquals(byteArrayOf(2), db[zero])
                            db.newIterator().use { iterator ->
                                iterator.seekToFirst()
                                assertContentEquals(minusOne, iterator.key())
                                iterator.next()
                                assertContentEquals(zero, iterator.key())
                            }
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
    @OptIn(UnsafeNumber::class)
    fun registeredMergeOperatorKeepsItsPersistedDelimiterBytes() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_registeredMerge")
        val key = byteArrayOf(1)
        val a = byteArrayOf(65)
        val b = byteArrayOf(66)
        val delimiter = "🙂".encodeModifiedUtf8()
        val serialized = "{id=StringAppendOperator;delimiter=".encodeToByteArray() + delimiter + ";}".encodeToByteArray()
        Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true).use { options ->
            wrapWithErrorThrower { error ->
                serialized.usePointer { pointer ->
                    rocksdb_options_set_merge_operator_name(options.native, pointer, serialized.size.asSizeT(), error)
                }
            }
            openRocksDB(options, path).use { db ->
                db.put(key, a)
                db.merge(key, b)
                assertContentEquals(a + delimiter + b, db[key])
            }
        }

        ConfigOptions().use { config ->
            DBOptions().use { loaded ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                val handles = mutableListOf<ColumnFamilyHandle>()
                try {
                    OptionsUtil.loadLatestOptions(config, path, loaded, descriptors)
                    openRocksDB(loaded, path, descriptors, handles).use { db ->
                        try {
                            assertContentEquals(a + delimiter + b, db[key])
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
    fun registeredMergeOperatorPreservesStoredDelimiterBytes() {
        for ((serialized, expected, escaped) in listOf(
            Triple("""\:=;{}\\""", ":=;{}\\", true),
            Triple(" ", " ", true),
            Triple(" x ", " x ", true),
            Triple(" x", " x", true),
            Triple("x ", "x ", true),
            Triple("""\n""", "\n", true),
            Triple("""x\r""", "x\r", true),
            Triple("""\\""", "\\", true),
            Triple("""\\x""", "\\x", true),
            Triple("""\\\#""", "\\#", true),
            Triple("""\n""", "\\n", false),
            Triple("""\\""", "\\\\", false),
            Triple(""" x\z """, " x\\z ", false),
        )) {
            val root = createTestDBFolder("OptionsLoadingNativeTest_registeredDelimiter")
            createFolder(root)
            val file = "$root/OPTIONS-000001"
            val stream = requireNotNull(fopen(file, "wb"))
            try {
                check(fputs(
                    """
                    [Version]
                      rocksdb_version=11.8.1
                      options_file_version=1.1
                    [DBOptions]
                    [CFOptions "default"]
                      merge_operator={id=StringAppendOperator;delimiter=$serialized;}
                    """.trimIndent() + "\n",
                    stream
                ) >= 0)
            } finally {
                fclose(stream)
            }

            val key = byteArrayOf(1, 0)
            val first = byteArrayOf(4, 0)
            val second = byteArrayOf(5, -1)
            val delimiter = expected.encodeToByteArray()
            ConfigOptions().setInputStringsEscaped(escaped).use { config ->
                DBOptions().use { loaded ->
                    val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                    try {
                        OptionsUtil.loadOptionsFromFile(config, file, loaded, descriptors)
                        loaded.setCreateIfMissing(true)
                        openRocksDB(loaded, "$root/db", descriptors, mutableListOf()).use { db ->
                            db.put(key, first)
                            db.merge(key, second)
                            assertContentEquals(first + delimiter + second, db[key])
                        }
                    } finally {
                        descriptors.forEach { it.getOptions().close() }
                    }
                }
            }
        }
    }

    @Test
    fun acceptsAnExplicitNullMergeOperatorAndAnUnquotedEmptyColumnFamily() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_nullMerge")
        createFolder(path)
        val file = "$path/OPTIONS-000001"
        val stream = requireNotNull(fopen(file, "wb"))
        try {
            check(fputs(
                """
                [Version]
                  rocksdb_version=11.8.1
                  options_file_version=1.1
                [DBOptions]
                [CFOptions "default"]
                  merge_operator={id=nullptr;}
                [CFOptions]
                  write_buffer_size=1048576
                [CFOptions "unfinished"]
                """.trimIndent(),
                stream,
            ) >= 0)
        } finally {
            fclose(stream)
        }
        ConfigOptions().use { config ->
            DBOptions().use { loaded ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                try {
                    OptionsUtil.loadOptionsFromFile(config, file, loaded, descriptors)
                    assertEquals(2, descriptors.size)
                    assertContentEquals(defaultColumnFamily, descriptors[0].getName())
                    assertContentEquals(ByteArray(0), descriptors[1].getName())
                    assertEquals(1048576L, descriptors[1].getOptions().writeBufferSize())
                } finally {
                    descriptors.forEach { it.getOptions().close() }
                }
            }
        }
    }

    @Test
    fun unknownMergeCallbackCannotBeSilentlyDropped() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_unknownMerge")
        val key = byteArrayOf(1)
        val operand = byteArrayOf(2)
        val operator = object : MergeOperator() {
            override fun name(): String = "OptionsLoadingNativeTestCustomMerge"
        }
        operator.use {
            Options().setCreateIfMissing(true).setAvoidFlushDuringShutdown(true)
                .setMergeOperator(operator).use { options ->
                    openRocksDB(options, path).use { db ->
                        db.merge(key, operand)
                        assertContentEquals(operand, db[key])
                    }
                }
        }
        ConfigOptions().use { config ->
            Statistics().use { statistics ->
                DBOptions().setStatistics(statistics).use { loaded ->
                    val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                    try {
                        val failure = assertFailsWith<RocksDBException> {
                            OptionsUtil.loadLatestOptions(config, path, loaded, descriptors)
                        }
                        assertTrue(failure.message.orEmpty().contains("OptionsLoadingNativeTestCustomMerge"))
                        assertTrue(descriptors.isEmpty())
                        assertSame(statistics, loaded.statistics())
                    } finally {
                        descriptors.forEach { it.getOptions().close() }
                    }
                }
            }
        }
    }

    @Test
    fun rejectedDescriptorRollsBackOutputAndKeepsCallerOptions() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_rejectedDescriptor")
        openRocksDB(path).use { db ->
            ColumnFamilyOptions().use { options ->
                db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(1, -1), options)).close()
            }
        }
        for (throws in listOf(false, true)) {
            Statistics().use { statistics ->
                DBOptions().setCreateIfMissing(true).setStatistics(statistics).use { loaded ->
                    ConfigOptions().use { config ->
                        val accepted = mutableListOf<ColumnFamilyDescriptor>()
                        val output = object : MutableList<ColumnFamilyDescriptor> by accepted {
                            override fun add(element: ColumnFamilyDescriptor): Boolean {
                                if (accepted.isEmpty()) return accepted.add(element)
                                if (throws) throw UnsupportedOperationException("Descriptor rejected")
                                return false
                            }
                        }
                        try {
                            if (throws) {
                                assertFailsWith<UnsupportedOperationException> {
                                    OptionsUtil.loadLatestOptions(config, path, loaded, output)
                                }
                            } else {
                                assertFailsWith<IllegalStateException> {
                                    OptionsUtil.loadLatestOptions(config, path, loaded, output)
                                }
                            }
                            assertTrue(output.isEmpty())
                            assertTrue(loaded.createIfMissing())
                            assertSame(statistics, loaded.statistics())
                            assertTrue(statistics.isAttachedToNative())
                        } finally {
                            accepted.forEach { it.getOptions().close() }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun inMemoryOptionsRequireExplicitCallbacksBeforeReopening() {
        val path = "/" + createTestDBFolder("OptionsLoadingNativeTest_memEnv")
        val key = byteArrayOf(1)
        MemEnv(getDefaultEnv()).use { env ->
            StringAppendOperator(";").use { operator ->
                Options().setEnv(env).setCreateIfMissing(true).setAvoidFlushDuringShutdown(true)
                    .setMaxOpenFiles(77).setMergeOperator(operator).use { options ->
                        openRocksDB(options, path).use { db ->
                            db.put(key, byteArrayOf(65))
                            db.merge(key, byteArrayOf(66))
                        }
                    }
            }
            TimedEnv(env).use { timedEnv ->
                for (activeEnv in listOf(env, timedEnv)) {
                    ConfigOptions().setEnv(activeEnv).use { config ->
                        DBOptions().setMaxOpenFiles(99).use { loaded ->
                            val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                            assertFailsWith<RocksDBException> {
                                OptionsUtil.loadLatestOptions(config, path, loaded, descriptors)
                            }
                            assertTrue(descriptors.isEmpty())
                            assertEquals(99, loaded.maxOpenFiles())
                        }

                        val configure: (ColumnFamilyDescriptor) -> Unit = { descriptor ->
                            assertContentEquals(defaultColumnFamily, descriptor.getName())
                            StringAppendOperator(";").use(descriptor.getOptions()::setMergeOperator)
                        }
                        val loaded = if (activeEnv === env) {
                            OptionsUtil.loadLatestOptions(config, path, activeEnv, configure)
                        } else {
                            val file = OptionsUtil.getLatestOptionsFileName(path, activeEnv)
                            OptionsUtil.loadOptionsFromFile(config, "$path/$file", configure)
                        }
                        val handles = mutableListOf<ColumnFamilyHandle>()
                        loaded.use {
                            assertEquals(77, it.dbOptions.maxOpenFiles())
                            openRocksDB(it.dbOptions.setEnv(activeEnv), path, it.columnFamilyDescriptors, handles).use { db ->
                                try {
                                    assertContentEquals(byteArrayOf(65, 59, 66), db[key])
                                } finally {
                                    handles.forEach { handle -> handle.close() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun rejectsAnUnknownDottedMergeOperatorBeforePublishingOptions() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_dotted")
        createFolder(path)
        val file = "$path/OPTIONS-000001"
        val stream = requireNotNull(fopen(file, "wb"))
        try {
            check(fputs("[DBOptions]\n[CFOptions \"default\"]\nmerge_operator.id=UnknownCustomMerge\n", stream) >= 0)
        } finally {
            fclose(stream)
        }
        ConfigOptions().setIgnoreUnknownOptions(true).use { config ->
            DBOptions().setMaxOpenFiles(99).use { options ->
                val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                val failure = assertFailsWith<RocksDBException> {
                    OptionsUtil.loadOptionsFromFile(config, file, options, descriptors)
                }
                assertTrue(failure.message.orEmpty().contains("UnknownCustomMerge"))
                assertTrue(descriptors.isEmpty())
                assertEquals(99, options.maxOpenFiles())
            }
        }
    }

    @Test
    fun statisticsWaitsForOptionsReplacementAndSurvivesFailure() = runBlocking {
        Statistics().use { statistics ->
            DBOptions().setStatistics(statistics).use { options ->
                val replacing = CompletableDeferred<Unit>()
                val reading = CompletableDeferred<Unit>()
                val releaseReplacement = CompletableDeferred<Unit>()
                val failed = RocksDBException("Unable to load options")
                val replacement = async(Dispatchers.Default) {
                    assertFailsWith<RocksDBException> {
                        options.replaceNativeOptions<Unit> {
                            replacing.complete(Unit)
                            runBlocking { releaseReplacement.await() }
                            throw failed
                        }
                    }
                }
                try {
                    withTimeout(5_000) { replacing.await() }
                    val reader = async(Dispatchers.Default) {
                        reading.complete(Unit)
                        statistics.getTickerCount(TickerType.NUMBER_KEYS_WRITTEN)
                    }
                    withTimeout(5_000) { reading.await() }
                    assertNull(withTimeoutOrNull(100) { reader.await() })
                    releaseReplacement.complete(Unit)
                    assertEquals(0L, withTimeout(5_000) { reader.await() })
                    assertSame(failed, withTimeout(5_000) { replacement.await() })
                    assertSame(statistics, options.statistics())
                } finally {
                    releaseReplacement.complete(Unit)
                }
            }
        }
    }

    @Test
    fun loadingReplacesCachedRuntimeReferences() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_runtime_references")
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, path).close()
        }
        MemEnv(getDefaultEnv()).use { oldEnv ->
            Statistics().use { oldStatistics ->
                DBOptions().setEnv(oldEnv).setStatistics(oldStatistics).use { loaded ->
                    ConfigOptions().use { config ->
                        val descriptors = mutableListOf<ColumnFamilyDescriptor>()
                        try {
                            OptionsUtil.loadLatestOptions(config, path, loaded, descriptors)
                            assertSame(getDefaultEnv(), loaded.getEnv())
                            assertNull(loaded.statistics())
                            assertFalse(oldStatistics.isAttachedToNative())
                        } finally {
                            descriptors.forEach { it.getOptions().close() }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun failedLoadingPreservesRuntimeReferences() {
        MemEnv(getDefaultEnv()).use { env ->
            Statistics().use { statistics ->
                DBOptions().setEnv(env).setStatistics(statistics).use { loaded ->
                    ConfigOptions().use { config ->
                        assertFailsWith<RocksDBException> {
                            OptionsUtil.loadLatestOptions(
                                config, createTestDBFolder("OptionsLoadingNativeTest_missing"),
                                loaded, mutableListOf(),
                            )
                        }
                        assertSame(env, loaded.getEnv())
                        assertSame(statistics, loaded.statistics())
                        assertTrue(statistics.isAttachedToNative())
                    }
                }
            }
        }
    }

    @Test
    fun loadingKeepsCallerDescriptorsAndOptionsOpen() {
        val path = createTestDBFolder("OptionsLoadingNativeTest_existing")
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, path).close()
        }
        ConfigOptions().use { config ->
            DBOptions().use { loaded ->
                ColumnFamilyOptions().use { existingOptions ->
                    val existing = ColumnFamilyDescriptor("existing".encodeToByteArray(), existingOptions)
                    val descriptors = mutableListOf(existing)
                    val initialCompression = existingOptions.compressionType()
                    try {
                        assertFailsWith<RocksDBException> {
                            OptionsUtil.loadOptionsFromFile(config, "$path/missing-options", loaded, descriptors)
                        }
                        assertEquals(listOf(existing), descriptors)
                        assertEquals(initialCompression, existingOptions.compressionType())

                        OptionsUtil.loadLatestOptions(config, path, loaded, descriptors)
                        assertEquals(2, descriptors.size)
                        assertSame(existing, descriptors.first())
                        assertTrue(defaultColumnFamily.contentEquals(descriptors.last().getName()))
                        assertEquals(initialCompression, existingOptions.compressionType())
                    } finally {
                        descriptors.drop(1).forEach { it.getOptions().close() }
                    }
                }
            }
        }
    }
}
