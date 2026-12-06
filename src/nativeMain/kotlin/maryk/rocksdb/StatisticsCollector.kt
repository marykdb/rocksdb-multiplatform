package maryk.rocksdb

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.concurrent.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.native.concurrent.ThreadLocal

@ThreadLocal
private var callbackJob: Job? = null

actual class StatisticsCollector actual constructor(
    statsCollectorInputList: List<StatsCollectorInput>,
    statsCollectionIntervalInMilliSeconds: Int
) {
    private val intervalMillis = statsCollectionIntervalInMilliSeconds.coerceAtLeast(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobRef = AtomicReference<Job?>(null)

    private val state: NativeCollectorState

    init {
        require(statsCollectorInputList.isNotEmpty()) { "Statistics collector inputs must not be empty" }
        val inputs = statsCollectorInputList.map { input ->
            check(input.statistics.isAttachedToNative()) {
                "Statistics must be attached to Options before starting collection"
            }
            NativeCollectorInput(input.statistics, input.callback)
        }
        state = NativeCollectorState(inputs, intervalMillis)
    }

    actual fun start() {
        if (jobRef.value != null) return
        val job = scope.launch(start = CoroutineStart.LAZY) { state.run() }
        if (!jobRef.compareAndSet(null, job)) {
            job.cancel()
            return
        }
        job.invokeOnCompletion {
            val _ = jobRef.compareAndSet(job, null)
        }
        job.start()
    }

    actual fun shutDown(shutdownTimeout: Int) {
        val job = jobRef.getAndSet(null) ?: return
        job.cancel()
        if (shutdownTimeout > 0 && callbackJob !== job) {
            runBlocking {
                withTimeoutOrNull(shutdownTimeout.toLong()) { job.join() }
            }
        }
    }
}

private class NativeCollectorState(
    private val inputs: List<NativeCollectorInput>,
    private val intervalMillis: Int,
) {
    suspend fun run() {
        val context = currentCoroutineContext()
        while (context.isActive) {
            val previousCallbackJob = callbackJob
            callbackJob = context[Job]
            try {
                if (!collectOnce(context)) return
            } finally {
                callbackJob = previousCallbackJob
            }
            if (intervalMillis > 0) {
                delay(intervalMillis.toLong())
            } else {
                yield()
            }
        }
    }

    private fun collectOnce(context: CoroutineContext): Boolean {
        for (input in inputs) {
            val statistics = input.statistics
            val callback = input.callback

            for (ticker in TickerType.entries) {
                if (ticker != TickerType.TICKER_ENUM_MAX) {
                    context.ensureActive()
                    val tickerValue = try {
                        statistics.getTickerCount(ticker)
                    } catch (_: IllegalStateException) {
                        return false
                    }
                    if (runCatching { callback.tickerCallback(ticker, tickerValue) }.isFailure) return false
                }
            }

            for (histogram in HistogramType.entries) {
                if (histogram != HistogramType.HISTOGRAM_ENUM_MAX) {
                    context.ensureActive()
                    val histogramData = try {
                        statistics.getHistogramData(histogram)
                    } catch (_: IllegalStateException) {
                        return false
                    }
                    if (runCatching { callback.histogramCallback(histogram, histogramData) }.isFailure) return false
                }
            }
        }
        return true
    }
}

private data class NativeCollectorInput(
    val statistics: Statistics,
    val callback: StatisticsCollectorCallback
)
