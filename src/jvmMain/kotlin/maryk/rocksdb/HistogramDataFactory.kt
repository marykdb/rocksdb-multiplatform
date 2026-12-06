package maryk.rocksdb

internal actual fun histogramData(
    median: Double, percentile95: Double, percentile99: Double, average: Double, standardDeviation: Double,
    max: Double, count: Long, sum: Long, min: Double,
): HistogramData = HistogramData(median, percentile95, percentile99, average, standardDeviation, max, count, sum, min)
