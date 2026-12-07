package maryk.rocksdb

/** Creates a histogram value from application-provided measurements. */
internal fun createHistogramData(
    median: Double,
    percentile95: Double,
    percentile99: Double,
    average: Double,
    standardDeviation: Double,
    max: Double = 0.0,
    count: Long = 0,
    sum: Long = 0,
    min: Double = 0.0,
): HistogramData {
    require(count >= 0 && sum >= 0) { "Histogram count and sum must be nonnegative." }
    return histogramData(median, percentile95, percentile99, average, standardDeviation, max, count, sum, min)
}

internal expect fun histogramData(
    median: Double,
    percentile95: Double,
    percentile99: Double,
    average: Double,
    standardDeviation: Double,
    max: Double,
    count: Long,
    sum: Long,
    min: Double,
): HistogramData
