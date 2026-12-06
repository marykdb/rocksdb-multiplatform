package maryk.rocksdb

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

actual fun RocksDB.effectiveDBOptions(): Map<String, String> {
    check(isOwningHandle()) { "Database handle is closed or borrowed" }
    return effectiveOptionSnapshot(RocksJavaAccess.databaseOptions(nativeHandle), effectiveDBOptionKeys)
}

actual fun RocksDB.effectiveColumnFamilyOptions(columnFamilyHandle: ColumnFamilyHandle?): Map<String, String> {
    checkBufferDatabaseHandles(columnFamilyHandle)
    val familyNativeHandle = columnFamilyHandle?.takeUnless { it === getDefaultColumnFamily() }?.nativeHandle ?: 0L
    return effectiveOptionSnapshot(
        RocksJavaAccess.columnFamilyOptions(nativeHandle, familyNativeHandle),
        effectiveColumnFamilyOptionKeys,
    )
}

internal fun RocksDB.ownsColumnFamily(family: ColumnFamilyHandle): Boolean {
    val owner = RocksJavaAccess.ownerOf(family) ?: return false
    if (owner === this) return true
    if (this !is OptimisticTransactionDB || owner.isOwningHandle()) return false

    // RocksJava returns a separate borrowed RocksDB facade for the same base DB.
    return getBaseDB().use { base -> owner.nativeHandle == base.nativeHandle }
}

internal fun RocksDB.isBorrowedDefaultFamily(family: ColumnFamilyHandle): Boolean =
    family === getDefaultColumnFamily() && family.nativeHandle == RocksJavaAccess.defaultFamily(nativeHandle)

internal fun ColumnFamilyHandle.isLiveBorrowedDefaultFamily(): Boolean {
    val db = RocksJavaAccess.ownerOf(this) ?: return false
    return db.isOwningHandle() && db.isBorrowedDefaultFamily(this)
}

/**
 * The pinned Java binding exposes serialized options and the internal default-family
 * pointer through private JNI methods. An owning default handle from a named open
 * retains its pointer after close, so compare with the DB-owned pointer before
 * accepting a non-owning default handle.
 */
private object RocksJavaAccess {
    private val databaseMethod: Method by lazy {
        RocksDB::class.java.getDeclaredMethod("getDBOptions", java.lang.Long.TYPE).apply { isAccessible = true }
    }
    private val columnFamilyMethod: Method by lazy {
        RocksDB::class.java.getDeclaredMethod("getOptions", java.lang.Long.TYPE, java.lang.Long.TYPE)
            .apply { isAccessible = true }
    }
    private val defaultFamilyMethod: Method by lazy {
        RocksDB::class.java.getDeclaredMethod("getDefaultColumnFamily", java.lang.Long.TYPE)
            .apply { isAccessible = true }
    }
    private val columnFamilyOwner by lazy {
        ColumnFamilyHandle::class.java.declaredFields.single { it.type == RocksDB::class.java }
            .apply { isAccessible = true }
    }

    fun databaseOptions(databaseHandle: Long): String = invoke(databaseMethod, databaseHandle) as String
    fun columnFamilyOptions(databaseHandle: Long, familyHandle: Long): String =
        invoke(columnFamilyMethod, databaseHandle, familyHandle) as String
    fun defaultFamily(databaseHandle: Long): Long = invoke(defaultFamilyMethod, databaseHandle) as Long

    fun ownerOf(handle: ColumnFamilyHandle): RocksDB? = columnFamilyOwner.get(handle) as RocksDB?

    private fun invoke(method: Method, vararg handles: Long): Any = try {
        method.invoke(null, *handles.toTypedArray())
    } catch (error: InvocationTargetException) {
        throw error.cause ?: error
    }
}
