import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import maryk.rocksdb.BackupEngineKt;
import maryk.rocksdb.OpenRocksDBKt;
import maryk.rocksdb.StringAppendOperatorKt;
import maryk.rocksdb.util.ReverseBytewiseComparator;
import org.rocksdb.BackupEngineOptions;
import org.rocksdb.ColumnFamilyDescriptor;
import org.rocksdb.ColumnFamilyHandle;
import org.rocksdb.ColumnFamilyOptions;
import org.rocksdb.ComparatorOptions;
import org.rocksdb.DBOptions;
import org.rocksdb.Env;
import org.rocksdb.FlushOptions;
import org.rocksdb.RocksDB;
import org.rocksdb.WriteOptions;

// Run using the released 11.8.1.3 JVM artifact and its dependencies.
class GenerateUpgradeFixture {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Files.createDirectory(root.resolve("backup"));
        RocksDB.loadLibrary();
        try (var comparatorOptions = new ComparatorOptions();
             var reverse = new ReverseBytewiseComparator(comparatorOptions);
             var merge = StringAppendOperatorKt.portableStringAppendOperator(",");
             var defaults = new ColumnFamilyOptions();
             var named = new ColumnFamilyOptions().setComparator(reverse)
                 .setMergeOperator(merge).setDisableAutoCompactions(true);
             var options = new DBOptions().setCreateIfMissing(true).setCreateMissingColumnFamilies(true);
             var flush = new FlushOptions().setWaitForFlush(true);
             var sync = new WriteOptions().setSync(true)) {
            var descriptors = List.of(
                new ColumnFamilyDescriptor(RocksDB.DEFAULT_COLUMN_FAMILY, defaults),
                new ColumnFamilyDescriptor(new byte[] {-1, 0, 'a'}, named));
            var handles = new ArrayList<ColumnFamilyHandle>();
            try (var db = OpenRocksDBKt.openRocksDB(options, root.resolve("db").toString(), descriptors, handles)) {
                try {
                    db.put(new byte[] {0}, new byte[] {-1, 0});
                    db.put(new byte[] {-1}, new byte[] {1});
                    db.put(handles.get(1), new byte[] {0}, new byte[] {'a', 0});
                    db.put(handles.get(1), new byte[] {-1}, new byte[] {0, 1});
                    db.flush(flush, handles);
                    // Store the operand separately from the base value.
                    db.merge(handles.get(1), sync, new byte[] {0}, new byte[] {'b', -1});
                    try (var backupOptions = new BackupEngineOptions(root.resolve("backup").toString());
                         var backup = BackupEngineKt.openBackupEngine(Env.getDefault(), backupOptions)) {
                        backup.createNewBackup(db, false);
                    }
                } finally {
                    handles.forEach(ColumnFamilyHandle::close);
                }
            }
        }
    }
}
