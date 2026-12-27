import ru.youkach.app.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** Deterministic stress of the Kotlin parser and queue, not a simulator of the queue. */
public class HardPlaylists {
    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static String id(int index) {
        return "qa" + (100_000_000 + index);
    }

    private static boolean duplicate(int i) {
        return i % 8 == 1;
    }

    private static boolean hidden(int i) {
        return i % 32 == 31;
    }

    private static boolean malformed(int i) {
        return i % 64 == 61;
    }

    private static JSONObject playlist(int count, int batch) {
        long start = System.nanoTime();
        int duplicates = 0, rejected = 0, pages = 0;
        var jobs = new ArrayList<Transfer>(count);
        var page = new ArrayList<Transfer>(batch);
        long maxPageNanos = 0;
        for (int i = 0; i < count; i++) {
            int number = duplicate(i) ? i - 1 : i;
            String value = malformed(i) ? "{invalid" :
                "{\"id\":\"" + id(number) + "\",\"title\":\"Тест " + number + "\",\"duration\":30" +
                    (hidden(i) ? ",\"availability\":\"private\"}" : "}");
            var entry = CatalogKt.parseEntry(value);
            if (malformed(i) || hidden(i)) {
                require(entry == null, "unavailable entry accepted");
                rejected++;
            } else {
                require(entry != null, "lost public row");
                var actual = entry.getSecond();
                require(actual.getUrl().equals(Links.WATCH + id(number)), "unexpected canonical address");
                if (duplicate(i)) duplicates++;
                page.add(new Transfer(actual.getUrl(), actual.getTitle(), "auto", 0, "mp4", 0L, id(i), Stage.WAIT));
            }
            if ((i + 1) % batch == 0 || i + 1 == count) {
                long addStart = System.nanoTime();
                jobs.addAll(TransfersKt.queueAdditions(jobs, page));
                maxPageNanos = Math.max(maxPageNanos, System.nanoTime() - addStart);
                require(jobs.size() == i + 1 - duplicates - rejected, "unexpected size after page " + pages);
                page.clear();
                pages++;
            }
        }
        // Real history is newest first. The library must show the oldest waiting job first.
        Collections.reverse(jobs);
        var displayed = TransfersKt.displayOrder(jobs);
        int next = 0;
        for (int i = 0; i < count; i++) {
            if (hidden(i) || malformed(i) || duplicate(i)) continue;
            require(displayed.get(next++).getId().equals(id(i)), "wrong item at row " + i);
        }
        require(next == displayed.size(), "extra items at end");
        // Replay an already accepted page and collide on both job ids and links.
        require(TransfersKt.queueAdditions(jobs, displayed.subList(0, Math.min(256, next))).isEmpty(),
            "a replay inserted duplicate jobs");
        return new JSONObject().put("rows", count).put("batch", batch).put("pages", pages)
            .put("duplicates", duplicates).put("discarded", rejected).put("unique", next)
            .put("order_verified", true).put("repeat_insertions", 0)
            .put("elapsed_ms", (System.nanoTime() - start) / 1_000_000)
            .put("slowest_queue_page_ms", maxPageNanos / 1_000_000);
    }

    private static JSONObject largeFiles() {
        long videoSize = 9_550_000_000L, audioSize = 250_000_000L, total = videoSize + audioSize;
        var url = Links.WATCH + id(1);
        String json = """
            {"title":"8K","formats":[
            {"format_id":"hd","width":1920,"height":1080,"ext":"mp4","vcodec":"avc1","acodec":"aac"},
            {"format_id":"uhd","width":7680,"height":4320,"ext":"mp4","vcodec":"av01","acodec":"none","filesize":9550000000},
            {"format_id":"a","ext":"m4a","vcodec":"none","acodec":"aac","filesize":250000000}]}
            """;
        var video = MediaKt.parseVideo(url, json);
        var best = video.preferred(0);
        require(best.getQuality() == 4320 && best.getBytes() == total && best.getSelector().equals("uhd+a"),
            "8K selection or 64-bit size failed");
        require(video.preferred(2160).getQuality() == 1080, "8K exceeds limit");
        var progress = new ProgressReader(new Transfer(url, "8K", best.getSelector(), 4320, "mp4", total));
        progress.accept("YKPLAN|2|" + total + "|NA");
        int prev = -1;
        int samples = 0;
        for (long n = 0; n < videoSize; n += 1_048_579L) {
            var state = progress.accept("YKBYTES|downloading|uhd|" + n + "|" + videoSize + "|NA|16000000");
            require(state.getDownloaded() == n && state.getTotal() == total && state.getPercent() >= prev,
                "invalid byte counter");
            prev = state.getPercent();
            samples++;
        }
        progress.accept("YKBYTES|finished|uhd|" + videoSize + "|" + videoSize + "|NA|NA");
        var both = progress.accept("YKBYTES|downloading|a|200000000|" + audioSize + "|NA|2100000");
        require(both.getDownloaded() == videoSize + 200000000L && both.getPercent() == 99,
            "progress reset at audio boundary");
        var merged = progress.accept("YKBYTES|finished|a|" + audioSize + "|" + audioSize + "|NA|NA");
        require(merged.getDownloaded() == total && merged.getMerging(), "merge lost a track");
        return new JSONObject().put("bytes", total).put("quality", best.getQuality())
            .put("samples", samples).put("monotonic", true).put("merging", true);
    }

    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        int batch = Integer.parseInt(args[1]);
        var report = playlist(count, batch).put("progress", largeFiles())
            .put("heap_limit_bytes", Runtime.getRuntime().maxMemory());
        System.out.println(report.toString(2));
    }
}
