import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;

class StorageRecoveryRunner {
    private static final long WORKER_TIMEOUT_SECONDS = 60;
    private static final Path UPGRADE_FIXTURE = Path.of("test", "fixtures", "upgrade-11.8.1.3.zip");
    private static final String[] CRASH_MODES = {
        "SYNCHRONOUS_WAL", "UNFLUSHED_WITHOUT_WAL", "ATOMIC_FLUSH_WITHOUT_WAL",
    };

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !(args[0].equals("jvm") || args[0].equals("native"))) {
            System.err.println("Usage: java test/StorageRecoveryRunner.java jvm <classpath> | native <test-executable>");
            System.exit(2);
        }

        String runtime = args[0];
        List<String> command = runtime.equals("jvm")
            ? List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", args[1], "maryk.rocksdb.StorageRecoveryWorkerKt")
            : List.of(Path.of(args[1]).toAbsolutePath().toString(),
                "--ktest_filter=maryk.rocksdb.StorageRecoveryWorkerTest.runScenario");

        Path root = Files.createTempDirectory("rocksdb-recovery-").toAbsolutePath();
        try {
            Path upgrade = Files.createDirectory(root.resolve("upgrade"));
            extractFixture(upgrade);
            runWorker(command, upgrade, "upgrade", "");
            System.out.println(runtime + ": reopened the 11.8.1.3 database and restored its backup");
            for (String mode : CRASH_MODES) {
                Path crash = Files.createDirectory(root.resolve(mode));
                runWorker(command, crash, "write", mode);
                runWorker(command, crash, "reopen", mode);
                System.out.println(runtime + ": verified recovery after killing the " + mode + " writer");
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    private static void extractFixture(Path root) throws IOException {
        try (var fixture = new ZipInputStream(Files.newInputStream(UPGRADE_FIXTURE))) {
            for (var entry = fixture.getNextEntry(); entry != null; entry = fixture.getNextEntry()) {
                Path destination = root.resolve(entry.getName()).normalize();
                if (!destination.startsWith(root)) {
                    throw new IOException("Fixture entry escapes extraction directory: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(fixture, destination);
                }
            }
        }
    }

    private static void runWorker(List<String> command, Path root, String phase, String mode) throws Exception {
        Path log = root.resolve(phase + ".log");
        var launcher = new ProcessBuilder(command)
            .directory(root.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
        var environment = launcher.environment();
        environment.put("ROCKSDB_STORAGE_RECOVERY_ROOT", root.toString());
        environment.put("ROCKSDB_STORAGE_RECOVERY_PHASE", phase);
        environment.put("ROCKSDB_STORAGE_RECOVERY_MODE", mode);

        Process worker = launcher.start();
        try {
            boolean writing = phase.equals("write");
            if (writing) {
                waitForBatch(worker, root.resolve("ready"));
                worker.destroyForcibly();
            }
            if (!worker.waitFor(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IOException("Timed out waiting for the worker to exit");
            }
            // On macOS and Linux a process killed by SIGKILL exits with status 128 + 9.
            if (worker.exitValue() != (writing ? 137 : 0)) {
                throw new IOException("Unexpected worker exit status " + worker.exitValue());
            }
            if (!writing && !Files.isDirectory(root.resolve("complete"))) {
                throw new IOException("The worker exited without completing the scenario");
            }
        } catch (Exception failure) {
            if (Files.size(log) > 0) {
                Files.copy(log, System.err);
            }
            throw new IOException("Storage recovery failed during " + phase + " " + mode, failure);
        } finally {
            if (worker.isAlive()) {
                worker.destroyForcibly();
                worker.waitFor(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    private static void waitForBatch(Process worker, Path ready) throws IOException, InterruptedException {
        long start = System.nanoTime();
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS)) {
            if (!worker.isAlive()) {
                throw new IOException("Writer exited before the kill with status " + worker.exitValue());
            }
            if (Files.isDirectory(ready)) {
                return;
            }
            Thread.sleep(20);
        }
        throw new IOException("Timed out waiting for the writer to acknowledge the batch");
    }
}
