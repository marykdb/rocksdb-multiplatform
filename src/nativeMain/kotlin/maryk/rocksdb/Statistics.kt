@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_options_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import kotlinx.cinterop.toKString
import maryk.asSizeT
import maryk.toByteArray
import maryk.toCheckedLong
import maryk.wrapWithErrorThrower
import platform.posix.size_tVar
import rocksdb.rocksdb_free
import rocksdb.rocksdb_options_get_statistics_level
import rocksdb.rocksdb_options_set_statistics_level
import rocksdb.rocksdb_options_statistics_get_and_reset_ticker_count
import rocksdb.rocksdb_options_statistics_get_histogram_data
import rocksdb.rocksdb_options_statistics_get_histogram_string
import rocksdb.rocksdb_options_statistics_get_string
import rocksdb.rocksdb_options_statistics_get_ticker_count
import rocksdb.rocksdb_options_statistics_set_histograms
import rocksdb.rocksdb_options_enable_statistics
import rocksdb.rocksdb_statistics_histogram_data_create
import rocksdb.rocksdb_statistics_histogram_data_destroy

actual class Statistics internal constructor(
    private var native: CPointer<rocksdb_options_t>?,
    private val enabledHistograms: Set<HistogramType>,
) : RocksObject() {
    actual constructor() : this(native = null, enabledHistograms = emptySet())

    constructor(enabledHistograms: Set<HistogramType>) : this(
        native = null,
        enabledHistograms = enabledHistograms
    )

    private var statsLevel: StatsLevel? = null
    private val attachmentGuard = NativeLifecycleGuard()
    private val clonedAttachments = mutableSetOf<CPointer<rocksdb_options_t>>()

    @OptIn(UnsafeNumber::class)
    internal fun connectWithNative(native: CPointer<rocksdb_options_t>) = attachmentGuard.withLock {
        checkOwningHandle()
        if (this.native == native || native in clonedAttachments) return@withLock
        this.native = null
        clonedAttachments.clear()
        rocksdb_options_enable_statistics(native)

        if (enabledHistograms.isNotEmpty()) {
            memScoped {
                val histogramArray = allocArray<UIntVar>(enabledHistograms.size)
                enabledHistograms.forEachIndexed { index, histogramType ->
                    histogramArray[index] = histogramType.value
                }
                rocksdb_options_statistics_set_histograms(
                    native,
                    histogramArray,
                    enabledHistograms.size.asSizeT()
                )
            }
        }

        statsLevel?.let { level ->
            rocksdb_options_set_statistics_level(native, level.value.toInt())
        }
        this.native = native
    }

    internal fun disconnectFromNative(native: CPointer<rocksdb_options_t>) = attachmentGuard.withLock {
        detachOptions(native)
    }

    // The engine copied its shared statistics pointer. Track each options handle
    // that can still service the Kotlin Statistics wrapper after a sibling closes.
    internal fun retainClonedAttachment(source: CPointer<rocksdb_options_t>, copy: CPointer<rocksdb_options_t>) =
        attachmentGuard.withLock {
            checkOwningHandle()
            check(native == source || source in clonedAttachments) {
                "Statistics was attached to unrelated options after it was configured on the source."
            }
            clonedAttachments.add(copy)
        }

    private fun detachOptions(options: CPointer<rocksdb_options_t>) {
        if (native == options) {
            val replacement = clonedAttachments.firstOrNull()
            native = replacement
            if (replacement != null) clonedAttachments.remove(replacement)
        } else {
            clonedAttachments.remove(options)
        }
    }

    internal fun <T> replaceOptions(
        options: CPointer<rocksdb_options_t>,
        replace: () -> T,
    ): T = attachmentGuard.withLock {
        // The loader overwrites the options' statistics pointer on success.
        // Keep readers out until the old attachment has been cleared.
        val result = replace()
        detachOptions(options)
        result
    }

    internal fun isAttachedToNative(): Boolean = attachmentGuard.withLock {
        isOwningHandle() && native != null
    }

    override fun close() = attachmentGuard.withLock {
        if (tryClose()) {
            native = null
            clonedAttachments.clear()
        }
    }

    actual fun statsLevel(): StatsLevel? = attachmentGuard.withLock {
        checkOwningHandle()
        native?.let { getStatsLevel(rocksdb_options_get_statistics_level(it).toUByte()) } ?: statsLevel
    }

    actual fun setStatsLevel(statsLevel: StatsLevel): Unit = attachmentGuard.withLock {
        checkOwningHandle()
        this.statsLevel = statsLevel
        native?.let { rocksdb_options_set_statistics_level(it, statsLevel.value.toInt()) }
    }

    actual fun getTickerCount(tickerType: TickerType): Long {
        return withNative {
            rocksdb_options_statistics_get_ticker_count(it, tickerType.checkedMetricId()).toCheckedLong("statistics ticker count")
        }
    }

    actual fun getAndResetTickerCount(tickerType: TickerType): Long {
        return withNative {
            rocksdb_options_statistics_get_and_reset_ticker_count(it, tickerType.checkedMetricId())
                .toCheckedLong("statistics ticker count")
        }
    }

    actual fun getHistogramData(histogramType: HistogramType): HistogramData {
        val metric = histogramType.checkedMetricId()
        val histogramData = requireNotNull(rocksdb_statistics_histogram_data_create()) {
            "RocksDB returned null statistics histogram data"
        }
        try {
            return withNative {
                rocksdb_options_statistics_get_histogram_data(it, metric, histogramData)
                HistogramData(
                    median = rocksdb.rocksdb_statistics_histogram_data_get_median(histogramData),
                    p95 = rocksdb.rocksdb_statistics_histogram_data_get_p95(histogramData),
                    p99 = rocksdb.rocksdb_statistics_histogram_data_get_p99(histogramData),
                    average = rocksdb.rocksdb_statistics_histogram_data_get_average(histogramData),
                    stdDev = rocksdb.rocksdb_statistics_histogram_data_get_std_dev(histogramData),
                    max = rocksdb.rocksdb_statistics_histogram_data_get_max(histogramData),
                    count = rocksdb.rocksdb_statistics_histogram_data_get_count(histogramData),
                    sum = rocksdb.rocksdb_statistics_histogram_data_get_sum(histogramData),
                    min = rocksdb.rocksdb_statistics_histogram_data_get_min(histogramData),
                )
            }
        } finally {
            rocksdb_statistics_histogram_data_destroy(histogramData)
        }
    }

    actual fun getHistogramString(histogramType: HistogramType): String {
        return withNative { attachedNative ->
            memScoped {
                val lengthVar = alloc<size_tVar>()
                val raw = rocksdb_options_statistics_get_histogram_string(
                    attachedNative,
                    histogramType.checkedMetricId(),
                    lengthVar.ptr
                )
                raw?.let {
                    try {
                        it.toByteArray(lengthVar.value).decodeToString()
                    } finally {
                        rocksdb_free(it)
                    }
                } ?: run {
                    check(lengthVar.value == 0.asSizeT()) {
                        "RocksDB returned null histogram string for ${lengthVar.value} bytes"
                    }
                    ""
                }
            }
        }
    }

    actual fun reset() = attachmentGuard.withLock {
        checkOwningHandle()
        val attached = native ?: return@withLock
        wrapWithErrorThrower { error ->
            rocksdb.rocksdb_options_statistics_reset(attached, error)
        }
    }

    actual override fun toString(): String {
        return withNative { attachedNative ->
            val raw = rocksdb_options_statistics_get_string(attachedNative)
            raw?.let {
                try {
                    it.toKString()
                } finally {
                    rocksdb_free(it)
                }
            } ?: ""
        }
    }

    private fun <T> withNative(block: (CPointer<rocksdb_options_t>) -> T): T = attachmentGuard.withLock {
        checkOwningHandle()
        block(checkNotNull(native) { "Statistics must be attached to Options before use" })
    }
}

actual fun createStatistics(enabledHistograms: Set<HistogramType>): Statistics =
    Statistics(enabledHistograms)

private fun TickerType.checkedMetricId(): UInt {
    require(this != TickerType.TICKER_ENUM_MAX) { "$this does not identify a ticker" }
    return value
}

private fun HistogramType.checkedMetricId(): UInt {
    require(this != HistogramType.HISTOGRAM_ENUM_MAX) { "$this does not identify a histogram" }
    return value
}
