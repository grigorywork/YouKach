import kotlin.Unit;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import ru.youkach.app.*;
import java.util.LinkedHashSet;
import kotlin.jvm.functions.Function1;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

// Replay a public HTML page or flat playlist rows through the Android parsers.
public class PublicPageCheck {
    public static void main(String[] args) throws Exception {
        String source = args[0];
        String body = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        var links = new LinkedHashSet<String>();
        if (!source.equals(Links.INSTANCE.extract(source)) || !Links.INSTANCE.collection(source))
            throw new AssertionError("Invalid collection");
        Function1<String, Unit> validate = row -> {
            var item = CatalogKt.parseEntry(row, source);
            if (item == null) throw new AssertionError("Lost row");
            String url = item.getSecond().getUrl();
            if (Links.INSTANCE.collection(url) || !url.equals(Links.INSTANCE.extract(url)) || !links.add(url))
                throw new AssertionError("Invalid item");
            return Unit.INSTANCE;
        };
        boolean partial = false;
        if (args.length == 2 && args[1].equals("--rows")) {
            body.lines().filter(line -> !line.isBlank()).forEach(validate::invoke);
        } else {
            try {
                BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, continuation) ->
                    PublicCollections.INSTANCE.collect$app_debug(source, validate,
                        (url, c) -> url.equals(source) ? body : "", continuation));
            } catch (Exception problem) {
                if (!(problem instanceof UserProblem)) throw problem;
                partial = true;
            }
        }
        var result = new JSONObject().put("validated_rows", links.size()).put("partial_or_unavailable", partial);
        if (args.length == 2 && (args[1].equals("--sample") || args[1].equals("--rows")) && !links.isEmpty()) {
            // Only the invoking test process receives these two public page addresses.
            String[] ordered = links.toArray(String[]::new);
            result.append("candidates", ordered[0]);
            if (ordered.length > 1) result.append("candidates", ordered[ordered.length - 1]);
        }
        System.out.println(result);
    }
}
