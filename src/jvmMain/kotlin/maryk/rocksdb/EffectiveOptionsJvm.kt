package maryk.rocksdb

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

actual fun RocksDB.effectiveDBOptions(): Map<String, String> {
    check(isOwningHandle()) { "Database handle is closed or borrowed" }
    return effectiveOptionSnapshot(Jni1181OptionStrings.database(nativeHandle), effectiveDBOptionKeys)
}

actual fun RocksDB.effectiveColumnFamilyOptions(columnFamilyHandle: ColumnFamilyHandle?): Map<String, String> {
    check(isOwningHandle()) { "Database handle is closed or borrowed" }
    val familyNativeHandle = columnFamilyHandle?.let { family ->
        require(ownsColumnFamily(family)) {
            "Column family belongs to a different database."
        }
        if (family === getDefaultColumnFamily()) {
            0L
        } else {
            check(family.isOwningHandle()) { "Column family handle is closed" }
            family.nativeHandle
        }
    } ?: 0L
    return effectiveOptionSnapshot(
        Jni1181OptionStrings.columnFamily(nativeHandle, familyNativeHandle),
        effectiveColumnFamilyOptionKeys,
    )
}

private fun RocksDB.ownsColumnFamily(family: ColumnFamilyHandle): Boolean {
    val owner = Jni1181OptionStrings.ownerOf(family) ?: return false
    if (owner === this) return true
    if (this !is OptimisticTransactionDB || owner.isOwningHandle()) return false

    // RocksJava returns a separate borrowed RocksDB facade for the same base DB.
    return getBaseDB().use { base -> owner.nativeHandle == base.nativeHandle }
}

/**
 * These are the existing serialized-option JNI entry points in the pinned 11.8.1
 * artifacts. Bypass Java's mutable-option utility parser: it rejects the engine's
 * unsigned representation of the supported -2 compaction-age sentinel. Handles
 * come from the public RocksObject getter. The Java handle's database reference
 * is used to validate ownership before passing a family to JNI.
 */
private object Jni1181OptionStrings {
    private val databaseMethod: Method by lazy {
        RocksDB::class.java.getDeclaredMethod("getDBOptions", java.lang.Long.TYPE).apply { isAccessible = true }
    }
    private val columnFamilyMethod: Method by lazy {
        RocksDB::class.java.getDeclaredMethod("getOptions", java.lang.Long.TYPE, java.lang.Long.TYPE)
            .apply { isAccessible = true }
    }
    private val columnFamilyOwner by lazy {
        ColumnFamilyHandle::class.java.declaredFields.single { it.type == RocksDB::class.java }
            .apply { isAccessible = true }
    }

    fun database(databaseHandle: Long): String = invoke(databaseMethod, databaseHandle)
    fun columnFamily(databaseHandle: Long, familyHandle: Long): String =
        invoke(columnFamilyMethod, databaseHandle, familyHandle)

    fun ownerOf(handle: ColumnFamilyHandle): RocksDB? = columnFamilyOwner.get(handle) as RocksDB?

    private fun invoke(method: Method, vararg handles: Long): String = try {
        method.invoke(null, *handles.toTypedArray()) as String
    } catch (error: InvocationTargetException) {
        throw error.cause ?: error
    }
}
