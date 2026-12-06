@file:OptIn(ExperimentalNativeApi::class, UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_mergeoperator_t
import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.*
import maryk.asSizeT
import maryk.sizeTToInt
import platform.posix.memcpy
import platform.posix.size_t
import platform.posix.size_tVar
import kotlin.concurrent.AtomicReference
import kotlin.experimental.ExperimentalNativeApi

private val fallbackMergeOperatorName: CPointer<ByteVar> = run {
    val nameBytes = "KotlinMergeOperator\u0000".encodeToByteArray()
    val mem = nativeHeap.allocArray<ByteVar>(nameBytes.size)
    nameBytes.usePinned { pinned ->
        memcpy(mem, pinned.addressOf(0), nameBytes.size.asSizeT())
    }
    mem
}
private val failedMergeResult = nativeHeap.allocArray<ByteVar>(1)

/**
 * Base (actual) merge operator implementation.
 *
 * This implementation now uses a persistent pinned name similar to AbstractComparator.
 */
actual abstract class MergeOperator internal constructor(deferAllocation: Boolean) : RocksObject() {
    constructor() : this(false)

    // Allocate and persist the operator's name on the native heap.
    private val pinnedName = AtomicReference<CPointer<ByteVar>?>(null)

    internal fun pinnedName(): CPointer<ByteVar> {
        pinnedName.value?.let { return it }
        val actualName = try {
            name()
        } catch (_: Throwable) {
            "KotlinMergeOperator"
        }
        // Append a null terminator.
        val nameBytes = (actualName + "\u0000").encodeToByteArray()
        val mem = nativeHeap.allocArray<ByteVar>(nameBytes.size)
        nameBytes.usePinned { pinned ->
            memcpy(mem, pinned.addressOf(0), nameBytes.size.asSizeT())
        }
        return if (pinnedName.compareAndSet(null, mem)) {
            mem
        } else {
            nativeHeap.free(mem.rawValue)
            requireNotNull(pinnedName.value) { "Merge operator name was cleared while being initialized." }
        }
    }

    private val nativeRef = lazy {
        // Create a stable reference to this instance so that C callbacks can find it.
        val stableRef = StableRef.create(this)
        try {
            rocksdb.rocksdb_mergeoperator_create(
                state = stableRef.asCPointer(),
                destructor = staticCFunction(::mergeOperatorDestructor),
                full_merge = staticCFunction(::fullMergeCallback),
                partial_merge = staticCFunction(::partialMergeCallback),
                delete_value = staticCFunction(::deleteValueCallback),
                name = staticCFunction(::mergeOperatorNameCallback)
            ) ?: error("Failed to create merge operator")
        } catch (throwable: Throwable) {
            stableRef.dispose()
            throw throwable
        }
    }

    val native: CPointer<rocksdb_mergeoperator_t>
        get() {
            if (!nativeRef.isInitialized()) checkOwningHandle()
            return nativeRef.value
        }

    init {
        if (!deferAllocation) {
            val _ = nativeRef.value
        }
    }

    override fun close() {
        if (tryClose()) {
            if (nativeRef.isInitialized()) rocksdb.rocksdb_mergeoperator_destroy(native)
            super.close()
        }
    }

    internal fun transferOwnershipToNative(): CPointer<rocksdb_mergeoperator_t> {
        checkOwningHandle()
        val handle = native
        check(disownHandle()) { "MergeOperator is already closed or registered." }
        return handle
    }

    internal fun destroyFromNative() {
        pinnedName.getAndSet(null)?.let { nativeHeap.free(it.rawValue) }
        tryCloseTransferred()
    }

    /**
     * Full merge: by default returns a copy of the last operand (or the existing value).
     */
    open fun fullMerge(
        key: CPointer<ByteVarOf<Byte>>?, keyLen: size_t,
        existingValue: CPointer<ByteVarOf<Byte>>?, existingValueLen: size_t,
        operands: CPointer<CPointerVarOf<CPointer<ByteVarOf<Byte>>>>?,
        operandsLengths: CPointer<size_tVar>?, numOperands: Int
    ): Pair<Boolean, Pair<CPointer<ByteVarOf<Byte>>?, size_t>> {
        if (numOperands > 0 && operands != null && operandsLengths != null) {
            val lastIndex = numOperands - 1
            val operandPtr = (operands + lastIndex)!!.pointed.value
                ?: return Pair(false, Pair(null, 0.asSizeT()))
            val operandLen = (operandsLengths + lastIndex)!!.pointed.value
            return Pair(true, Pair(copyMergeResult(operandPtr, operandLen, "merge operand"), operandLen))
        } else if (existingValue != null) {
            return Pair(true, Pair(copyMergeResult(existingValue, existingValueLen, "merge existing value"), existingValueLen))
        } else {
            return Pair(false, Pair(null, 0.asSizeT()))
        }
    }

    /**
     * Partial merge: by default returns a copy of the last operand.
     */
    open fun partialMerge(
        key: CPointer<ByteVarOf<Byte>>?, keyLen: size_t,
        operands: CPointer<CPointerVarOf<CPointer<ByteVarOf<Byte>>>>?,
        operandsLengths: CPointer<size_tVar>?, numOperands: Int
    ): Pair<Boolean, Pair<CPointer<ByteVarOf<Byte>>?, size_t>> {
        if (numOperands > 0 && operands != null && operandsLengths != null) {
            val lastIndex = numOperands - 1
            val operandPtr = (operands + lastIndex)!!.pointed.value
                ?: return Pair(false, Pair(null, 0.asSizeT()))
            val operandLen = (operandsLengths + lastIndex)!!.pointed.value
            return Pair(true, Pair(copyMergeResult(operandPtr, operandLen, "merge operand"), operandLen))
        } else {
            return Pair(false, Pair(null, 0.asSizeT()))
        }
    }

    /**
     * Returns the name of the merge operator.
     */
    open fun name(): String = "DefaultMergeOperator"

    /**
     * Called when the merge operator is being destroyed.
     * Default implementation does nothing.
     */
    open fun destructor() {
        // No instance state to clean up.
    }

    /**
     * Called to delete a previously-merged value.
     * Default implementation frees the native heap allocation.
     */
    open fun deleteValue(value: CPointer<ByteVarOf<Byte>>?, valueLen: size_t) {
        if (value != null) {
            nativeHeap.free(value)
        }
    }
}

internal fun MergeOperator.installOn(options: CPointer<rocksdb_options_t>) {
    if (this is StringAppendOperator) {
        installAppendOperator(options)
    } else {
        rocksdb.rocksdb_options_set_merge_operator(options, transferOwnershipToNative())
    }
}

actual fun Options.setUInt64AddMergeOperator(): Options {
    checkOwningHandle()
    rocksdb.rocksdb_options_set_uint64add_merge_operator(native)
    return this
}

actual fun ColumnFamilyOptions.setUInt64AddMergeOperator(): ColumnFamilyOptions {
    checkOwningHandle()
    rocksdb.rocksdb_options_set_uint64add_merge_operator(native)
    return this
}

// --- C Callback Implementations ---

private fun mergeOperatorDestructor(state: CPointer<out CPointed>?) {
    try {
        state?.asStableRef<MergeOperator>()?.let { stableRef ->
            try {
                stableRef.get().run {
                    try {
                        destructor()
                    } catch (_: Throwable) {
                    } finally {
                        destroyFromNative()
                    }
                }
            } finally {
                stableRef.dispose()
            }
        }
    } catch (_: Throwable) {
    }
}

private fun fullMergeCallback(
    state: CPointer<out CPointed>?,
    key: CPointer<ByteVarOf<Byte>>?, keyLen: size_t,
    existingValue: CPointer<ByteVarOf<Byte>>?, existingValueLen: size_t,
    operands: CPointer<CPointerVarOf<CPointer<ByteVarOf<Byte>>>>?,
    operandsLengths: CPointer<size_tVar>?, numOperands: Int,
    success: CPointer<UByteVarOf<UByte>>?, newValueLength: CPointer<size_tVar>?
): CPointer<ByteVarOf<Byte>>? {
    try {
        val instance = state?.asStableRef<MergeOperator>()?.get()
            ?: return failedMergeValue(success, newValueLength)
        val (succeeded, resultPair) = instance.fullMerge(
            key,
            keyLen,
            existingValue,
            existingValueLen,
            operands,
            operandsLengths,
            numOperands
        )
        val value = resultPair.first
        val valueLength = resultPair.second
        if (!succeeded || value == null) {
            if (value != null) {
                try {
                    instance.deleteValue(value, valueLength)
                } catch (_: Throwable) {
                }
            }
            return failedMergeValue(success, newValueLength)
        }
        success?.pointed?.value = 1u
        newValueLength?.pointed?.value = valueLength
        return value
    } catch (_: Throwable) {
        return failedMergeValue(success, newValueLength)
    }
}

private fun partialMergeCallback(
    state: CPointer<out CPointed>?,
    key: CPointer<ByteVarOf<Byte>>?, keyLen: size_t,
    operands: CPointer<CPointerVarOf<CPointer<ByteVarOf<Byte>>>>?,
    operandsLengths: CPointer<size_tVar>?, numOperands: Int,
    success: CPointer<UByteVarOf<UByte>>?, newValueLength: CPointer<size_tVar>?
): CPointer<ByteVarOf<Byte>>? {
    try {
        val instance = state?.asStableRef<MergeOperator>()?.get()
            ?: return failedMergeValue(success, newValueLength)
        val (succeeded, resultPair) = instance.partialMerge(
            key,
            keyLen,
            operands,
            operandsLengths,
            numOperands
        )
        val value = resultPair.first
        val valueLength = resultPair.second
        if (!succeeded || value == null) {
            if (value != null) {
                try {
                    instance.deleteValue(value, valueLength)
                } catch (_: Throwable) {
                }
            }
            return failedMergeValue(success, newValueLength)
        }
        success?.pointed?.value = 1u
        newValueLength?.pointed?.value = valueLength
        return value
    } catch (_: Throwable) {
        return failedMergeValue(success, newValueLength)
    }
}

private fun failedMergeValue(
    success: CPointer<UByteVarOf<UByte>>?,
    newValueLength: CPointer<size_tVar>?,
): CPointer<ByteVarOf<Byte>> {
    success?.pointed?.value = 0u
    newValueLength?.pointed?.value = 0.asSizeT()
    // The C adapter copies the result even on failure, so return a valid empty buffer.
    return failedMergeResult
}

internal fun copyMergeResult(
    source: CPointer<ByteVarOf<Byte>>,
    length: size_t,
    label: String,
): CPointer<ByteVar> {
    val lengthInt = sizeTToInt(length, label)
    val result = nativeHeap.allocArray<ByteVar>(if (lengthInt == 0) 1 else lengthInt)
    if (lengthInt > 0) {
        memcpy(result, source, length)
    }
    return result
}

// Updated callback: now simply returns the persistent pinnedName.
private fun mergeOperatorNameCallback(state: CPointer<out CPointed>?): CPointer<ByteVarOf<Byte>>? {
    return try {
        val instance = state?.asStableRef<MergeOperator>()?.get()
        instance?.pinnedName() ?: fallbackMergeOperatorName
    } catch (_: Throwable) {
        fallbackMergeOperatorName
    }
}

private fun deleteValueCallback(
    state: CPointer<out CPointed>?,
    value: CPointer<ByteVarOf<Byte>>?,
    valueLen: size_t
) {
    if (value == failedMergeResult) return
    try {
        state?.asStableRef<MergeOperator>()?.get()?.deleteValue(value, valueLen)
    } catch (_: Throwable) {
    }
}
