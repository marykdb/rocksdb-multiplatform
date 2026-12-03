package maryk.rocksdb

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

actual class StatisticsCollector actual constructor(
    private val statsCollectorInputList: List<StatsCollectorInput>,
    statsCollectionIntervalInMilliSeconds: Int
) {
    private val intervalMillis = statsCollectionIntervalInMilliSeconds.coerceAtLeast(0)
    private val lifecycleLock = Any()
    private val callbackWorker = ThreadLocal<ScheduledExecutorService>()
    private var executor: ScheduledExecutorService? = null

    actual fun start() {
        synchronized(lifecycleLock) {
            if (executor != null) return
            val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "RocksDB-StatisticsCollector").apply { isDaemon = true }
            }
            try {
                if (intervalMillis == 0) {
                    worker.submit { collectContinuously(worker) }
                } else {
                    worker.scheduleAtFixedRate(
                        { collectOnce(worker) },
                        0L,
                        intervalMillis.toLong(),
                        TimeUnit.MILLISECONDS
                    )
                }
            } catch (failure: Throwable) {
                worker.shutdownNow()
                throw failure
            }
            executor = worker
        }
    }

    actual fun shutDown(shutdownTimeout: Int) {
        val worker = synchronized(lifecycleLock) {
            val active = executor ?: return
            if (callbackWorker.get() === active) active.shutdown() else active.shutdownNow()
            executor = null
            active
        }
        if (shutdownTimeout > 0 && callbackWorker.get() !== worker) {
            worker.awaitTermination(shutdownTimeout.toLong(), TimeUnit.MILLISECONDS)
        }
    }

    private fun collectContinuously(worker: ScheduledExecutorService) {
        while (worker.isCollecting()) {
            collectOnce(worker)
            Thread.yield()
        }
    }

    private fun ScheduledExecutorService.isCollecting() = !isShutdown && !Thread.currentThread().isInterrupted

    private fun collectOnce(worker: ScheduledExecutorService) {
        callbackWorker.set(worker)
        try {
            for (input in statsCollectorInputList) {
                val statistics = input.statistics
                val callback = input.callback

                for (ticker in TickerType.entries) {
                    if (ticker != TickerType.TICKER_ENUM_MAX) {
                        if (!worker.isCollecting()) return
                        val tickerValue = statistics.getTickerCount(ticker)
                        callback.tickerCallback(ticker, tickerValue)
                    }
                }

                for (histogram in HistogramType.entries) {
                    if (histogram != HistogramType.HISTOGRAM_ENUM_MAX) {
                        if (!worker.isCollecting()) return
                        val histogramData = statistics.getHistogramData(histogram)
                        callback.histogramCallback(histogram, histogramData)
                    }
                }
            }
        } catch (failure: Throwable) {
            synchronized(lifecycleLock) {
                worker.shutdown()
                if (executor === worker) executor = null
            }
            throw failure
        } finally {
            callbackWorker.remove()
        }
    }
}
