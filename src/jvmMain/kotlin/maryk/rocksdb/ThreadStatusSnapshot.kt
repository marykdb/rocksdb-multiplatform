package maryk.rocksdb

actual fun Env.threadStatus(): List<ThreadStatusSnapshot> =
    getThreadList().map { status ->
        ThreadStatusSnapshot(
            threadId = status.threadId,
            threadType = ThreadStatusSnapshot.ThreadType.valueOf(status.threadType.name),
            dbName = status.dbName?.takeIf(String::isNotEmpty),
            columnFamilyName = status.cfName?.takeIf(String::isNotEmpty),
            operationType = ThreadStatusSnapshot.OperationType.valueOf(status.operationType.name),
            operationElapsedMicros = status.operationElapsedTime,
            operationStage = ThreadStatusSnapshot.OperationStage.valueOf(status.operationStage.name),
            operationProperties = status.operationProperties.toList(),
            stateType = ThreadStatusSnapshot.StateType.valueOf(status.stateType.name),
        )
    }
