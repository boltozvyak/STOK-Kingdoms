import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Parent = observer/retrier, child = writer. No network, shared world or clock sleeps. */
public final class WebStatus {
    static final String STONE = "minecraft:cobblestone", ID = "web-take-1";
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void writer(Path file) throws Exception {
        var control = new BufferedReader(new InputStreamReader(System.in));
        Warehouse.submit(file, () -> {
            System.out.println("READY");
            check("GO".equals(control.readLine()), "expected GO");
            check(Warehouse.commit(file, ID, Warehouse.Action.TAKE, STONE, 1), "first TAKE");
            // Test-only signal. The application has not acknowledged the caller.
            System.out.println("COMMITTED");
            check("DROP".equals(control.readLine()), "expected DROP");
            Runtime.getRuntime().halt(73);
            return null;
        });
    }

    static void status(Path file, int n, Warehouse.Status expected) throws IOException {
        var actual = Warehouse.status(file, ID, Warehouse.Action.TAKE, STONE, n);
        check(actual == expected, "status " + n + ": " + actual);
    }

    private static void observe(Path file, Process child) throws Exception {
        try (var events = child.inputReader(); var commands = new PrintWriter(child.getOutputStream(), true)) {
            check("READY".equals(events.readLine()), "writer not ready");
            status(file, 1, Warehouse.Status.ABSENT);
            check(Warehouse.open(file).snapshot().available().get(STONE) == 320, "opening");
            commands.println("GO");
            check("COMMITTED".equals(events.readLine()), "missing commit");
            byte[] saved = Files.readAllBytes(file);
            status(file, 1, Warehouse.Status.CONFIRMED);
            status(file, 2, Warehouse.Status.CONFLICT);
            commands.println("DROP");
            check(child.waitFor(10, TimeUnit.SECONDS) && child.exitValue() == 73, "loss of reply");
            check(!Warehouse.commit(file, ID, Warehouse.Action.TAKE, STONE, 1), "duplicate");
            try {
                Warehouse.commit(file, ID, Warehouse.Action.TAKE, STONE, 2);
                throw new AssertionError("changed amount accepted");
            } catch (IllegalArgumentException expected) { /* different payload */ }
            var after = Warehouse.open(file).snapshot();
            check(after.available().get(STONE) == 319 && after.receipts().size() == 1, "balance");
            check(Arrays.equals(saved, Files.readAllBytes(file)), "status/retry mutated file");
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("writer")) {
            writer(Path.of(args[1]));
            return;
        }
        Path dir = Files.createTempDirectory("web-status-");
        Path file = dir.resolve("warehouse");
        Settlement.create(file, 320, 1000);
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-ea", "-Djava.io.tmpdir=" + dir, "-cp", System.getProperty("java.class.path"), WebStatus.class.getName(), "writer", file.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var pool = Executors.newSingleThreadExecutor()) {
            try {
                pool.submit(() -> { observe(file, child); return null; }).get(30, TimeUnit.SECONDS);
            } finally {
                if (child.isAlive()) child.destroyForcibly();
                check(child.waitFor(5, TimeUnit.SECONDS), "writer timeout");
            }
        }
        System.out.println("PASS W78 two JVMs ABSENT -> CONFIRMED / CONFLICT, halt=73, stock=319, receipts=1");
    }
}
