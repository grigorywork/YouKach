package ru.youkach.app

import java.nio.file.*
import java.sql.DriverManager
import java.sql.ResultSet

internal const val PAGE_SIZE = 30
internal data class Item(val task: Transfer, val error: String, val path: String, val stamp: Long)
internal data class Page<T>(val rows: List<T>, val count: Int, val index: Int) {
    val hasNext get() = (index + 1) * PAGE_SIZE < count
}
internal data class Shelf(val active: Int, val waiting: List<Item>, val recent: List<Item>, val history: Page<Item>)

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
            sql.execute("CREATE UNIQUE INDEX IF NOT EXISTS live ON jobs(url) WHERE $active")
            sql.execute("CREATE INDEX IF NOT EXISTS stages ON jobs(stage,seq)")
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
            folder = r.getString("folder")), r.getString("error"), r.getString("path"), r.getLong("stamp"))

    fun preference(key: String) = query("SELECT value FROM settings WHERE key=?", key) { it.getString(1) }.firstOrNull()
    fun preference(key: String, value: String) {
        update("INSERT OR REPLACE INTO settings VALUES(?,?)", key, value)
    }

    fun enqueue(t: Transfer): Boolean {
        require(Links.extract(t.url) == t.url && !Links.collection(t.url) && validSelection(t.selector))
        return update("""INSERT OR IGNORE INTO jobs(id,url,title,quality,folder,selector,ext,bytes)
            VALUES(?,?,?,?,?,?,?,?)""", t.id, t.url, t.title, t.quality, t.folder, t.selector, t.ext, t.bytes) == 1
    }

    fun clearCatalog() { update("DELETE FROM catalog") }
    fun catalogSize() = count("catalog")
    fun endOfCatalog() = query("SELECT coalesce(max(seq),0) FROM catalog") { it.getInt(1) }.single()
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
        return Page(query("SELECT * FROM catalog ORDER BY seq LIMIT ? OFFSET ?", PAGE_SIZE, p * PAGE_SIZE) {
            Entry(it.getString("url"), it.getString("title"), it.getInt("duration"))
        }, n, p)
    }

    // One insertion per selection, including across pages. No unbounded queue of objects on the UI thread.
    fun enqueueAll(folder: String, quality: Int, since: Int = 0): Int {
        return update("""INSERT OR IGNORE INTO jobs(id,url,title,quality,folder)
            SELECT lower(hex(randomblob(16))),url,title,?,? FROM catalog WHERE seq>? ORDER BY seq""",
            quality, folder, since)
    }

    fun shelf(requested: Int): Shelf {
        val total = count("jobs")
        val page = requested.coerceIn(0, maxOf(0,(total - 1) / PAGE_SIZE))
        val activeCount = count("jobs WHERE $active")
        val busy = query("SELECT * FROM jobs WHERE stage='FETCHING' ORDER BY seq LIMIT 2", row=::item)
        val recent = query("SELECT * FROM jobs WHERE stage='FINISHED' ORDER BY seq DESC LIMIT 3", row=::item)
        val offset = page * PAGE_SIZE
        val rows = buildList {
            if (offset < activeCount) addAll(query("SELECT * FROM jobs WHERE $active ORDER BY seq LIMIT ? OFFSET ?",
                PAGE_SIZE, offset, row=::item))
            if (size < PAGE_SIZE && offset + size < total)
                addAll(query("SELECT * FROM jobs WHERE NOT ($active) ORDER BY seq DESC LIMIT ? OFFSET ?",
                    PAGE_SIZE - size, maxOf(0, offset - activeCount), row=::item))
        }
        return Shelf(activeCount, busy, recent, Page(rows, total, page))
    }

    fun claim(): Transfer? {
        val t = query("SELECT * FROM jobs WHERE stage='WAIT' ORDER BY seq LIMIT 1", row=::item)
            .firstOrNull()?.task ?: return null
        update("UPDATE jobs SET stage='FETCHING' WHERE id=?", t.id)
        return t.copy(stage = Stage.FETCHING)
    }

    fun retry(id: String): Boolean = update("""UPDATE OR IGNORE jobs SET stage='WAIT',error=''
        WHERE id=? AND stage IN ('FAILED','CANCELED')""", id) > 0

    fun cancel(id: String) = update("UPDATE jobs SET stage='CANCELED' WHERE id=? AND $active", id)
    fun cancelAll() = update("UPDATE jobs SET stage='CANCELED' WHERE $active")
    fun fail(id: String, reason: String) = update("UPDATE jobs SET stage='FAILED',error=? WHERE id=? AND stage='FETCHING'", reason, id)
    fun complete(t: Transfer, file: Path, title: String) {
        check(update("""UPDATE jobs SET stage='FINISHED',bytes=?,path=?,title=?,stamp=? WHERE id=?""",
            Files.size(file), file.toString(), title, Files.getLastModifiedTime(file).toMillis(), t.id) == 1)
    }
    fun lookup(id: String) = query("SELECT * FROM jobs WHERE id=?", id, row=::item).firstOrNull()
    fun forget(ids: Set<String>, deleteFiles: Boolean): Int {
        var skipped = 0
        for (id in ids) {
            val entry = lookup(id) ?: continue
            if (entry.task.active) continue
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
internal fun verifiedFile(item: Item): Path {
    val file = Path.of(item.path)
    val folder = Path.of(item.task.folder)
    require(item.task.stage == Stage.FINISHED && file.isAbsolute && file.parent == folder &&
        file.fileName.toString().substringAfterLast('.').lowercase() in videoTypes &&
        file.normalize() == file && folder.toRealPath() == folder && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) &&
        Files.size(file) == item.task.bytes && Files.getLastModifiedTime(file).toMillis() == item.stamp)
    return file
}

internal fun workFolder(t: Transfer): Path {
    require(t.id.matches(Regex("[0-9a-f-]{32,36}")))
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
