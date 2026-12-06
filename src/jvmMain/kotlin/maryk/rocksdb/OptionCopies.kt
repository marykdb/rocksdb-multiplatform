package maryk.rocksdb

actual fun Options.copyOptions(): Options {
    check(isOwningHandle()) { "Options handle is closed." }
    return Options(this).also { copyCompressionOptionConfiguration(this, it) }
}

actual fun DBOptions.copyOptions(): DBOptions {
    check(isOwningHandle()) { "DB options handle is closed." }
    return DBOptions(this)
}

actual fun ColumnFamilyOptions.copyOptions(): ColumnFamilyOptions {
    check(isOwningHandle()) { "Column-family options handle is closed or borrowed." }
    return ColumnFamilyOptions(this).also { copyCompressionOptionConfiguration(this, it) }
}

actual fun WriteOptions.copyOptions(): WriteOptions {
    check(isOwningHandle()) { "Write options handle is closed or borrowed." }
    return WriteOptions(this)
}

actual fun ReadOptions.copyPortableOptions(): ReadOptions {
    check(isOwningHandle()) { "Read options handle is closed." }
    return ReadOptions(this)
}

actual fun ReadOptions.copyOptions(): ReadOptions = copyPortableOptions()
