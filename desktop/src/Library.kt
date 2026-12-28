package ru.youkach.app

import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.HexFormat

internal const val PAGE_SIZE = 30
internal data class Item(val task: Transfer, val error: String, val path: String, val stamp: Long, val identity: String?)
internal data class Page<T>(val rows: List<T>, val count: Int, val index: Int) {
    val hasNext get() = (index + 1) * PAGE_SIZE < count
}
private const val AUDIO_SQL = "(ext IN ('m4a','mp3'))"
internal enum class MediaFilter(val label: String, private val condition: String) {
    ALL("Все", ""), VIDEO("Видео", "$AUDIO_SQL=0"), AUDIO("Аудио", "$AUDIO_SQL=1");

    val where = if (condition.isEmpty()) "" else " WHERE $condition"
    val and = if (condition.isEmpty()) "" else " AND $condition"
    fun includes(audio: Boolean) = this == ALL || (this == AUDIO) == audio
}

internal data class Shelf(val active: Int, val waiting: List<Item>, val recent: List<Item>,
                          val history: Page<Item>, val paused: Int, val filter: MediaFilter)

/** All callers use the same serial background executor. The library stores paths, never media. */
internal class Library(val home: Path) : AutoCloseable {
    private val db = DriverManager.getConnection("jdbc:sqlite:" + home.resolve("library.db"))
    private val active = "stage IN ('WAIT','FETCHING')"

    init {
        db.createStatement().use { sql ->
            sql.execute("PRAGMA journal_mode=WAL")
            sql.execute("PRAGMA busy_timeout=5000")
            sql.execute("PRAGMA temp_store=FILE")
            sql.execute("PRAGMA cache_size=-8192")
            sql.execute("""CREATE TABLE IF NOT EXISTS jobs(
                seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE,
                url TEXT NOT NULL, title TEXT NOT NULL, quality INTEGER NOT NULL, folder TEXT NOT NULL,
                selector TEXT NOT NULL DEFAULT 'auto', ext TEXT NOT NULL DEFAULT 'mp4',
                stage TEXT NOT NULL DEFAULT 'WAIT', bytes INTEGER NOT NULL DEFAULT 0,
                path TEXT NOT NULL DEFAULT '', stamp INTEGER NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT '')""")
            val fields = sql.executeQuery("PRAGMA table_info(jobs)").use { columns ->
                generateSequence { if (columns.next()) columns.getString("name") else null }.toSet()
            }
            if ("partial" !in fields) sql.execute("ALTER TABLE jobs ADD COLUMN partial INTEGER NOT NULL DEFAULT 0")
            if ("audioProof" !in fields) sql.execute("ALTER TABLE jobs ADD COLUMN audioProof TEXT")
            if ("fileIdentity" !in fields) sql.execute("ALTER TABLE jobs ADD COLUMN fileIdentity TEXT")
            // Install the replacement first. A URL may reserve one video and one job per audio format.
            sql.execute("""CREATE UNIQUE INDEX IF NOT EXISTS reserved_formats
                ON jobs(url,CASE WHEN $AUDIO_SQL THEN ext ELSE '' END) WHERE stage IN ('WAIT','FETCHING','PAUSED')""")
            sql.execute("DROP INDEX IF EXISTS reserved")
            sql.execute("DROP INDEX IF EXISTS live")
            sql.execute("CREATE INDEX IF NOT EXISTS stages ON jobs(stage,seq)")
            sql.execute("CREATE INDEX IF NOT EXISTS media_stages ON jobs($AUDIO_SQL,stage,seq)")
            sql.execute("CREATE INDEX IF NOT EXISTS running ON jobs(seq) WHERE $active")
            sql.execute("CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            sql.execute("CREATE TEMP TABLE catalog(seq INTEGER PRIMARY KEY,url TEXT UNIQUE,title TEXT,duration INTEGER)")
            sql.execute("UPDATE jobs SET stage='FAILED',error='Загрузка прервана. Нажмите повтор.' WHERE stage='FETCHING'")
        }
    }

    private fun update(sql: String, vararg args: Any) = db.prepareStatement(sql).use { stmt ->
        args.forEachIndexed { index, value -> stmt.setObject(index + 1, value) }
        stmt.executeUpdate()
    }

    private fun <T> query(sql: String, vararg args: Any, row: (ResultSet) -> T): List<T> =
        db.prepareStatement(sql).use { stmt ->
            args.forEachIndexed { index, value -> stmt.setObject(index + 1, value) }
            stmt.executeQuery().use { results -> buildList { while (results.next()) add(row(results)) } }
        }

    private fun count(sql: String) = query("SELECT count(*) FROM $sql") { it.getInt(1) }.single()
    private fun item(r: ResultSet) = Item(
        Transfer(r.getString("url"), r.getString("title"), r.getString("selector"), r.getInt("quality"),
            r.getString("ext"), r.getLong("bytes"), r.getString("id"), Stage.valueOf(r.getString("stage")),
            folder = r.getString("folder"), partialBytes = r.getLong("partial")), r.getString("error"),
            r.getString("path"), r.getLong("stamp"), r.getString("fileIdentity"))

    fun preference(key: String) = query("SELECT value FROM settings WHERE key=?", key) { it.getString(1) }.firstOrNull()
    fun preference(key: String, value: String) {
        update("INSERT OR REPLACE INTO settings VALUES(?,?)", key, value)
    }
    // Older checkboxes overwrote the numeric limit with a boolean.
    fun parallelLimit() = when (preference("parallel")) {
        "1", "false" -> 1
        else -> 2
    }

    fun enqueue(t: Transfer): Boolean {
        require(Links.extract(t.url) == t.url && !Links.collection(t.url) && t.validOutput())
        return update("""INSERT OR IGNORE INTO jobs(id,url,title,quality,folder,selector,ext,bytes)
            VALUES(?,?,?,?,?,?,?,?)""", t.id, t.url, t.title, t.quality, t.folder, t.selector, t.ext, t.bytes) == 1
    }

    fun clearCatalog() { update("DELETE FROM catalog") }
    // SQLite assigns consecutive rowids in this temporary table. It has no AUTOINCREMENT,
    // successful inserts are append-only and clearCatalog always removes every row.
    fun catalogSize() = query("SELECT coalesce(max(seq),0) FROM catalog") { it.getInt(1) }.single()
    fun append(entries: List<Entry>) {
        db.autoCommit = false
        try {
            db.prepareStatement("INSERT OR IGNORE INTO catalog(url,title,duration) VALUES(?,?,?)").use { add ->
                for (e in entries) {
                    add.setString(1, e.url)
                    add.setString(2, e.title)
                    add.setInt(3, e.duration)
                    add.addBatch()
                }
                add.executeBatch()
            }
            db.commit()
        } catch (e: Exception) {
            db.rollback()
            throw e
        } finally { db.autoCommit = true }
    }
    fun catalog(index: Int): Page<Entry> {
        val n = catalogSize()
        val p = index.coerceIn(0, maxOf(0, (n - 1) / PAGE_SIZE))
        return Page(query("SELECT * FROM catalog WHERE seq>? ORDER BY seq LIMIT ?", p * PAGE_SIZE, PAGE_SIZE) {
            Entry(it.getString("url"), it.getString("title"), it.getInt("duration"))
        }, n, p)
    }

    // One insertion per selection, including across pages. No unbounded queue of objects on the UI thread.
    fun enqueueAll(folder: String, quality: Int, since: Int = 0, paused: Boolean = false): Int {
        val audio = if (isAudioLimit(quality)) audioOption(mp3 = quality==AUDIO_MP3_LIMIT) else null
        // Cluster each 256-row group in the ID index. The independent random suffix is
        // still 128 bits, and old IDs and partial directories are read without migration.
        return update("""INSERT OR IGNORE INTO jobs(id,url,title,quality,folder,stage,selector,ext)
            SELECT printf('%04x', (seq >> 8) & 65535) || lower(hex(randomblob(16))),
                   url,title,?,?,?,?,? FROM catalog WHERE seq>? ORDER BY seq""",
            audio?.quality ?: quality, folder, if (paused) "PAUSED" else "WAIT", audio?.selector ?: "auto",
            audio?.ext ?: "mp4", since)
    }

    fun shelf(requested: Int, filter: MediaFilter = MediaFilter.ALL): Shelf {
        val and = filter.and
        val total = count("jobs" + filter.where)
        val page = requested.coerceIn(0, maxOf(0,(total - 1) / PAGE_SIZE))
        val activeCount = count("jobs WHERE $active$and")
        val pausedCount = count("jobs WHERE stage='PAUSED'$and")
        val pendingCount = activeCount + pausedCount
        val featured = if (activeCount == 0 && pausedCount > 0) "PAUSED" else "FETCHING"
        val busy = query("SELECT * FROM jobs WHERE stage=?$and ORDER BY seq LIMIT 2", featured, row=::item)
        val recent = query("SELECT * FROM jobs WHERE stage='FINISHED'$and ORDER BY seq DESC LIMIT 3", row=::item)
        val offset = page * PAGE_SIZE
        val rows = buildList {
            if (offset < activeCount) addAll(query("SELECT * FROM jobs WHERE $active$and ORDER BY seq LIMIT ? OFFSET ?",
                PAGE_SIZE, offset, row=::item))
            if (size < PAGE_SIZE && pausedCount > 0 && offset + size < pendingCount)
                addAll(query("SELECT * FROM jobs WHERE stage='PAUSED'$and ORDER BY seq LIMIT ? OFFSET ?",
                    PAGE_SIZE - size, maxOf(0, offset - activeCount), row=::item))
            if (size < PAGE_SIZE && offset + size < total)
                addAll(query("SELECT * FROM jobs WHERE NOT ($active) AND stage!='PAUSED'$and ORDER BY seq DESC LIMIT ? OFFSET ?",
                    PAGE_SIZE - size, maxOf(0, offset - pendingCount), row=::item))
        }
        return Shelf(activeCount, busy, recent, Page(rows, total, page), pausedCount, filter)
    }

    fun claim(running: Set<String> = emptySet()): Transfer? {
        val exclude = if (running.isEmpty()) "" else "AND id NOT IN (" + running.joinToString { "?" } + ")"
        val t = query("SELECT * FROM jobs WHERE stage='WAIT' $exclude ORDER BY seq LIMIT 1", *running.toTypedArray(), row=::item)
            .firstOrNull()?.task ?: return null
        update("UPDATE jobs SET stage='FETCHING' WHERE id=?", t.id)
        return t.copy(stage = Stage.FETCHING)
    }

    fun retry(id: String): Boolean = update("""UPDATE OR IGNORE jobs SET stage='WAIT',error=''
        WHERE id=? AND stage IN ('FAILED','CANCELED')""", id) > 0

    fun audioProof(id: String): String? = query("SELECT audioProof FROM jobs WHERE id=?",id) { it.getString(1) }.single()
    fun saveAudio(t: Transfer, title: String, proof: String) {
        check(t.isAudio && update("""UPDATE jobs SET audioProof=?,title=?
            WHERE id=? AND url=? AND folder=? AND ext=? AND selector=? AND stage IN ('WAIT','FETCHING','PAUSED')""",
            proof,title,t.id,t.url,t.folder,t.ext,t.selector)==1)
    }

    fun pause(id: String, bytes: Long, total: Long) =
        update("UPDATE jobs SET stage='PAUSED',partial=?,bytes=CASE WHEN ?>0 THEN ? ELSE bytes END WHERE id=? AND ($active OR stage='PAUSED')", bytes,total,total,id)
    fun pauseWaiting(filter: MediaFilter = MediaFilter.ALL) =
        update("UPDATE jobs SET stage='PAUSED' WHERE stage='WAIT'" + filter.and)
    fun resume(id: String?, filter: MediaFilter = MediaFilter.ALL) =
        if (id == null) update("UPDATE jobs SET stage='WAIT' WHERE stage='PAUSED'" + filter.and)
        else update("UPDATE jobs SET stage='WAIT' WHERE id=? AND stage='PAUSED'", id)
    fun cancel(id: String) = update("UPDATE jobs SET stage='CANCELED',partial=0,audioProof=NULL WHERE id=? AND ($active OR stage='PAUSED')", id)
    fun cancelAll(running: Set<String> = emptySet(), filter: MediaFilter = MediaFilter.ALL) {
        // A retry can have a complete audio source even when the partial byte count is zero.
        // The worker owns its files until it exits.
        val partials = query("SELECT * FROM jobs WHERE stage='WAIT' AND (partial>0 OR audioProof IS NOT NULL)" + filter.and, row=::item)
        update("UPDATE jobs SET stage='CANCELED',partial=0,audioProof=NULL WHERE $active" + filter.and)
        for (entry in partials) if (entry.task.id !in running) clearParts(entry.task)
    }
    fun fail(id: String, reason: String) = update("UPDATE jobs SET stage='FAILED',error=? WHERE id=? AND stage='FETCHING'", reason, id)
    fun complete(t: Transfer, file: Path, title: String) {
        val saved = savedFile(file)
        check(update("""UPDATE jobs SET stage='FINISHED',partial=0,audioProof=NULL,url=?,bytes=?,path=?,
            title=?,stamp=?,fileIdentity=? WHERE id=?""", Links.historySource(t.url), saved.size(), file.toString(),
            title, saved.lastModifiedTime().toMillis(), fileIdentity(file, saved), t.id) == 1)
    }
    fun lookup(id: String) = query("SELECT * FROM jobs WHERE id=?", id, row=::item).firstOrNull()
    fun forget(ids: Set<String>, deleteFiles: Boolean): Int {
        var skipped = 0
        for (id in ids) {
            val entry = lookup(id) ?: continue
            if (entry.task.reserved) continue
            if (deleteFiles && entry.path.isNotEmpty()) {
                try { Files.delete(verifiedFile(entry)) } catch (_: Exception) { skipped++; continue }
            }
            clearParts(entry.task)
            update("DELETE FROM jobs WHERE id=?", id)
        }
        return skipped
    }
    override fun close() = db.close()
}

internal val videoTypes = setOf("mp4", "webm", "mkv", "mov")
internal fun Transfer.validOutput() = when {
    isMp3 -> selector == AUDIO_MP3_SELECTOR
    isAudio -> selector == AUDIO_SELECTOR
    else -> ext in videoTypes && validSelection(selector)
}

internal fun Transfer.accepts(ext: String) = if (isAudio) ext == this.ext else ext in videoTypes

private fun savedFile(file: Path): BasicFileAttributes =
    Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).also { require(it.isRegularFile) }

// Prevent accidental deletion of a replacement with the same size and timestamp.
// Windows' basic attributes can omit the file key. Use a bounded sample there, never a multi-GB reread.
private fun fileIdentity(file: Path, attributes: BasicFileAttributes): String {
    if ("unix" in file.fileSystem.supportedFileAttributeViews()) {
        val id = Files.readAttributes(file, "unix:dev,ino", LinkOption.NOFOLLOW_LINKS)
        return "unix/${id["dev"]}/${id["ino"]}"
    }
    val prefix = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(4096) }
    val digest = MessageDigest.getInstance("SHA-256").digest(prefix)
    return "created/${attributes.creationTime()}/${HexFormat.of().formatHex(digest)}"
}

internal fun verifiedFile(item: Item): Path {
    val file = Path.of(item.path)
    val folder = Path.of(item.task.folder)
    require(item.task.stage == Stage.FINISHED && file.isAbsolute && file.parent == folder &&
        item.task.accepts(file.fileName.toString().substringAfterLast('.').lowercase()) &&
        file.normalize() == file && folder.toRealPath() == folder)
    val current = savedFile(file)
    require(current.size() == item.task.bytes && current.lastModifiedTime().toMillis() == item.stamp)
    // History from earlier versions has no identity and retains its previous checks.
    require(item.identity == null || item.identity == fileIdentity(file, current))
    return file
}

internal val jobId = Regex("[0-9a-f-]{32,36}")

internal fun workFolder(t: Transfer): Path {
    require(t.id.matches(jobId))
    val folder = Path.of(t.folder)
    require(folder.isAbsolute && folder.toRealPath() == folder)
    return folder.resolve(".youkach-" + t.id)
}

internal fun clearParts(t: Transfer) {
    runCatching {
        val dir = workFolder(t)
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return
        Files.list(dir).use { paths ->
            paths.filter { it.fileName.toString().startsWith("clip.") && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                .forEach { Files.deleteIfExists(it) }
        }
        Files.deleteIfExists(dir)
    }
}
