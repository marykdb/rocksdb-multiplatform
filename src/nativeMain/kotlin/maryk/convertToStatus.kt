package maryk

import maryk.rocksdb.Status
import maryk.rocksdb.getStatusCode
import maryk.rocksdb.getStatusSubCode

private val statusPattern = Regex("""\[(\d+)\|(\d+)] ?(.*)""", RegexOption.DOT_MATCHES_ALL)

fun convertToStatus(error: String): Status? {
    val (code, subcode, message) = statusPattern.matchEntire(error)?.destructured ?: return null
    val statusCode = code.toUByteOrNull() ?: return null
    val statusSubCode = subcode.toUByteOrNull() ?: return null
    return Status(getStatusCode(statusCode.toByte()), getStatusSubCode(statusSubCode.toByte()), message)
}
