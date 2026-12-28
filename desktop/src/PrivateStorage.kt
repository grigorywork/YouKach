package ru.youkach.app

import java.io.IOException
import java.nio.file.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

private val ownerOnly = PosixFilePermissions.fromString("rwx------")

// Check the canonical path as well as the final component to reject junctions.
internal fun plainDirectory(path: Path): Boolean = try {
    Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path
} catch (_: IOException) { false }

/** Only for app-owned subdirectories. Never change permissions on a user's download folder. */
internal fun privateDirectory(path: Path): Path {
    if (!path.isAbsolute || !plainDirectory(path.parent)) throw NotDirectoryException(path.toString())
    val posix = Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
    try {
        if (posix == null) Files.createDirectory(path)
        else Files.createDirectory(path, PosixFilePermissions.asFileAttribute(ownerOnly))
    } catch (_: FileAlreadyExistsException) {
        // Check before restricting the permissions on a directory created by an older version.
    }
    if (!plainDirectory(path)) throw NotDirectoryException(path.toString())
    if (posix != null) {
        val permissions = posix.readAttributes().permissions()
        if (!ownerOnly.containsAll(permissions)) posix.setPermissions(permissions.intersect(ownerOnly))
    }
    return path
}

internal fun dataDirectory(
    home: Path = Path.of(System.getProperty("user.home")),
    onWindows: Boolean = windows,
    appData: String? = System.getenv(if (onWindows) "LOCALAPPDATA" else "XDG_DATA_HOME")
): Path {
    val configured = try { appData?.let(Path::of)?.takeIf { it.isAbsolute } }
        catch (_: InvalidPathException) { null }
    val parent = configured ?: home.resolve(if (onWindows) "AppData/Local" else ".local/share")
    require(parent.isAbsolute)
    return privateDirectory(Files.createDirectories(parent).toRealPath().resolve("YouKach"))
}

/** An unavailable or redirected cache must not prevent use of the download queue. */
internal class CoverCache(home: Path) {
    private val directory = try { privateDirectory(home.resolve("covers")) } catch (_: IOException) { null }

    fun path(id: String): Path? {
        if (directory == null || !id.matches(jobId) || !plainDirectory(directory)) return null
        return directory.resolve("$id.jpg")
    }

    fun existing(id: String): Path? = path(id)?.takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }

    fun remove(id: String) {
        try { existing(id)?.let(Files::deleteIfExists) } catch (_: IOException) { /* optional cache */ }
    }
}
