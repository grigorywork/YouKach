package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class PreviewLabelsTest {
    private val item = Transfer("https://vkvideo.ru/video-9_7", "Алтай", "auto", 1080,
        "mp4", 124_000_000, stage = Stage.FINISHED)

    @Test fun audioUsesFormatInsteadOfResolutionAndHasDistinctActionLabels() {
        val audio = item.copy(ext = "m4a", selector = AUDIO_SELECTOR)
        assertEquals("VK Видео · M4A\n124 МБ", videoDetails(audio, 1080, false))
        assertEquals("M4A · 124 МБ", videoDetails(audio, 0, true))
        val mp3 = item.copy(ext = "mp3", selector = AUDIO_MP3_SELECTOR)
        assertEquals("MP3 · 124 МБ", videoDetails(mp3, 1080, true))
        assertEquals("Открыть аудио", mp3.openLabel)
        assertEquals("Поделиться аудио", mp3.shareLabel)
        assertEquals("Открыть аудио", audio.openLabel)
        assertEquals("Поделиться аудио", audio.shareLabel)
        assertEquals("Открыть видео", item.openLabel)
        assertEquals("Поделиться видео", item.shareLabel)
    }

    @Test fun bothViewsShowMeasuredVideoQuality() {
        assertEquals("VK Видео · 720p\n124 МБ", videoDetails(item, 720, false))
        assertEquals("720p · 124 МБ", videoDetails(item, 720, true))
    }

    @Test fun unavailableMetadataNeverShowsAnAutomaticLimitAsQuality() {
        assertEquals("MP4 · 124 МБ", videoDetails(item, 0, true))
        assertEquals("1080p", videoDetails(item.copy(selector = "137", bytes = 0), 0, true))
    }

    @Test fun durationIsBoundedAndUnknownHasNoBadge() {
        assertEquals(0, previewSeconds(null))
        assertEquals(0, previewSeconds(-1))
        assertEquals(1, previewSeconds(500))
        assertEquals(204, previewSeconds(204_761))
        assertEquals(Int.MAX_VALUE, previewSeconds(Long.MAX_VALUE))
    }

    @Test fun androidEightScalesDownAndLimitsFullSizeDecoding() {
        assertEquals(480 to 270, legacyFrameSize(1920, 1080))
        assertEquals(202 to 360, legacyFrameSize(1080, 1920))
        assertEquals(320 to 180, legacyFrameSize(320, 180))
        assertNull(legacyFrameSize(3840, 2160))
        assertNull(legacyFrameSize(-1, 200))
        assertNull(legacyFrameSize(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
