import ru.youkach.app.Catalog;
import ru.youkach.app.StorageKt;
import java.io.*;
import java.nio.file.Files;
import java.util.concurrent.*;
import kotlin.Unit;
import kotlinx.coroutines.ExecutorsKt;
import org.json.JSONObject;

/** Use the actual bounded Kotlin catalog channel and pending-file publisher on the JVM. */
public class HardCatalog {
    private int batches, largest, seen;
    private long firstNanos, started;
    private final CompletableFuture<Void> end = new CompletableFuture<>();

    private JSONObject stream(int unique) throws Exception {
        var feed = new Catalog("https://www.youtube.com/@sample");
        var executor = Executors.newSingleThreadExecutor();
        try (var ui = ExecutorsKt.from(executor)) {
            started = System.nanoTime();
            feed.follow(batch -> {
                if (batches++ == 0) firstNanos = System.nanoTime() - started;
                largest = Math.max(largest, batch.size());
                for (var entry : batch) {
                    if (!entry.getTitle().equals(Integer.toString(seen++))) {
                        end.completeExceptionally(new AssertionError("Wrong order at " + seen));
                    }
                }
                return Unit.INSTANCE;
            }, problem -> {
                if (problem == null) end.complete(null);
                else end.completeExceptionally(new AssertionError(problem));
                return Unit.INSTANCE;
            });
            feed.loadFrom$app_debug(ui, (emit, continuation) -> {
                for (int i = 0; i < unique; i++) {
                    var row = "{\"id\":\"qa" + (100_000_000 + i) + "\",\"title\":\"" + i + "\"}";
                    emit.invoke(row);
                    if (i % 5 == 0) emit.invoke(row);
                }
                return Unit.INSTANCE;
            });
            end.get(900, TimeUnit.SECONDS);
            var result = feed.getState().getValue();
            if (seen != unique || result.getLoading() || result.getVideos().size() != unique || largest > 512) {
                throw new AssertionError("Catalog lost, repeated or reordered entries");
            }
            return new JSONObject().put("unique", seen).put("rows", unique + (unique + 4) / 5)
                .put("batches", batches).put("max_batch", largest).put("order_verified", true)
                .put("first_batch_ms", firstNanos / 1_000_000)
                .put("elapsed_ms", (System.nanoTime() - started) / 1_000_000)
                .put("heap_limit_bytes", Runtime.getRuntime().maxMemory());
        } finally {
            feed.stop();
            executor.shutdownNow();
        }
    }

    private static class LimitedSink extends OutputStream {
        long accepted;
        final long limit;
        LimitedSink(long limit) { this.limit = limit; }
        public void write(int v) { throw new AssertionError("Single byte writes"); }
        public void write(byte[] buffer, int off, int len) throws IOException {
            if (accepted + len > limit) throw new IOException("ENOSPC");
            accepted += len;
        }
    }

    private static JSONObject largePublication() throws Exception {
        long size = 5L * 1024 * 1024 * 1024 + 103;
        long cap = (1L << 32) + 128 * 1024;
        var file = Files.createTempFile("yk-sparse", ".tmp");
        try {
            // A sparse source and a counting sink exercise long offsets without filling a device.
            try (var out = new RandomAccessFile(file.toFile(), "rw")) { out.setLength(size); }
            int[] counters = new int[2];
            var sink = new LimitedSink(cap);
            try {
                StorageKt.writePending(file.toFile(), size, () -> sink,
                    () -> { counters[0]++; return Unit.INSTANCE; }, () -> ++counters[1]);
                throw new AssertionError("Disk-full error ignored");
            } catch (Exception problem) {
                if (!(problem instanceof IOException) || !"ENOSPC".equals(problem.getMessage())) throw problem;
            }
            if (counters[0] != 1 || counters[1] != 0 || sink.accepted != cap)
                throw new AssertionError("Partial file exposed");
            var good = new LimitedSink(size);
            StorageKt.writePending(file.toFile(), size, () -> good,
                () -> { counters[0]++; return Unit.INSTANCE; }, () -> ++counters[1]);
            if (good.accepted != size || counters[1] != 1 || counters[0] != 1)
                throw new AssertionError("Retry failed");
            return new JSONObject().put("synthetic_disk_full_at", cap).put("rollbacks", counters[0])
                .put("partial_published", false).put("retry_bytes", good.accepted).put("publications", counters[1]);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(new JSONObject().put("catalog", new HardCatalog().stream(Integer.parseInt(args[0])))
            .put("sparse_copy", largePublication()).toString(2));
    }
}
