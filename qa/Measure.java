import ru.youkach.app.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.IntSupplier;
import java.lang.management.ManagementFactory;

/** Offline JVM profiles of the actual application classes. Deliberately excludes network and Android I/O. */
public class Measure {
    private static volatile int sink;
    private static final com.sun.management.ThreadMXBean memory =
        (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static String sample(String key, IntSupplier workload, int warmup, int repetitions) {
        for (int i = 0; i < warmup; i++) sink = workload.getAsInt();
        long[] times = new long[repetitions];
        long[] allocations = new long[repetitions];
        int expected = sink;
        for (int i = 0; i < repetitions; i++) {
            long initial = memory.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            sink = workload.getAsInt();
            times[i] = System.nanoTime() - start;
            allocations[i] = memory.getCurrentThreadAllocatedBytes() - initial;
            if (sink != expected) throw new AssertionError("Inconsistent " + key);
        }
        Arrays.sort(times);
        Arrays.sort(allocations);
        return String.format(Locale.ROOT,
             "\"%s\":{\"median_ms\":%.4f,\"median_bytes\":%d,\"result\":%d}",
             key,times[repetitions/2]/1e6,allocations[repetitions/2],sink);
    }

    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        int rounds = Integer.parseInt(args[1]);
        List<Transfer> active = new ArrayList<>();
        List<Transfer> extra = new ArrayList<>();
        String[] links = new String[count];
        String[] rows = new String[count];
        String[] titles = new String[count];
        for (int i = 0; i < count; i++) {
            String id = "qa"+Integer.toString(100000000+i);
            links[i] = "https://www.youtube.com/watch?v="+id;
            titles[i] = "Серия № "+i+" | Зима. Путешествия / Тест!";
            rows[i] = "{\"id\":\""+id+"\",\"title\":\"Тест "+i+"\",\"duration\":12,\"playlist_title\":\"Канал\"}";
            active.add(new Transfer(links[i],titles[i],"auto",720,"mp4",0L,id,
                i < 2 ? Stage.FETCHING : Stage.WAIT,-1,"",""));
        }
        for (int i = 0; i < 100; i++) extra.add(new Transfer(links[i],titles[i],"auto",720,
            "mp4",0L,"next"+i,Stage.WAIT,-1,"",""));
        System.out.println("{" + String.join(",",
            sample("parse_rows",()->{
                int n=0;
                for (String line: rows) if (CatalogKt.parseEntry(line)!=null) n++;
                if (n!=count) throw new AssertionError("Missing video");
                return n;
            },4,rounds),
            sample("parse_links",()->{
                int n=0;
                for (String url: links) if (url.equals(Links.INSTANCE.extract(url))) n++;
                if (n!=count) throw new AssertionError("Missing link");
                return n;
            },4,rounds),
            sample("file_names",()->{
                int n=0;
                for (String title: titles) n+=MediaKt.cleanName(title).length();
                return n;
            },4,rounds),
            sample("display_order",()->{
                List<Transfer> list=TransfersKt.displayOrder(active);
                if (list.size()!=count || list.get(2)!=active.get(count-1)) throw new AssertionError("Order");
                return list.size();
            },10,rounds*3),
            sample("add_duplicates",()->{
                List<Transfer> list=TransfersKt.queueAdditions(active,extra);
                if (!list.isEmpty()) throw new AssertionError("Duplicate");
                return list.size();
            },8,rounds*3)
        )+"}");
    }
}
