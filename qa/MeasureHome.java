import ru.youkach.app.*;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/** Verify the three rows against an independent oracle for dense and sparse histories. */
public class MeasureHome {
    static int check(List<Transfer> list, List<Transfer> expected, int iterations) {
        int hash = 17;
        for (int i=0; i<iterations; i++) {
            var rows = TransfersKt.recentVideos(list, false);
            if (!rows.equals(expected)) throw new AssertionError("Wrong order or missing file");
            hash = 31*hash + rows.size();
            if (!rows.isEmpty()) hash += rows.get(0).getId().hashCode();
        }
        return hash;
    }

    public static void main(String[] args) {
        int count=Integer.parseInt(args[0]), rounds=Integer.parseInt(args[1]);
        var rng = new SplittableRandom(Long.parseLong(args[2]));
        var waiting = new ArrayList<Transfer>(count);
        var history = new ArrayList<Transfer>(count);
        var expected = new ArrayList<Transfer>(3);
        for (int i=0;i<count;i++) {
            var stage = rng.nextBoolean() ? Stage.WAIT : Stage.CANCELED;
            var id = String.valueOf(i+1);
            String link = "https://vkvideo.ru/video-9_"+id;
            var pending = new Transfer(link, id, "auto", 0, "mp4", 0, id, stage);
            waiting.add(pending);
            if (rng.nextInt(5)==0) {
                String uri = rng.nextBoolean() ? "" : "content://media/external/downloads/"+id;
                var video = new Transfer(link, id, "auto", 720, "mp4", 8000, id, Stage.FINISHED, uri);
                history.add(video);
                if (!uri.isEmpty() && expected.size()<3) expected.add(video);
            } else history.add(pending);
        }
        var sparse = new ArrayList<>(waiting);
        sparse.addAll(expected);
        int loops = Math.max(10, 500000/count);
        System.out.println("{" + String.join(",",
            Measure.sample("recent", () -> check(history, expected, 1000), 15, rounds),
            Measure.sample("after_queue", () -> check(sparse, expected, loops), 10, rounds),
            Measure.sample("no_saved", () -> check(waiting, List.of(), loops), 10, rounds)
        ) + "}");
    }
}
