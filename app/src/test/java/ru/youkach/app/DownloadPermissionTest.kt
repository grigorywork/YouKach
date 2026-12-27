package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class DownloadPermissionTest {
    @Test fun resultIsConsumedOnceWithoutAnActivityReference() {
        val request = DownloadPermission()
        assertNull(request.consume())
        request.begin(null)
        assertTrue(request.waiting)
        assertNull(checkNotNull(request.consume()).retry)
        assertFalse(request.waiting)
        assertNull(request.consume())
    }

    @Test fun oldPromptCannotStartTheNextLink() {
        val request = DownloadPermission()
        request.begin(null)
        request.inputChanged()
        assertTrue(request.waiting)
        assertNull(request.consume())
        assertFalse(request.waiting)
    }

    @Test fun retryIsBoundToOneTask() {
        val task = Transfer(Links.WATCH + "abcdefghijk", "Ролик", "auto", 720, "mp4", 100, stage = Stage.FAILED)
        val request = DownloadPermission()
        request.begin(task)
        request.inputChanged()
        assertSame(task, request.consume()?.retry)
        assertNull(request.consume())
    }
}
