package ru.youkach.app

/** Owned by the ViewModel. Do not retain an Activity callback across rotation. */
internal class DownloadPermission {
    class Action(val retry: Transfer?)

    var waiting = false
        private set
    private var action: Action? = null

    fun begin(retry: Transfer?) {
        check(!waiting)
        waiting = true
        action = Action(retry)
    }

    // A reply to an old permission prompt must never start a replacement link.
    fun inputChanged() {
        if (action?.retry == null) action = null
    }

    fun consume(): Action? {
        waiting = false
        return action.also { action = null }
    }
}
