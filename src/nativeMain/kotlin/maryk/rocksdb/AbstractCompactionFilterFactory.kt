package maryk.rocksdb

import cnames.structs.rocksdb_compactionfiltercontext_t
import cnames.structs.rocksdb_compactionfilter_t
import cnames.structs.rocksdb_compactionfilterfactory_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.staticCFunction
import maryk.toBoolean

private val fallbackCompactionFilterFactoryName =
    nativeHeap.allocArrayOf("KotlinCompactionFilterFactory\u0000".encodeToByteArray())

actual abstract class AbstractCompactionFilterFactory<T : AbstractCompactionFilter<*>> actual constructor() :
    RocksCallbackObject() {
    actual abstract fun name(): String

    actual abstract fun createCompactionFilter(context: AbstractCompactionFilterContext): T

    override fun close() = super.close()

    internal fun createNativeCopy(): CPointer<rocksdb_compactionfilterfactory_t> {
        checkOwningHandle()
        // The C options setter takes ownership of an independent factory each time.
        val registration = CompactionFilterFactoryRegistration(this)
        val ref = StableRef.create(registration)
        try {
            return rocksdb.rocksdb_compactionfilterfactory_create(
                state = ref.asCPointer(),
                destructor = staticCFunction(::compactionFilterFactoryDestructor),
                create_compaction_filter = staticCFunction(::createCompactionFilterCallback),
                name = staticCFunction(::compactionFilterFactoryNameCallback),
            ) ?: error("Unable to create RocksDB compaction filter factory")
        } catch (throwable: Throwable) {
            registration.close()
            ref.dispose()
            throw throwable
        }
    }
}

private class CompactionFilterFactoryRegistration(
    val factory: AbstractCompactionFilterFactory<*>,
) {
    private val pinnedName = lazy {
        nativeHeap.allocArrayOf((factory.name() + '\u0000').encodeToByteArray())
    }

    fun namePointer(): CPointer<ByteVar> = pinnedName.value

    fun close() {
        if (pinnedName.isInitialized()) nativeHeap.free(pinnedName.value.rawValue)
    }
}

private fun compactionFilterFactoryDestructor(state: COpaquePointer?) {
    try {
        state?.asStableRef<CompactionFilterFactoryRegistration>()?.let { stableRef ->
            try {
                stableRef.get().close()
            } finally {
                stableRef.dispose()
            }
        }
    } catch (_: Throwable) {
    }
}

private fun createCompactionFilterCallback(
    state: COpaquePointer?,
    context: CPointer<rocksdb_compactionfiltercontext_t>?,
): CPointer<rocksdb_compactionfilter_t>? {
    return try {
        val factory = state?.asStableRef<CompactionFilterFactoryRegistration>()?.get()?.factory
            ?: return null
        val fullCompaction = context?.let { rocksdb.rocksdb_compactionfiltercontext_is_full_compaction(it).toBoolean() } ?: false
        val manualCompaction = context?.let { rocksdb.rocksdb_compactionfiltercontext_is_manual_compaction(it).toBoolean() } ?: false
        val filter = factory.createCompactionFilter(AbstractCompactionFilterContext(fullCompaction, manualCompaction))
        filter.transferOwnershipToNative()
    } catch (_: Throwable) {
        null
    }
}

private fun compactionFilterFactoryNameCallback(state: COpaquePointer?): CPointer<ByteVar>? {
    return try {
        state?.asStableRef<CompactionFilterFactoryRegistration>()?.get()?.namePointer()
            ?: fallbackCompactionFilterFactoryName
    } catch (_: Throwable) {
        fallbackCompactionFilterFactoryName
    }
}
