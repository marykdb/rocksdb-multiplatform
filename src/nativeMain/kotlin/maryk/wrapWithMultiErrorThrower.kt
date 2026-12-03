package maryk

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CArrayPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import maryk.rocksdb.RocksDBException
import maryk.rocksdb.Status
import maryk.rocksdb.StatusCode
import rocksdb.rocksdb_free

fun <T : Any, R : Any> T.wrapWithMultiErrorThrower(
    numKeys: Int,
    runnable: T.(CArrayPointer<CPointerVar<ByteVar>>) -> R?
): R? = memScoped {
    // Allocate an array of pointers for `errs`
    val errsArray = allocArray<CPointerVar<ByteVar>>(numKeys)
    for (i in 0 until numKeys) {
        errsArray[i] = null
    }

    var thrown: Throwable? = null
    val result = try {
        runnable(errsArray)
    } catch (throwable: Throwable) {
        thrown = throwable
        null
    }

    var firstError: RocksDBException? = null
    for (i in 0 until numKeys) {
        val singleErrorPtr = errsArray[i]
        if (singleErrorPtr != null) {
            val errMsg = try {
                singleErrorPtr.toKString()
            } finally {
                rocksdb_free(singleErrorPtr)
                errsArray[i] = null
            }

            if (firstError == null) {
                firstError = RocksDBException(
                    errMsg,
                    convertToStatus(errMsg) ?: multiGetTextStatus(errMsg)
                )
            }
        }
    }

    firstError?.let { throw it }
    thrown?.let { throw it }

    return@memScoped result
}

private fun multiGetTextStatus(message: String): Status? {
    // The pinned C MultiGet APIs return Status::ToString(), without numeric codes.
    // Its prefix identifies the code. The optional subcode is indistinguishable from detail text.
    val endOfPrefix = message.indexOf(": ")
    if (endOfPrefix < 0) return null
    val code = when (message.substring(0, endOfPrefix)) {
        "NotFound" -> StatusCode.NotFound
        "Corruption" -> StatusCode.Corruption
        "Not implemented" -> StatusCode.NotSupported
        "Invalid argument" -> StatusCode.InvalidArgument
        "IO error" -> StatusCode.IOError
        "Merge in progress" -> StatusCode.MergeInProgress
        "Result incomplete" -> StatusCode.Incomplete
        "Shutdown in progress" -> StatusCode.ShutdownInProgress
        "Operation timed out" -> StatusCode.TimedOut
        "Operation aborted" -> StatusCode.Aborted
        "Resource busy" -> StatusCode.Busy
        "Operation expired" -> StatusCode.Expired
        "Operation failed. Try again." -> StatusCode.TryAgain
        "Compaction too large", "Column family dropped" -> StatusCode.Undefined
        else -> return null
    }
    return Status(code, null, message)
}
