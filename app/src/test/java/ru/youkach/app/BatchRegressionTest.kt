package ru.youkach.app

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class BatchRegressionTest {
    @Test fun canonicalLinksStillRequireAnExactAsciiId() {
        val valid = "abz019_A-Zx"
        assertEquals(Links.WATCH + valid, Links.extract(Links.WATCH + valid))
        for (invalid in listOf(valid.drop(1), valid + "0", "é", "!", "@", "%", ".", "/", " ", "~")) {
            val id = if (invalid.length == 1) valid.dropLast(1) + invalid else invalid
            assertNull(id, Links.extract(Links.WATCH + id))
            assertNull(id, parseEntry("""{"id":"$id"}"""))
        }
        assertEquals(Links.WATCH + valid, Links.extract(Links.WATCH + valid + "&list=PLabcdefghij"))
    }

    @Test fun filenamesMatchThePreviousSanitizer() {
        val disallowed = Regex("""[\p{Cc}\\/:*?"<>|\u202A-\u202E\u2066-\u2069]""")
        val spaces = Regex("""\s+""")
        val random = Random(1977)
        val symbols = listOf("☕", "🌇", "А", "б", "3", "a", ".", " ", "..", "\t", "\u0085", "\u202e",
            "\u2066", "\u2069", "╱", "/", "\\", ":", "?", "|\n", "<>", "\u0000", "\u007f", "*", "\"")
        repeat(1500) {
            val input = buildString { repeat(random.nextInt(160)) { append(symbols.random(random)) } }
            val legacy = input.replace(disallowed, " ").replace(spaces, " ").trim(' ', '.')
                .take(55).trimEnd { it.isHighSurrogate() || it == ' ' || it == '.' }.ifBlank { "YouKach" }
            assertEquals(legacy, cleanName(input))
        }
    }

    @Test fun mixedBatchesMatchSequentialDecisions() {
        val random = Random(5172)
        fun item() = Transfer("url" + random.nextInt(50), "title",
            listOf("auto", "22", "18", "137+140").random(random), 720, "mp4", 0L,
            id = "id" + random.nextInt(200))
        repeat(150) { index ->
            val past = List(random.nextInt(350)) { item().copy(stage = Stage.entries.random(random)) }
            val batch = List(if (index % 2 == 0) random.nextInt(13) else random.nextInt(120)) { item() }
            val inProgress = past.filter { it.active || it.stage == Stage.PAUSED }.toMutableList()
            val expected = batch.filter { task ->
                val accepted = inProgress.none {
                    it.id == task.id || it.url == task.url &&
                        (it.selector == "auto" || task.selector == "auto" || it.selector == task.selector)
                }
                if (accepted) inProgress.add(task)
                accepted
            }
            assertEquals(expected, queueAdditions(past, batch))
            val ordered = past.filter { it.active && it.stage != Stage.WAIT } +
                past.filter { it.stage == Stage.WAIT }.asReversed() +
                past.filter { it.stage == Stage.PAUSED }.asReversed() +
                past.filterNot { it.active || it.stage == Stage.PAUSED }
            assertEquals(ordered, displayOrder(past))
        }
    }

    @Test fun unknownResolutionsKeepTheLastHighestRankedOption() {
        val formats = (1..2000).joinToString(",") {
            """{"format_id":"$it","ext":"mp4","vcodec":"avc1","acodec":"mp4a"}"""
        }
        val only = parseVideo("video", """{"formats":[$formats]}""").options.single()
        assertEquals("2000", only.selector)
        assertEquals("Исходное", only.label)
    }
}
