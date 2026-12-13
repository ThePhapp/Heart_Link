import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;

/** Run with the PostgreSQL JDBC driver on the classpath against a disposable DB. */
class PairLockCost {
    public static void main(String[] args) throws Exception {
        String source = Files.readString(Path.of(args[1]));
        String optimized = source.split("\"\"\"")[1];
        try (Connection connection = DriverManager.getConnection(args[0], "postgres", "test");
             PreparedStatement previous = connection.prepareStatement("SHOW lock_timeout");
             PreparedStatement configure = connection.prepareStatement("SELECT set_config('lock_timeout', ?, true)");
             PreparedStatement lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(?)");
             PreparedStatement combined = connection.prepareStatement(optimized)) {
            connection.setAutoCommit(false);
            var cpu = ManagementFactory.getThreadMXBean();
            System.out.println("run,version,transactions,wall_ms,client_cpu_ms,lock_statements_per_transaction");
            for (int run = 0; run <= 3; run++) {
                for (int order = 0; order < 2; order++) {
                    boolean candidate = (order + run) % 2 == 0;
                    int iterations = run == 0 ? 1000 : 5000;
                    long start = System.nanoTime(), startCpu = cpu.getCurrentThreadCpuTime();
                    for (int index = 0; index < iterations; index++) {
                        if (candidate) {
                            combined.setString(1, "2s");
                            combined.setLong(2, 123456789L);
                            try (var result = combined.executeQuery()) { result.next(); }
                        } else {
                            String timeout;
                            try (var result = previous.executeQuery()) { result.next(); timeout = result.getString(1); }
                            configure.setString(1, "2s");
                            try (var result = configure.executeQuery()) { result.next(); }
                            lock.setLong(1, 123456789L);
                            try (var result = lock.executeQuery()) { result.next(); }
                            configure.setString(1, timeout);
                            try (var result = configure.executeQuery()) { result.next(); }
                        }
                        connection.commit();
                    }
                    if (run > 0) System.out.printf(java.util.Locale.ROOT, "%d,%s,%d,%.3f,%.3f,%d%n", run,
                            candidate ? "candidate" : "main", iterations,
                            (System.nanoTime() - start) / 1e6,
                            (cpu.getCurrentThreadCpuTime() - startCpu) / 1e6, candidate ? 1 : 4);
                }
            }
        }
    }
}
