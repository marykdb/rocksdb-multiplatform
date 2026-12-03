package maryk.rocksdb

data class StatsCollectorInput(
    val statistics: Statistics,
    val callback: StatisticsCollectorCallback
)

interface StatisticsCollectorCallback {
    fun tickerCallback(tickerType: TickerType, tickerCount: Long)
    fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData)
}

expect class StatisticsCollector(
    statsCollectorInputList: List<StatsCollectorInput>,
    statsCollectionIntervalInMilliSeconds: Int
) {
    /** Starts collection when idle. After a callback failure stops collection, call this again to resume. */
    fun start()

    /**
     * Stops collection and waits up to [shutdownTimeout] milliseconds for the worker.
     * A call from the worker's own callback returns without waiting.
     */
    fun shutDown(shutdownTimeout: Int)
}
