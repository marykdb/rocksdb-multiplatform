package maryk.rocksdb

import java.io.File
import java.io.IOException

actual object OptionsUtil {
    @Throws(RocksDBException::class)
    actual fun loadLatestOptions(
        configOptions: ConfigOptions,
        dbPath: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>
    ) {
        check(configOptions.isOwningHandle()) { "RocksDB config options are closed." }
        // RocksJava exposes the environment setter, but no getter or file reader for its Env.
        val filename = try {
            getLatestOptionsFileName(dbPath, getDefaultEnv())
        } catch (failure: RocksDBException) {
            throw cannotInspectOptions(dbPath, failure)
        }
        loadOptionsFromFile(configOptions, File(dbPath, filename).path, dbOptions, columnFamilyDescriptors)
    }

    @Throws(RocksDBException::class)
    actual fun loadLatestOptions(
        configOptions: ConfigOptions,
        dbPath: String,
        env: Env,
        configureColumnFamily: (ColumnFamilyDescriptor) -> Unit,
    ): LoadedOptions {
        val filename = getLatestOptionsFileName(dbPath, env)
        return loadOptionsFromFile(configOptions, "$dbPath/$filename", configureColumnFamily)
    }

    @Throws(RocksDBException::class)
    actual fun loadOptionsFromFile(
        configOptions: ConfigOptions,
        optionsFilePath: String,
        dbOptions: DBOptions,
        columnFamilyDescriptors: MutableList<ColumnFamilyDescriptor>
    ) {
        check(configOptions.isOwningHandle()) { "RocksDB config options are closed." }
        val hostFile = File(optionsFilePath)
        if (!hostFile.isFile) throw cannotInspectOptions(optionsFilePath)

        // Load both outputs from the exact bytes that passed validation, even if a
        // new version of the caller's OPTIONS file is published during the call.
        val bytes = checkedOptionsIo(optionsFilePath) { hostFile.readBytes() }
        val snapshot = checkedOptionsIo(optionsFilePath) { File.createTempFile("rocksdb-options-", ".tmp") }
        try {
            checkedOptionsIo(optionsFilePath) { snapshot.writeBytes(bytes) }
            val loadSnapshot = { options: DBOptions, descriptors: MutableList<ColumnFamilyDescriptor> ->
                org.rocksdb.OptionsUtil.loadOptionsFromFile(configOptions, snapshot.path, options, descriptors)
            }
            loadDescriptors(configOptions, dbOptions, columnFamilyDescriptors, prepare = { options, descriptors ->
                try {
                    loadSnapshot(options, descriptors)
                } catch (failure: RocksDBException) {
                    // A MemEnv can share the original path with a host database,
                    // but the environment cannot see the host snapshot.
                    if (snapshot.isOutsideEnvironment(failure)) {
                        throw cannotInspectOptions(optionsFilePath, failure)
                    }
                    throw failure
                }
                validateStoredOptions(bytes, optionsFilePath, descriptors.size)
            }, load = loadSnapshot)
        } finally {
            snapshot.delete()
        }
    }

    @Throws(RocksDBException::class)
    actual fun loadOptionsFromFile(
        configOptions: ConfigOptions,
        optionsFilePath: String,
        configureColumnFamily: (ColumnFamilyDescriptor) -> Unit,
    ): LoadedOptions {
        check(configOptions.isOwningHandle()) { "RocksDB config options are closed." }
        return loadOwnedOptions(configureColumnFamily) { options, descriptors ->
            org.rocksdb.OptionsUtil.loadOptionsFromFile(configOptions, optionsFilePath, options, descriptors)
        }
    }

    private fun File.isOutsideEnvironment(failure: RocksDBException): Boolean {
        val status = failure.getStatus()
        return isFile && (status?.getCode() == StatusCode.NotFound ||
            (status?.getCode() == StatusCode.IOError && failure.message == path))
    }

    private fun cannotInspectOptions(path: String, cause: RocksDBException? = null): RocksDBException =
        RocksDBException("Cannot inspect OPTIONS at '$path'. Load a specific file with explicit callback configuration.")
            .also { if (cause != null) it.initCause(cause) }

    private fun validateStoredOptions(bytes: ByteArray, path: String, descriptorCount: Int) {
        val stored = parseStoredColumnFamilyOptions(bytes, path, inspectComparators = false)
        if (stored.size != descriptorCount) {
            throw RocksDBException("Stored and loaded column-family counts differ in '$path'.")
        }
        for (family in stored) {
            family.mergeOperator?.decodeToString()?.let {
                checkStoredMergeOperator(it, family.mergeOperatorKey == "merge_operator.id")
            }
        }
    }

    @Throws(RocksDBException::class)
    actual fun getLatestOptionsFileName(dbPath: String, env: Env): String =
        org.rocksdb.OptionsUtil.getLatestOptionsFileName(dbPath, env)

    private fun loadDescriptors(
        config: ConfigOptions,
        dbOptions: DBOptions,
        output: MutableList<ColumnFamilyDescriptor>,
        prepare: ((DBOptions, MutableList<ColumnFamilyDescriptor>) -> Unit)? = null,
        load: (DBOptions, MutableList<ColumnFamilyDescriptor>) -> Unit,
    ) {
        check(dbOptions.isOwningHandle()) { "RocksDB DB options are closed." }
        val initialSize = output.size
        val loaded = mutableListOf<ColumnFamilyDescriptor>()
        try {
            DBOptions().use { (prepare ?: load)(it, loaded) }
            for (descriptor in loaded) {
                check(output.add(descriptor)) { "The output list rejected a column-family descriptor." }
            }

            check(config.isOwningHandle()) { "RocksDB config options are closed." }
            check(dbOptions.isOwningHandle()) { "RocksDB DB options are closed." }
            // RocksJava has no DBOptions assignment API. Reload after the list
            // has accepted every descriptor and dispose the redundant handles.
            val duplicates = mutableListOf<ColumnFamilyDescriptor>()
            try {
                load(dbOptions, duplicates)
            } finally {
                duplicates.forEach { it.getOptions().close() }
            }
        } catch (failure: Throwable) {
            try {
                while (output.size > initialSize) {
                    output.removeAt(output.lastIndex)
                }
            } catch (cleanupFailure: Throwable) {
                if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
            }
            for (descriptor in loaded) {
                if (output.none { it === descriptor }) {
                    try {
                        descriptor.getOptions().close()
                    } catch (cleanupFailure: Throwable) {
                        if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
                    }
                }
            }
            throw failure
        }
    }

    private inline fun <T> checkedOptionsIo(path: String, read: () -> T): T = try {
        read()
    } catch (failure: IOException) {
        throw RocksDBException("Cannot inspect the column-family options in '$path': ${failure.message}")
    }

    private fun checkStoredMergeOperator(value: String, explicitId: Boolean) {
        val properties = if (value.startsWith('{') || '=' in value) {
            try {
                parsedLiveOptionValues(value, ignoreUnknown = false, preserveScalarWhitespace = true) {}
            } catch (_: IllegalArgumentException) {
                throw RocksDBException("Cannot safely load a persisted merge operator on RocksJava.")
            }
        } else null
        val id = properties?.get("id")?.trim() ?: if (properties == null) value else null
        val portable = when (id) {
            "", "nullptr" -> properties == null || properties.size == 1
            "StringAppendOperator", "stringappend", "StringAppendTESTOperator", "stringappendtest" -> {
                // A missing delimiter can represent an empty delimiter omitted by
                // the serializer. RocksJava would silently substitute a comma.
                val delimiter = properties?.get("delimiter").orEmpty()
                val explicitAlias = properties == null && (id == "stringappend" || id == "stringappendtest")
                explicitId || explicitAlias || (properties?.keys == setOf("id", "delimiter") && delimiter.isNotEmpty() &&
                    delimiter.first() > ' ' && delimiter.last() > ' ' &&
                    !delimiter.startsWith("\\n") && !delimiter.startsWith("\\r") &&
                    !delimiter.endsWith("\\n") && !delimiter.endsWith("\\r") &&
                    "\\\\" !in delimiter && delimiter.none { it in ";{}" })
            }
            in registeredMergeOperatorNames -> properties == null || properties.size == 1
            else -> false
        }
        if (!portable) {
            throw RocksDBException("Cannot safely restore the stored merge operator '$id' on RocksJava.")
        }
    }

    // Registered operators in the pinned RocksJava and Android engines.
    private val registeredMergeOperatorNames = setOf(
        "MergeSortOperator", "sortlist", "BytesXOR", "bytesxor",
        "UInt64AddOperator", "uint64add", "MaxOperator", "max", "PutOperator", "put", "put_v1",
    )
}
