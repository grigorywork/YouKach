import ru.youkach.app.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** Synthetic playlist input for the production parser, task builder and queue. */
public class HardPlaylists {
    private static final String PLAYLIST = "https://www.youtube.com/playlist?list=PLyoukachQA";

    // Both probes create the same kind of tasks as the app's selection and feed-follow code.
    enum Format {
        VIDEO("video", 0, "mp4", "auto"),
        M4A("m4a", -1, "m4a", "audio"),
        MP3("mp3", -2, "mp3", "audio_mp3");

        final String label, extension, selector;
        final int limit;

        Format(String label, int limit, String extension, String selector) {
            this.label = label;
            this.limit = limit;
            this.extension = extension;
            this.selector = selector;
        }

        static Format selected() {
            return switch (System.getenv().getOrDefault("AUDIO_FORMAT", "")) {
                case "" -> VIDEO;
                case "m4a" -> M4A;
                case "mp3" -> MP3;
                default -> throw new IllegalArgumentException("Expected AUDIO_FORMAT=m4a, mp3 or empty");
            };
        }

        Transfer task(Entry entry) {
            var job = entry.task(limit, "YouKachQA");
            require(job.getUrl().equals(entry.getUrl()) && job.getTitle().equals(entry.getTitle()) &&
                    job.getFolder().equals("YouKachQA") && job.getStage() == Stage.WAIT &&
                    job.getExt().equals(extension) && job.isAudio() == (this != VIDEO) &&
                    job.getSelector().equals(selector), "Wrong output for " + label);
            return job;
        }
    }

    static long usedHeap() {
        var vm = Runtime.getRuntime();
        return vm.totalMemory() - vm.freeMemory();
    }

    // Replayed URLs always have fresh job IDs. This exercises URL/format deduplication
    // separately from the identical-ID replay below, in both single- and multi-item paths.
    static int checkFormats() {
        var entry = new Entry(Links.WATCH + id(0), "Тест 0", 30);
        var single = new ArrayList<Transfer>();
        var mixed = new ArrayList<Transfer>();
        for (var format : Format.values()) {
            var job = format.task(entry);
            require(TransfersKt.queueAdditions(single, List.of(job)).equals(List.of(job)),
                "A different format was suppressed");
            single.add(job);
            require(TransfersKt.queueAdditions(single, List.of(format.task(entry))).isEmpty(),
                "A single request repeated the same format");
            mixed.add(job);
            mixed.add(format.task(entry));
        }
        require(TransfersKt.queueAdditions(List.of(), mixed).equals(single), "Mixed formats lost order");
        require(TransfersKt.queueAdditions(single, mixed).isEmpty(), "Mixed replay added tasks");
        return single.size();
    }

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

    private static JSONObject playlist(int count, int batch, Format format) {
        require(count > 0 && batch > 0, "Expected positive playlist length and page size");
        require(Links.INSTANCE.collection(PLAYLIST), "Invalid playlist fixture");
        int formats = checkFormats();
        long start = System.nanoTime();
        int duplicates = 0, rejected = 0, pages = 0;
        var jobs = new ArrayList<Transfer>(count);
        var page = new ArrayList<Transfer>(batch);
        long maxPageNanos = 0, sampledHeap = 0;
        for (int i = 0; i < count; i++) {
            int number = duplicate(i) ? i - 1 : i;
            String value = malformed(i) ? "{invalid" :
                "{\"id\":\"" + id(number) + "\",\"title\":\"Тест " + number + "\",\"duration\":30" +
                    (hidden(i) ? ",\"availability\":\"private\"}" : "}");
            var entry = CatalogKt.parseEntry(value, PLAYLIST);
            if (malformed(i) || hidden(i)) {
                require(entry == null, "unavailable entry accepted");
                rejected++;
            } else {
                require(entry != null && entry.getFirst().equals("Плейлист"), "lost public playlist row");
                var actual = entry.getSecond();
                require(actual.getUrl().equals(Links.WATCH + id(number)) &&
                    actual.getTitle().equals("Тест " + number), "wrong address or title");
                if (duplicate(i)) duplicates++;
                page.add(format.task(actual));
            }
            if ((i + 1) % batch == 0 || i + 1 == count) {
                long addStart = System.nanoTime();
                jobs.addAll(TransfersKt.queueAdditions(jobs, page));
                maxPageNanos = Math.max(maxPageNanos, System.nanoTime() - addStart);
                require(jobs.size() == i + 1 - duplicates - rejected, "unexpected size after page " + pages);
                page.clear();
                pages++;
                sampledHeap = Math.max(sampledHeap, usedHeap());
            }
        }
        // Real history is newest first. The library must show the oldest waiting job first.
        Collections.reverse(jobs);
        long overviewStart = System.nanoTime();
        var overview = new QueueOverview(jobs);
        long overviewMicros = (System.nanoTime() - overviewStart) / 1000;
        require(overview.getJobs() == jobs && overview.getCount() == jobs.size() &&
            overview.getVisible().isEmpty() && overview.getRecent().isEmpty(), "Incorrect home summary");
        var displayed = TransfersKt.displayOrder(jobs);
        int next = 0;
        for (int i = 0; i < count; i++) {
            if (hidden(i) || malformed(i) || duplicate(i)) continue;
            require(displayed.get(next++).getUrl().equals(Links.WATCH + id(i)), "wrong item at row " + i);
        }
        require(next == displayed.size(), "extra items at end");
        // Replay an already accepted page and collide on both job ids and links.
        require(TransfersKt.queueAdditions(jobs, displayed.subList(0, Math.min(256, next))).isEmpty(),
            "a replay inserted duplicate jobs");
        // Force the large-queue, single-format page path for all three formats.
        int replaySize = Math.min(256, next);
        for (var target : Format.values()) {
            page.clear();
            for (var saved : displayed.subList(0, replaySize)) {
                var entry = new Entry(saved.getUrl(), saved.getTitle(), 30);
                page.add(target.task(entry));
                page.add(target.task(entry));
            }
            var added = TransfersKt.queueAdditions(jobs, page);
            require(added.size() == (target == format ? 0 : replaySize), "Wrong format replay count");
            for (int i = 0; i < added.size(); i++)
                require(added.get(i) == page.get(2 * i), "Reordered format replay");
        }
        return new JSONObject().put("source", "playlist").put("format", format.label)
            .put("formats_per_url", formats).put("replayed_urls", replaySize)
            .put("rows", count).put("batch", batch).put("pages", pages)
            .put("duplicates", duplicates).put("discarded", rejected).put("unique", next)
            .put("overview_us", overviewMicros).put("order_verified", true).put("repeat_insertions", 0)
            .put("first_title", displayed.get(0).getTitle()).put("last_title", displayed.get(next - 1).getTitle())
            .put("sampled_heap_bytes", Math.max(sampledHeap, usedHeap()))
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
        var report = playlist(count, batch, Format.selected()).put("progress", largeFiles())
            .put("heap_limit_bytes", Runtime.getRuntime().maxMemory());
        System.out.println(report.toString(2));
    }
}
