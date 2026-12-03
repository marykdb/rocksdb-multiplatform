package maryk.rocksdb.util

import maryk.ByteBuffer
import maryk.rocksdb.AbstractComparator
import maryk.rocksdb.ComparatorOptions
import maryk.rocksdb.defaultComparatorOptions
import kotlin.math.min
import maryk.limit

/**
 * This is a common implementation of the C++
 * equivalent ReverseBytewiseComparatorImpl using [ByteBuffer]
 *
 * The performance of Comparators implemented in Java is always
 * less than their C++ counterparts due to the bridging overhead,
 * as such you likely don't want to use this apart from benchmarking
 * and you most likely instead wanted
 * [maryk.rocksdb.BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR]
 */
class ReverseBytewiseComparator(copt: ComparatorOptions?) : AbstractComparator(copt ?: defaultComparatorOptions()) {
    override fun name() = "rocksdb.java.ReverseBytewiseComparator"

    override fun compare(a: ByteBuffer, b: ByteBuffer): Int {
        return -BytewiseComparator.compare(a, b)
    }

    override fun findShortestSeparator(
        start: ByteBuffer,
        limit: ByteBuffer
    ) {
        val startPosition = start.position()
        val limitPosition = limit.position()
        // Find length of common prefix
        val minLength: Int = min(start.remaining(), limit.remaining())
        var diffIndex = 0
        while (diffIndex < minLength &&
            start[startPosition + diffIndex] == limit[limitPosition + diffIndex]
        ) {
            diffIndex++
        }
        require(diffIndex <= minLength)
        if (diffIndex == minLength) {
            // Do not shorten if one string is a prefix of the other
            //
            // We could handle cases like:
            //     V
            // A A 2 X Y
            // A A 2
            // in a similar way as BytewiseComparator::FindShortestSeparator().
            // We keep it simple by not implementing it. We can come back to it
            // later when needed.
        } else {
            val startByte: Int = start[startPosition + diffIndex].toInt() and 0xff
            val limitByte: Int = limit[limitPosition + diffIndex].toInt() and 0xff
            if (startByte > limitByte && diffIndex < start.remaining() - 1) {
                // Case like
                //     V
                // A A 3 A A
                // A A 1 B B
                //
                // or
                //     v
                // A A 2 A A
                // A A 1 B B
                // In this case "AA2" will be good.
                start.limit(startPosition + diffIndex + 1)
                require(BytewiseComparator.compare(start, limit) > 0)
            }
        }
    }
}
