package ru.youkach.app

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.edit

private const val START_CHANNEL = "quick_share_start"
private const val START_NOTICE = 3
internal const val NOTIFICATION_PROMPT = "notification_prompt"

// A single optional notification request across all three entry points, after a download decision.
internal fun Activity.takeDownloadPermission(folder: String): String? {
    if (Build.VERSION.SDK_INT < 29 && folder.isEmpty() &&
        checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
        return Manifest.permission.WRITE_EXTERNAL_STORAGE
    }
    if (Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return null
    val options = getSharedPreferences("options", Context.MODE_PRIVATE)
    if (options.getBoolean(NOTIFICATION_PROMPT, false)) return null
    // Preserve a previous refusal in either activity on upgrade.
    val asked = listOf("MainActivity", "ShareActivity").any {
        getSharedPreferences(it, Context.MODE_PRIVATE).getBoolean("asked", false)
    }
    options.edit { putBoolean(NOTIFICATION_PROMPT, true) }
    return if (asked) null else Manifest.permission.POST_NOTIFICATIONS
}

internal enum class BannerAccess { ENABLED, APP_DISABLED, CHANNEL_QUIET, UNAVAILABLE }

internal fun Context.bannerAccess(): BannerAccess = try {
    val manager = getSystemService(NotificationManager::class.java)
    val channel = manager.getNotificationChannel(START_CHANNEL)
    when {
        !manager.areNotificationsEnabled() -> BannerAccess.APP_DISABLED
        channel != null && channel.importance < NotificationManager.IMPORTANCE_HIGH -> BannerAccess.CHANNEL_QUIET
        else -> BannerAccess.ENABLED
    }
} catch (_: RuntimeException) {
    BannerAccess.UNAVAILABLE
}

// An accepted share is a single event. Progress, retries, playlist entries and completion
// stay on the existing quiet service channel. No video title or source URL is exposed.
internal fun Context.announceQuickDownload(id: String, audio: Boolean = false): BannerAccess {
    if (Build.VERSION.SDK_INT >= 33 &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
        return BannerAccess.APP_DISABLED
    }
    return try {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            START_CHANNEL, "Начало быстрой загрузки", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Один баннер при выборе «Скачать и отправить»"
            setShowBadge(false)
        })
        val access = bannerAccess()
        if (access != BannerAccess.ENABLED) return access
        val open = Intent(this, MainActivity::class.java).putExtra("downloads", true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val banner = NotificationCompat.Builder(this, START_CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(if (audio) "Аудио добавлено в загрузки" else "Видео добавлено в загрузки")
            .setContentText("Нажмите, чтобы посмотреть ход загрузки")
            .setContentIntent(tap)
            // Keep the system from automatically grouping the start event with the quiet
            // foreground service and delivering the alert only on a synthetic summary.
            .setGroup(START_CHANNEL)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(6_000)
            .build()
        manager.notify(id, START_NOTICE, banner)
        BannerAccess.ENABLED
    } catch (_: RuntimeException) {
        // Notification delivery is never a reason to interrupt or resubmit a transfer.
        BannerAccess.UNAVAILABLE
    }
}

internal fun Activity.openBannerSettings(access: BannerAccess) {
    val intent = if (access == BannerAccess.CHANNEL_QUIET) {
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, START_CHANNEL)
    } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
    try {
        startActivity(intent.putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    } catch (_: RuntimeException) {
        Toast.makeText(this, "Откройте настройки Android → Приложения → YouKach → Уведомления.",
            Toast.LENGTH_LONG).show()
    }
}
