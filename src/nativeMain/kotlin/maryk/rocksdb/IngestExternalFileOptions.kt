package maryk.rocksdb

import cnames.structs.rocksdb_ingestexternalfileoptions_t
import kotlinx.cinterop.CPointer
import maryk.toBoolean
import maryk.toUByte
import rocksdb.rocksdb_ingestexternalfileoptions_get_reject_too_old_file
import rocksdb.rocksdb_ingestexternalfileoptions_set_reject_too_old_file
import rocksdb.rocksdb_ingestexternalfileoptions_create
import rocksdb.rocksdb_ingestexternalfileoptions_destroy
import rocksdb.rocksdb_ingestexternalfileoptions_set_allow_blocking_flush
import rocksdb.rocksdb_ingestexternalfileoptions_set_allow_global_seqno
import rocksdb.rocksdb_ingestexternalfileoptions_set_ingest_behind
import rocksdb.rocksdb_ingestexternalfileoptions_set_move_files
import rocksdb.rocksdb_ingestexternalfileoptions_set_snapshot_consistency

actual class IngestExternalFileOptions actual constructor() : RocksObject() {
    actual constructor(
        moveFiles: Boolean,
        snapshotConsistency: Boolean,
        allowGlobalSeqNo: Boolean,
        allowBlockingFlush: Boolean,
    ) : this() {
        setMoveFiles(moveFiles)
        setSnapshotConsistency(snapshotConsistency)
        setAllowGlobalSeqNo(allowGlobalSeqNo)
        setAllowBlockingFlush(allowBlockingFlush)
    }

    internal val native: CPointer<rocksdb_ingestexternalfileoptions_t> =
        requireNotNull(rocksdb_ingestexternalfileoptions_create()) {
            "Unable to allocate ingest external file options"
        }

    private var moveFiles = false
    private var snapshotConsistency = true
    private var allowGlobalSeqNo = true
    private var allowBlockingFlush = true
    private var ingestBehind = false

    override fun close() {
        if (tryClose()) {
            rocksdb_ingestexternalfileoptions_destroy(native)
            super.close()
        }
    }

    actual fun setMoveFiles(moveFiles: Boolean): IngestExternalFileOptions {
        checkOwningHandle()
        rocksdb_ingestexternalfileoptions_set_move_files(native, moveFiles.toUByte())
        this.moveFiles = moveFiles
        return this
    }

    actual fun moveFiles(): Boolean {
        checkOwningHandle()
        return moveFiles
    }

    actual fun setSnapshotConsistency(snapshotConsistency: Boolean): IngestExternalFileOptions {
        checkOwningHandle()
        rocksdb_ingestexternalfileoptions_set_snapshot_consistency(native, snapshotConsistency.toUByte())
        this.snapshotConsistency = snapshotConsistency
        return this
    }

    actual fun snapshotConsistency(): Boolean {
        checkOwningHandle()
        return snapshotConsistency
    }

    actual fun setAllowGlobalSeqNo(allowGlobalSeqNo: Boolean): IngestExternalFileOptions {
        checkOwningHandle()
        rocksdb_ingestexternalfileoptions_set_allow_global_seqno(native, allowGlobalSeqNo.toUByte())
        this.allowGlobalSeqNo = allowGlobalSeqNo
        return this
    }

    actual fun allowGlobalSeqNo(): Boolean {
        checkOwningHandle()
        return allowGlobalSeqNo
    }

    actual fun setAllowBlockingFlush(allowBlockingFlush: Boolean): IngestExternalFileOptions {
        checkOwningHandle()
        rocksdb_ingestexternalfileoptions_set_allow_blocking_flush(native, allowBlockingFlush.toUByte())
        this.allowBlockingFlush = allowBlockingFlush
        return this
    }

    actual fun allowBlockingFlush(): Boolean {
        checkOwningHandle()
        return allowBlockingFlush
    }

    actual fun setIngestBehind(ingestBehind: Boolean): IngestExternalFileOptions {
        checkOwningHandle()
        rocksdb_ingestexternalfileoptions_set_ingest_behind(native, ingestBehind.toUByte())
        this.ingestBehind = ingestBehind
        return this
    }

    actual fun ingestBehind(): Boolean {
        checkOwningHandle()
        return ingestBehind
    }

    actual fun setRejectTooOldFile(rejectTooOldFile: Boolean): IngestExternalFileOptions {
        checkOwningHandle()
        rocksdb_ingestexternalfileoptions_set_reject_too_old_file(native, rejectTooOldFile.toUByte())
        return this
    }

    actual fun rejectTooOldFile(): Boolean {
        checkOwningHandle()
        return rocksdb_ingestexternalfileoptions_get_reject_too_old_file(native).toBoolean()
    }
}
