package ru.youkach.app

/** No sender-supplied extras, file paths or captions survive this boundary. */
internal sealed interface QuickShare {
    data class Confirm(val url: String) : QuickShare
    data class Prepare(val url: String, val automatic: Boolean, val waitForCancel: Boolean = automatic) : QuickShare {
        fun needsConfirmation(autoEnabled: Boolean) = automatic && !autoEnabled
    }
    // Each prompt owns exactly one request, including when a sender replaces a link with the same URL.
    class Permission(private val request: Prepare, val notifications: Boolean) : QuickShare {
        fun result(current: QuickShare, allowed: Boolean): QuickShare = when {
            current !== this -> current
            // The grace period has elapsed. Consent still needs rechecking on return to the foreground.
            notifications || allowed -> request.copy(waitForCancel = false)
            else -> Problem("Нет доступа к папке загрузок. Выберите папку в настройках YouKach.")
        }
    }
    data class Pending(val id: String, val offered: Boolean = false) : QuickShare
    data class Problem(val message: String) : QuickShare

    companion object {
        fun receive(link: Links.SupportedLink?, automatic: Boolean): QuickShare {
            if (link != null && yandexMusicLink(link.canonical) != null)
                return Problem("Для офлайн-прослушивания откройте ссылку в Яндекс Музыке.")
            val url = link?.canonical?.takeIf { Links.extract(it) == it } ?: return Problem("Нет ссылки на поддерживаемый ролик.")
            if (Links.collection(url)) {
                return Problem("Для плейлиста или канала выберите «Поделиться» → YouKach. Быстрая отправка работает с одним роликом.")
            }
            return if (automatic) Prepare(url, true) else Confirm(url)
        }
    }
}

internal fun QuickShare.Prepare.task(limit: Int, folder: String): Transfer {
    require(!Links.collection(url) && Links.extract(url) == url)
    val kind = if (isAudioLimit(limit)) "Аудио" else "Видео"
    return Entry(url, "$kind · " + platformName(url), 0).task(limit, folder)
}

internal fun QuickShare.Pending.canOffer(file: Transfer?): Boolean =
    !offered && file != null && id == file.id && file.stage == Stage.FINISHED && file.uri.isNotBlank()
