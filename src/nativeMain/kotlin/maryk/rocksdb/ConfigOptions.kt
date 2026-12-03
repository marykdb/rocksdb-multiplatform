@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package maryk.rocksdb

import cnames.structs.rocksdb_configoptions_t
import kotlinx.cinterop.CPointer
import maryk.toUByte
import rocksdb.rocksdb_configoptions_create
import rocksdb.rocksdb_configoptions_destroy
import rocksdb.rocksdb_configoptions_set_delimiter
import rocksdb.rocksdb_configoptions_set_env
import rocksdb.rocksdb_configoptions_set_ignore_unknown_options
import rocksdb.rocksdb_configoptions_set_input_strings_escaped
import rocksdb.rocksdb_configoptions_set_sanity_level

actual class ConfigOptions internal constructor(
    internal val native: CPointer<rocksdb_configoptions_t>,
) : RocksObject() {
    private var envRef: Env? = null
    internal var inputStringsEscaped: Boolean = true
        private set

    internal fun optionsEnvironment(): Env = envRef ?: getDefaultEnv()

    actual constructor() : this(
        requireNotNull(rocksdb_configoptions_create()) {
            "Unable to allocate RocksDB config options"
        }
    )

    override fun close() {
        if (tryClose()) {
            rocksdb_configoptions_destroy(native)
            envRef = null
            super.close()
        }
    }

    actual fun setDelimiter(delimiter: String): ConfigOptions {
        checkOwningHandle()
        rocksdb_configoptions_set_delimiter(native, delimiter)
        return this
    }

    actual fun setIgnoreUnknownOptions(ignore: Boolean): ConfigOptions {
        checkOwningHandle()
        rocksdb_configoptions_set_ignore_unknown_options(native, ignore.toUByte())
        return this
    }

    actual fun setEnv(env: Env): ConfigOptions {
        checkOwningHandle()
        env.checkOwningHandle()
        rocksdb_configoptions_set_env(native, env.native)
        envRef = env
        return this
    }

    actual fun setInputStringsEscaped(escaped: Boolean): ConfigOptions {
        checkOwningHandle()
        rocksdb_configoptions_set_input_strings_escaped(native, escaped.toUByte())
        inputStringsEscaped = escaped
        return this
    }

    actual fun setSanityLevel(level: SanityLevel): ConfigOptions {
        checkOwningHandle()
        rocksdb_configoptions_set_sanity_level(native, level.toNativeValue())
        return this
    }
}

private fun SanityLevel.toNativeValue(): UByte = when (this) {
    SanityLevel.NONE -> 0x01u
    SanityLevel.LOOSELY_COMPATIBLE -> 0x02u
    SanityLevel.EXACT_MATCH -> 0xFFu
}
