package ru.youkach.app

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** Read only public video cards. Never follow redirects, JS actions or speculative API URLs. */
internal object PublicCollections {
    private const val OK = "https://ok.ru/"
    private const val MAIL = "https://my.mail.ru/"
    private const val DZEN = "https://dzen.ru/"
    private const val MAX_BYTES = 3 * 1024 * 1024
    private const val MAX_PAGES = 10
    private const val MAX_ROWS = 1000
    private const val PARTIAL = "Площадка показала только часть списка. Доступны ролики с открытых страниц."
    const val VK_PARTIAL = "Плейлист ВК · открытая часть"
    const val VK_EMPTY = "ВК не вернул список роликов. Проверьте, открывается ли плейлист без входа, или вставьте ссылку на отдельное видео."
    private const val VK_DENIED = "Запрос списка ВК отклонён. Проверьте доступ к плейлисту или повторите позже."
    private const val VK_LIMIT = "ВК ограничил число запросов. Повторите позже."
    private val httpFailure = Regex("""\b(?:http(?: error)?\s+|failed:\s*)(403|429)\b""")
    private val ok = Regex("""(?:video/[cg][1-9][0-9]{0,19}|(?:group|profile)/[1-9][0-9]{0,19}/video)""")
    private val mail = Regex("""(?:mail|inbox|list|bk|corp|v|community)/[A-Za-z0-9_-][A-Za-z0-9_.-]{0,99}/video(?:/[A-Za-z0-9_-][A-Za-z0-9_.-]{0,149})?""")
    private val dzen = Regex("""(?:playlist|collection)/(?:[a-z0-9-]{1,140}-)?[a-f0-9]{24}""")

    private fun mailPath(path: String) = mail.matches(path) && !path.endsWith(".html", true) &&
        !path.endsWith("/embed") && ".." !in path

    private fun URI.webHost(): String? {
        if (!scheme.equals("https", true) && !scheme.equals("http", true)) return null
        if (host == null || !host.equals(rawAuthority, true)) return null
        return host.lowercase(Locale.ROOT).removePrefix("www.")
    }

    fun canonical(uri: URI, host: String): String? {
        if (host != uri.webHost() || uri.rawPath.length > 512) return null
        val path = uri.rawPath.removePrefix("/").removeSuffix("/")
        return when (host) {
            "ok.ru", "m.ok.ru", "odnoklassniki.ru", "m.odnoklassniki.ru" ->
                if (ok.matches(path)) OK + path else null
            "my.mail.ru", "m.my.mail.ru" -> if (mailPath(path)) MAIL + path else null
            "dzen.ru", "m.dzen.ru", "zen.yandex.ru" -> if (dzen.matches(path)) DZEN + path else null
            else -> null
        }
    }

    fun handles(url: String): Boolean = when {
        url.startsWith(OK) -> ok.matches(url.removePrefix(OK))
        url.startsWith(MAIL) -> mailPath(url.removePrefix(MAIL))
        url.startsWith(DZEN) -> dzen.matches(url.removePrefix(DZEN))
        else -> false
    }

    fun isPlaylist(url: String): Boolean = handles(url) &&
        (url.startsWith(DZEN) || url.startsWith(OK + "video/c") || url.startsWith(MAIL) && url.removePrefix(MAIL).count { it == '/' } == 3)

    fun entryUrl(source: String, candidate: String?): String? {
        if ((!handles(source) && !source.startsWith(VkLinks.PLAYLIST)) || candidate.isNullOrBlank() || candidate.length > Links.INPUT_LIMIT) return null
        val link = runCatching { URI(candidate) }.getOrNull() ?: return null
        val uri = if (link.isAbsolute) link else {
            if (link.rawAuthority != null || !link.rawPath.startsWith('/') || link.normalize() != link) return null
            URI(source).resolve(link)
        }
        val host = uri.webHost() ?: return null
        if (source.startsWith(VkLinks.PLAYLIST)) return VkLinks.playlistCard(source, uri)
        if (canonical(uri, host) != null) return null
        val url = VideoSites.canonical(uri, host) ?: return null
        return when {
            source.startsWith(OK) -> url.takeIf { it.startsWith(OK + "video/") }
            source.startsWith(MAIL) -> url.takeIf { it.startsWith("$source/") }
            else -> url.takeIf { it.startsWith(DZEN + "video/watch/") }
        }
    }

    private val tag = Regex("""(?i)<(a|link|script|h1|h3|title)\b[^<>]{0,4096}>""")
    private val attribute = Regex("""(?i)\s([a-z-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val numberPage = Regex("""page=[1-9][0-9]{0,5}""")
    private val json by lazy { JsonFactory() }

    private fun decode(text: String) = text.replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private class Page(val source: String) {
        val rows = linkedMapOf<String, String>()
        var name = ""
        var next: String? = null
        var limited = false

        fun add(candidate: String?, title: String?) {
            val url = entryUrl(source, candidate) ?: return
            if (rows.size >= MAX_ROWS && url !in rows) {
                limited = true
                return
            }
            if (rows[url].isNullOrEmpty()) rows[url] = displayTitle(title.orEmpty().trim())
        }

        // Accept an explicit rel=next link only on the exact same HTTPS resource.
        fun continuation(href: String) {
            val target = when {
                href.startsWith('?') -> source + href
                href.startsWith('/') -> "https://" + URI(source).host + href
                else -> href
            }
            if (!target.startsWith("$source?") || !numberPage.matches(target.substringAfter('?'))) limited = true
            else next = target
        }
    }

    /** The public Mail.ru profile and album pages publish a JSON sp-video__page-config block. */
    private fun Page.mailRows(block: String) {
        var count = 0
        json.createParser(block).use { parser ->
            if (parser.nextToken() != JsonToken.START_OBJECT) return
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                val field = parser.currentName()
                if (parser.nextToken() == JsonToken.START_OBJECT && field == "videos") {
                    while (parser.nextToken() == JsonToken.FIELD_NAME) {
                        val key = parser.currentName()
                        if (parser.nextToken() == JsonToken.START_ARRAY && key == "items") {
                            while (parser.nextToken() == JsonToken.START_OBJECT) {
                                count++
                                mailRow(parser)
                            }
                        } else parser.skipChildren()
                    }
                } else parser.skipChildren()
            }
        }
        // A full first batch can require client-side loading, with no public next link.
        if (count >= 50) limited = true
    }

    private fun Page.mailRow(parser: JsonParser) {
        var url: String? = null
        var title: String? = null
        var empty = false
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            val key = parser.currentName()
            parser.nextToken()
            when (key) {
                "UrlHtml" -> url = parser.valueAsString
                "Title" -> title = parser.valueAsString
                "Empty" -> empty = parser.valueAsBoolean || parser.valueAsString == "1"
            }
            parser.skipChildren()
        }
        if (!empty) add(url, title)
    }

    private suspend fun parse(source: String, html: String): Page {
        val page = Page(source)
        var skipUntil = 0
        var okCard: String? = null
        for (match in tag.findAll(html)) {
            currentCoroutineContext().ensureActive()
            if (match.range.first < skipUntil) continue
            val start = match.range.last + 1
            val attrs = attribute.findAll(match.value).associate {
                it.groupValues[1].lowercase(Locale.ROOT) to decode(it.groups[2]?.value ?: it.groupValues[3])
            }
            val kind = match.groupValues[1].lowercase(Locale.ROOT)
            val classes = attrs["class"].orEmpty().split(' ')
            if (kind == "script") {
                val end = html.indexOf("</script", start, ignoreCase = true)
                if (end < 0) break
                skipUntil = end
                if (source.startsWith(MAIL) && "sp-video__page-config" in classes) {
                    try {
                        page.mailRows(html.substring(start, end))
                    } catch (_: IOException) {
                        throw UserProblem("Не удалось прочитать список видео Mail.ru.")
                    }
                }
                continue
            }
            val label = decode(html.substring(start, minOf(html.length, start + 256)).substringBefore('<').trim())
            if ((kind == "title" && page.name.isBlank()) || "album-info_name" in classes ||
                "sp-video__user__title" in classes) page.name = displayTitle(label)
            val href = attrs["href"] ?: continue
            if (attrs["rel"]?.equals("next", true) == true) {
                page.continuation(href)
            } else if (kind == "a") {
                if ("js-show-more" in classes) page.limited = true
                if (source.startsWith(OK) && "video-card_n" in classes) {
                    // The OK title is on a separate link following the card's public URL.
                    page.add(okCard, attrs["title"] ?: label)
                    okCard = null
                } else if (href.isNotBlank() && !href.startsWith('#')) {
                    if (source.startsWith(OK)) {
                        if ("st._aid=" in href && "st._aid=VideoState_open_album" !in href) continue
                        okCard = href
                    }
                    page.add(href, attrs["title"] ?: label)
                }
            }
        }
        return page
    }

    private fun readPage(url: String): String {
        val connection = URI(url).toURL().openConnection() as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 6_000
        connection.readTimeout = 8_000
        try {
            val status = connection.responseCode
            if (url.startsWith(VkLinks.PLAYLIST) && status != 200) {
                val destination = connection.getHeaderField("Location")
                val host = runCatching { destination?.let { URI(it).host } }.getOrNull()
                throw UserProblem(when {
                    status == 429 -> VK_LIMIT
                    status in 300..399 && host in setOf("login.vk.ru", "login.vk.com", "id.vk.com", "id.vk.ru") ->
                        "ВК перенаправил запрос на страницу входа. Попробуйте открыть плейлист в ВК и отправить ссылку на отдельное видео."
                    status == 403 -> VK_DENIED
                    else -> VK_EMPTY
                })
            }
            if (status != 200 || !connection.contentType.orEmpty().startsWith("text/html", true)) {
                throw UserProblem("Площадка не открыла список видео без входа. Проверьте ссылку.")
            }
            if (connection.contentLengthLong > MAX_BYTES) throw UserProblem("Страница списка слишком большая.")
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16_384)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n + bytes.size() > MAX_BYTES) throw UserProblem("Страница списка слишком большая.")
                    bytes.write(buffer, 0, n)
                }
            }
            return bytes.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }

    // Keep the normal multi-page extractor first. Never start a second enumeration after
    // the first usable row, cancellation, a rejected request or a failure in the consumer.
    suspend fun list(url: String, onRow: (String) -> Unit, check: () -> Unit = {},
                     read: (String) -> String = ::readPage, extract: suspend ((String) -> Unit) -> Unit) {
        require(Links.extract(url) == url && Links.collection(url))
        val vk = url.startsWith(VkLinks.PLAYLIST)
        if (!vk && !handles(url)) return extract(onRow)
        if (vk) {
            val delivered = AtomicBoolean()
            try {
                extract row@{ line ->
                    if (!delivered.get()) {
                        if (parseEntry(line, url) == null) return@row
                        delivered.set(true)
                    }
                    onRow(line)
                }
            } catch (e: Exception) {
                if (delivered.get() || e is InterruptedException || e is CancellationException || e is UserProblem) throw e
                currentCoroutineContext().ensureActive()
                check()
                val message = e.message.orEmpty().lowercase()
                val code = httpFailure.find(message)?.groupValues?.get(1)
                when {
                    code == "429" || "rate-limit" in message || "too many requests" in message -> throw UserProblem(VK_LIMIT)
                    code == "403" || "forbidden" in message -> throw UserProblem(VK_DENIED)
                    "private" in message || "log in" in message || "login" in message || "cookies" in message ->
                        throw UserProblem("ВК ограничил доступ к плейлисту. Проверьте, открывается ли он без входа.")
                }
            }
            if (delivered.get()) return
        }
        withTimeoutOrNull(45_000L) {
            collect(url, onRow) { page ->
                check()
                runInterruptible(Dispatchers.IO) { read(page) }.also { check() }
            }
        } ?: throw UserProblem("Площадка долго не отвечает. Повторите попытку.")
    }

    internal suspend fun collect(url: String, onRow: (String) -> Unit, read: suspend (String) -> String) {
        val vk = url.startsWith(VkLinks.PLAYLIST) && Links.extract(url) == url
        if (!handles(url) && !vk) throw UserProblem("Неизвестный адрес списка.")
        val seen = hashSetOf<String>()
        val pages = hashSetOf<String>()
        var address = url
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!pages.add(address) || pages.size > MAX_PAGES) throw UserProblem(PARTIAL)
            val html = read(address)
            if (html.length > MAX_BYTES) throw UserProblem("Страница списка слишком большая.")
            val page = parse(url, html)
            for ((link, title) in page.rows) {
                currentCoroutineContext().ensureActive()
                if (!seen.add(link)) continue
                if (seen.size > MAX_ROWS) throw UserProblem(PARTIAL)
                val id = if (vk) link.substringAfterLast("/video") else link.substringAfterLast('/').removeSuffix(".html")
                onRow(JSONObject().put("id", id).put("url", link).put("title", title)
                    .put("playlist_title", if (vk) VK_PARTIAL else page.name).toString())
            }
            if (page.next == null && page.limited && seen.isNotEmpty()) throw UserProblem(PARTIAL)
            address = page.next ?: break
        }
        if (seen.isEmpty()) throw UserProblem(if (vk) VK_EMPTY else "В открытой части страницы нет доступных видео.")
    }
}
