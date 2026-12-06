@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_loaded_cf_options_t
import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import maryk.asSizeT
import maryk.rocksdb.util.BytewiseComparator
import maryk.rocksdb.util.IntComparator
import maryk.rocksdb.util.ReverseBytewiseComparator
import maryk.sizeTToInt
import maryk.usePointer
import maryk.wrapWithErrorThrower
import maryk.wrapWithNullErrorThrower
import platform.posix.size_tVar
import rocksdb.rocksdb_free
import rocksdb.rocksdb_options_create
import rocksdb.rocksdb_options_create_copy
import rocksdb.rocksdb_options_destroy
import rocksdb.rocksdb_options_set_merge_operator_name
import rocksdb.rocksdb_optionsutil_descriptor_name
import rocksdb.rocksdb_optionsutil_descriptor_options
import rocksdb.rocksdb_optionsutil_descriptors_count
import rocksdb.rocksdb_optionsutil_descriptors_destroy
import rocksdb.rocksdb_optionsutil_get_latest_options_file_name
import rocksdb.rocksdb_optionsutil_load_latest_options
import rocksdb.rocksdb_optionsutil_load_options_from_file

actual object OptionsUtil {
    @Throws(RocksDBException::class)
    actual fun loadLatestOptions(
        configOptions: ConfigOptions,
        dbPath: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>,
    ) {
        val env = configOptions.hostOptionsEnvironment()
        val filename = getLatestOptionsFileName(dbPath, env)
        val selected = latestColumnFamilyNames(configOptions, dbPath)
        verifyLatestOptionsFile(filename, getLatestOptionsFileName(dbPath, env), dbPath)
        loadInspectedOptions(configOptions, "$dbPath/$filename", dbOptions, columnFamilyDescriptors, selected)
    }

    @Throws(RocksDBException::class)
    actual fun loadLatestOptions(
        configOptions: ConfigOptions,
        dbPath: String,
        env: Env,
        configureColumnFamily: (ColumnFamilyDescriptor) -> Unit,
    ): LoadedOptions {
        env.checkOwningHandle()
        configOptions.checkedOptionsEnvironment()
        val path = dbPath.checkedNativePath()
        return loadOwnedOptions(configureColumnFamily) { options, descriptors ->
            loadDescriptors(options, descriptors, inputStringsEscaped = configOptions.inputStringsEscaped) { loaded ->
                Unit.wrapWithNullErrorThrower { error ->
                    rocksdb_optionsutil_load_latest_options(configOptions.native, path, loaded, error)
                }
            }
        }
    }

    @Throws(RocksDBException::class)
    actual fun loadOptionsFromFile(
        configOptions: ConfigOptions,
        optionsFilePath: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>,
    ) = loadInspectedOptions(configOptions, optionsFilePath, dbOptions, columnFamilyDescriptors)

    private fun loadInspectedOptions(
        configOptions: ConfigOptions,
        optionsFilePath: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>,
        selectedFamilyNames: Set<String>? = null,
    ) {
        configOptions.hostOptionsEnvironment()
        val path = optionsFilePath.checkedNativePath()
        val bytes = readStoredOptionsBytes(path)
        val stored = parseStoredColumnFamilyOptions(bytes, path)
        withOptionsSnapshot(path, bytes) { snapshot ->
            loadFile(configOptions, snapshot, dbOptions, columnFamilyDescriptors, stored, selectedFamilyNames)
        }
    }

    private fun latestColumnFamilyNames(config: ConfigOptions, dbPath: String): Set<String> {
        val bundle = Unit.wrapWithNullErrorThrower { error ->
            rocksdb_optionsutil_load_latest_options(config.native, dbPath.checkedNativePath(), null, error)
        } ?: throw RocksDBException("RocksDB returned no latest OPTIONS in '$dbPath'.")
        try {
            val count = sizeTToInt(rocksdb_optionsutil_descriptors_count(bundle), "column family descriptor count")
            return (0 until count).map { descriptorName(bundle, it).toHexString() }.toSet()
        } finally {
            rocksdb_optionsutil_descriptors_destroy(bundle)
        }
    }

    @Throws(RocksDBException::class)
    actual fun loadOptionsFromFile(
        configOptions: ConfigOptions,
        optionsFilePath: String,
        configureColumnFamily: (ColumnFamilyDescriptor) -> Unit,
    ): LoadedOptions {
        configOptions.checkedOptionsEnvironment()
        val path = optionsFilePath.checkedNativePath()
        return loadOwnedOptions(configureColumnFamily) { options, descriptors ->
            loadFile(configOptions, path, options, descriptors)
        }
    }

    private fun loadFile(
        configOptions: ConfigOptions,
        path: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>,
        stored: List<StoredColumnFamilyOptions>? = null,
        selectedFamilyNames: Set<String>? = null,
    ) {
        loadDescriptors(
            dbOptions, columnFamilyDescriptors, stored, configOptions.inputStringsEscaped, selectedFamilyNames,
        ) { loaded ->
            Unit.wrapWithNullErrorThrower { error ->
                rocksdb_optionsutil_load_options_from_file(configOptions.native, path, loaded, error)
            }
        }
    }

    private inline fun loadDescriptors(
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>,
        stored: List<StoredColumnFamilyOptions>? = null,
        inputStringsEscaped: Boolean,
        selectedFamilyNames: Set<String>? = null,
        load: (CPointer<rocksdb_options_t>) -> CPointer<rocksdb_loaded_cf_options_t>?,
    ) {
        dbOptions.checkOwningHandle()
        val outputStartSize = columnFamilyDescriptors.size
        val descriptors = mutableListOf<ColumnFamilyDescriptor>()
        val loaded = requireNotNull(rocksdb_options_create()) { "Unable to allocate loaded DB options." }
        var adopted = false
        try {
            val bundle = requireNotNull(load(loaded)) { "RocksDB returned no loaded options." }
            try {
                val count = sizeTToInt(rocksdb_optionsutil_descriptors_count(bundle), "column family descriptor count")
                if (stored != null && stored.size != count) {
                    throw RocksDBException("Stored and loaded column-family counts differ.")
                }
                for (index in 0 until count) {
                    val name = descriptorName(bundle, index)
                    if (selectedFamilyNames == null || name.toHexString() in selectedFamilyNames) {
                        descriptors += copyDescriptor(bundle, index, name, stored?.get(index), inputStringsEscaped)
                    }
                }
            } finally {
                rocksdb_optionsutil_descriptors_destroy(bundle)
            }

            if (selectedFamilyNames != null) {
                verifyLatestOptionsFamilies(selectedFamilyNames, descriptors.map { it.getName().toHexString() }, "latest OPTIONS")
            }
            for (descriptor in descriptors) {
                check(columnFamilyDescriptors.add(descriptor)) { "The output list rejected a column-family descriptor." }
            }
            dbOptions.adoptLoadedOptions(loaded)
            adopted = true
        } catch (failure: Throwable) {
            try {
                while (columnFamilyDescriptors.size > outputStartSize) {
                    columnFamilyDescriptors.removeAt(columnFamilyDescriptors.lastIndex)
                }
            } catch (cleanupFailure: Throwable) {
                if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
            }
            for (descriptor in descriptors) {
                if (columnFamilyDescriptors.none { it === descriptor }) descriptor.getOptions().close()
            }
            throw failure
        } finally {
            if (!adopted) rocksdb_options_destroy(loaded)
        }
    }

    @Throws(RocksDBException::class)
    actual fun getLatestOptionsFileName(dbPath: String, env: Env): String {
        env.checkOwningHandle()
        val pointer = Unit.wrapWithNullErrorThrower { error ->
            rocksdb_optionsutil_get_latest_options_file_name(dbPath.checkedNativePath(), env.native, error)
        }
        return pointer?.let { name ->
            try {
                name.toKString()
            } finally {
                rocksdb_free(name)
            }
        }.orEmpty()
    }

    private fun ConfigOptions.checkedOptionsEnvironment(): Env {
        checkOwningHandle()
        return optionsEnvironment().also { it.checkOwningHandle() }
    }

    private fun ConfigOptions.hostOptionsEnvironment(): Env =
        checkedOptionsEnvironment().also { env ->
            if (!env.hasHostFileSystem()) {
                throw RocksDBException(
                    "Cannot inspect OPTIONS in this environment. Load a specific file with explicit callback configuration.",
                )
            }
        }

    private fun descriptorName(bundle: CPointer<rocksdb_loaded_cf_options_t>, index: Int): ByteArray = memScoped {
        val length = alloc<size_tVar>()
        requireNotNull(rocksdb_optionsutil_descriptor_name(bundle, index.asSizeT(), length.ptr)) {
            "RocksDB returned null column-family descriptor name at index $index."
        }.readBytes(sizeTToInt(length.value, "column family name"))
    }

    private fun copyDescriptor(
        bundle: CPointer<rocksdb_loaded_cf_options_t>,
        index: Int,
        name: ByteArray,
        stored: StoredColumnFamilyOptions?,
        inputStringsEscaped: Boolean,
    ): ColumnFamilyDescriptor {
        val options = requireNotNull(rocksdb_optionsutil_descriptor_options(bundle, index.asSizeT()))
        val copied = ColumnFamilyOptions.wrap(
            requireNotNull(rocksdb_options_create_copy(options)) { "Unable to copy column-family options." },
            owning = true,
        )
        return try {
            val comparator = stored?.comparator?.let { value ->
                if ('=' !in value) value
                else value.serializedOptionProperties()?.takeIf { it.size == 1 }?.get("id") ?: value
            }
            when (comparator) {
                null,
                BYTEWISE_COMPARATOR_NAME, REVERSE_BYTEWISE_COMPARATOR_NAME,
                "$BYTEWISE_COMPARATOR_NAME.u64ts", "$REVERSE_BYTEWISE_COMPARATOR_NAME.u64ts" -> Unit
                "rocksdb.java.BytewiseComparator" ->
                    BytewiseComparator(null).use(copied::setComparator)
                "rocksdb.java.ReverseBytewiseComparator" ->
                    ReverseBytewiseComparator(null).use(copied::setComparator)
                "rocksdb.java.IntComparator" ->
                    IntComparator(null).use(copied::setComparator)
                // RocksDB can successfully load OPTIONS while ignoring an unregistered comparator.
                else -> throw RocksDBException("Cannot restore stored comparator '${stored.comparator}' at column-family index $index.")
            }
            stored?.mergeOperator?.let {
                restoreMergeOperator(copied, it, inputStringsEscaped, stored.mergeOperatorKey == "merge_operator.id")
            }
            ColumnFamilyDescriptor(name, copied)
        } catch (failure: Throwable) {
            copied.close()
            throw failure
        }
    }

    private fun restoreMergeOperator(
        options: ColumnFamilyOptions,
        value: ByteArray,
        inputStringsEscaped: Boolean,
        explicitId: Boolean,
    ) {
        val name = value.decodeToString()
        when {
            name.isEmpty() || name == "nullptr" -> return
            explicitId -> options.setMergeOperatorName(name)
            name == "StringAppendOperator" || name == "StringAppendTESTOperator" ->
                throw RocksDBException("Cannot restore '$name' without an explicit delimiter.")
            name.startsWith(StringAppendOperator.PERSISTED_PREFIX) ||
                name.startsWith(StringAppendOperator.LEGACY_PREFIX) ->
                StringAppendOperator.fromPersistedName(name).use(options::setMergeOperator)
            else -> {
                // The engine can accept a stored delimiter while trimming decoded
                // edge whitespace or unescaping a backslash twice.
                StringAppendOperator.fromRegisteredOptionsValue(value, inputStringsEscaped, onlyIfLossy = true)?.let {
                    it.use(options::setMergeOperator)
                    return
                }
                // The options-file loader can silently omit an unregistered operator.
                // Ask RocksDB to resolve it independently, retaining the already loaded
                // configuration and its original delimiter bytes on success.
                val probe = requireNotNull(rocksdb_options_create()) { "Unable to validate the stored merge operator." }
                try {
                    wrapWithErrorThrower { error ->
                        value.usePointer { pointer ->
                            rocksdb_options_set_merge_operator_name(probe, pointer, value.size.asSizeT(), error)
                        }
                    }
                } catch (failure: RocksDBException) {
                    val properties = name.serializedOptionProperties()
                    val id = properties?.get("id")
                    if (properties?.size == 1 && (id == "" || id == "nullptr")) return
                    if (failure.getStatus()?.getCode() != StatusCode.InvalidArgument ||
                        (properties != null && properties.keys != setOf("id", "delimiter"))
                    ) throw failure
                    val operator = StringAppendOperator.fromRegisteredOptionsValue(value, inputStringsEscaped)
                        ?: throw failure
                    operator.use(options::setMergeOperator)
                } finally {
                    rocksdb_options_destroy(probe)
                }
            }
        }
    }

    private fun String.serializedOptionProperties(): Map<String, String>? =
        try {
            parsedLiveOptionValues(this, ignoreUnknown = false) {}
        } catch (_: IllegalArgumentException) {
            null
        }
}
