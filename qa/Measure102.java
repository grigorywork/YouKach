import ru.youkach.app.*;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SplittableRandom;

/** Input and queue workloads. Every pair uses the same seed, data and class path except app classes. */
public class Measure102 {
    static String response(int count, SplittableRandom rng) {
        StringBuilder json = new StringBuilder("{\"title\":\"Видео\",\"duration\":75,\"thumbnail\":null,\"formats\":[");
        int[] qualities = {0, 144, 240, 360, 480, 720, 1080, 1440, 2160};
        String[] extensions = {"mp4","webm","mkv","mp4"};
        boolean sound = rng.nextBoolean();
        boolean separate = rng.nextBoolean();
        boolean portrait = rng.nextBoolean();
        for (int i=0; i<count; i++) {
            if (i>0) json.append(',');
            int height = qualities[rng.nextInt(qualities.length)];
            int width = height * 16 / 9;
            boolean audio = i>0 && separate && i%5==1;
            json.append("{\"format_id\":\"f").append(i)
                .append("\",\"width\":").append(portrait ? height:width)
                .append(",\"height\":").append(portrait ? width:height)
                .append(",\"acodec\":\"").append(audio||sound ? "aac":"none")
                .append("\",\"vcodec\":\"").append(audio?"none":rng.nextBoolean()?"avc1":"vp9")
                .append("\",\"ext\":\"").append(audio? (i%2==0?"m4a":"mp3"):extensions[rng.nextInt(4)])
                .append("\",\"filesize\":").append(rng.nextInt(80000000))
                .append(",\"url\":\"https://example.test/").append(i)
                .append("\",\"http_headers\":{\"X-Test\":\"sample\"},\"ignored\":[11,12,13]}");
        }
        return json.append("]}").toString();
    }

    public static void main(String[] args) throws Exception {
        int count=Integer.parseInt(args[0]), rounds=Integer.parseInt(args[1]);
        SplittableRandom rng=new SplittableRandom(Long.parseLong(args[2]));
        List<String> examples=Files.readAllLines(Path.of("app/src/test/resources/video-sites.tsv"));
        String[] in=new String[1000], expected=new String[in.length];
        for (int i=0;i<in.length;i++) {
            String[] fields=examples.get(rng.nextInt(examples.size())).split("\t");
            in[i]="Ролик "+i+" «"+fields[3]+"»";
            expected[i]=fields[2];
        }
        String[] data=new String[24];
        int nformats = count/100 + 5;
        for (int i=0;i<data.length;i++) data[i]=response(nformats,rng);
        List<Transfer> active=new ArrayList<>(), extra=new ArrayList<>();
        for (int i=0; i<count; i++) {
            String id="qa"+(100000000+i);
            Stage stage=i<2 ? Stage.FETCHING : i%5==0 ? Stage.FINISHED : Stage.WAIT;
            active.add(new Transfer(Links.WATCH+id,"Тест "+i, "auto",720,"mp4",0L,id,stage,-1,"",""));
        }
        for (int i=0; i<128; i++) {
            int k=rng.nextInt(count+count/4);
            extra.add(new Transfer(Links.WATCH+"qa"+(100000000+k),"Тест "+k,"auto",720,"mp4",0L,"add"+i,Stage.WAIT,-1,"",""));
        }
        System.out.println("{" + String.join(",",
            Measure.sample("media",()->{
                int sum=1;
                for (String line:data) {
                    Video v=MediaKt.parseVideo(Links.WATCH+"qa100000000",line);
                    if (v.getOptions().isEmpty()) throw new AssertionError("Missing video");
                    sum=31*sum+v.hashCode();
                }
                return sum;
            },6,rounds),
            Measure.sample("paste",()->{
                for (int i=0;i<in.length;i++) if (!expected[i].equals(Links.INSTANCE.extract(in[i])))
                    throw new AssertionError("URL "+i);
                return in.length;
            },6,rounds),
            Measure.sample("order",()->{
                List<Transfer> ordered=TransfersKt.displayOrder(active);
                if (ordered.size()!=active.size() || ordered.get(0)!=active.get(0)) throw new AssertionError("Order");
                return ordered.get(2).getId().hashCode() + ordered.get(count-1).getId().hashCode();
            },9,rounds*3),
            Measure.sample("queue",()->{
                var result=TransfersKt.queueAdditions(active,extra);
                int sum=1;
                for (Transfer t:result) sum=31*sum+t.getUrl().hashCode();
                return sum;
            },9,rounds*3)
        )+"}");
    }
}
