package io.github.floydheld.makememories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

// What the app reads from file and folder names: the dates that decide where a photo goes, and the order photos are shown in
class NamesTest {
    private fun event(name: String) = eventFolder(name) ?: error("no date in $name")

    @Test fun eventFolderDates() {
        for ((name, date) in listOf(
            "2024.05.01 Rome" to "2024-05-01", "2024-5-1 Rome" to "2024-05-01", "2024_05_01_Rome" to "2024-05-01", "2024 05 01 Rome" to "2024-05-01",
            "20240501 Rome" to "2024-05-01", "01.05.2024 Rome" to "2024-05-01", "1. 5. 2024 Rome" to "2024-05-01",
            "2017.05.20-22 Rome" to "2017-05-20", "2017.05.30-06.01 Rome" to "2017-05-30", "2017.10.21. Graz" to "2017-10-21",
        )) assertEquals(name, LocalDate.parse(date), event(name).date)
        for (name in listOf("2024 Rome", "2024.02.30 Rome", "202405011 Rome", "07 Garden", "Rome 2024.05.01")) assertNull(name, eventFolder(name))
    }

    @Test fun eventFolderNameStart() {
        for ((name, rest) in listOf("2024.05.01 Rome" to "Rome", "2017.05.20-22 Rome" to "Rome", "2017.05.30-06.01 Rome" to "Rome", "2017.10.21. Graz" to "Graz",
            "2024_05_01_Rome" to "Rome")) assertEquals(name, rest, name.substring(event(name).nameStart))
    }

    @Test fun redatedKeepsHowTheDateIsWritten() {
        val day = LocalDate.of(2025, 12, 3)
        for ((name, redated) in listOf("2024.05.01 Rome" to "2025.12.03 Rome", "2024-5-1 Rome" to "2025-12-3 Rome", "20240501 Rome" to "20251203 Rome",
            "01.05.2024 Rome" to "03.12.2025 Rome", "1. 5. 2024 Rome" to "3. 12. 2025 Rome", "2017.10.21. Graz" to "2025.12.03. Graz"))
            assertEquals(name, redated, event(name).redated(day))
    }

    @Test fun redatedKeepsTheLastDayOnlyWhereItIsStillRight() {
        // a day earlier in the same month: the last day still fits
        assertEquals("2017.05.19-22 Rome", event("2017.05.20-22 Rome").redated(LocalDate.of(2017, 5, 19)))
        assertEquals("2017.05.28-06.01 Rome", event("2017.05.30-06.01 Rome").redated(LocalDate.of(2017, 5, 28)))
        // in the month before, or later: only the first day
        assertEquals("2017.05.31 Trip", event("2017.06.01-03 Trip").redated(LocalDate.of(2017, 5, 31)))
        assertEquals("2017.07.10 Rome", event("2017.05.20-22 Rome").redated(LocalDate.of(2017, 7, 10)))
    }

    @Test fun datesInFileNames() {
        for ((name, date) in listOf(
            "IMG_20240501_193200.jpg" to "2024-05-01T19:32", "PXL_20240501_173200123.mp4" to "2024-05-01T17:32", "2024-05-01 19.32.00.jpg" to "2024-05-01T19:32",
            "IMG-20240501-WA0001.jpg" to "2024-05-01T00:00", "20200325_135204.jpg" to "2020-03-25T13:52:04", "IMG20260430190828.jpg" to "2026-04-30T19:08:28",
            "Screenshot 2026-03-06 143846.png" to "2026-03-06T14:38:46",
        )) assertEquals(name, LocalDateTime.parse(date), dateFromName(name))
        for (name in listOf("G0014631.JPG", "IMG_2024.jpg", "P1012024.jpg", "IMG_20241301_1.jpg", "1234567820240501.jpg")) assertNull(name, dateFromName(name))
    }

    @Test fun yearsInFileNames() {
        for ((name, year) in listOf("/x/IMG_20240501_193200.jpg" to 2024, "/x/Rome_2024.mp4" to 2024, "/x/2019 Oktober.jpg" to 2019,
            // camera counters and years still to come aren't years
            "/x/IMG_2024.jpg" to 0, "/x/DSC02024.jpg" to 0, "/x/P1012024.jpg" to 0, "/x/GOPR2024.mp4" to 0, "/x/${LocalDate.now().year + 1} plans.jpg" to 0,
        )) assertEquals(name, year, yearOf(name))
    }

    @Test fun naturalOrder() {
        assertEquals(listOf("IMG_2.jpg", "img_3.jpg", "IMG_10.jpg"), listOf("IMG_10.jpg", "IMG_2.jpg", "img_3.jpg").sortedWith(::naturalCompare))
        assertEquals(listOf("img (1).jpg", "img (2).jpg", "img (10).jpg", "img.jpg"), listOf("img.jpg", "img (10).jpg", "img (2).jpg", "img (1).jpg").sortedWith(::naturalCompare))
        // the same number with leading zeros
        assertEquals(0, naturalCompare("a01", "a1"))
    }

    @Test fun pathsInScanOrder() {
        // in each folder its subfolders first, then its own files
        assertEquals(listOf("/a/b/x/y.jpg", "/a/b/c.jpg", "/a/b.jpg", "/a/c10.jpg"),
            listOf("/a/c10.jpg", "/a/b.jpg", "/a/b/c.jpg", "/a/b/x/y.jpg").sortedWith(::comparePaths))
    }

    @Test fun names() {
        for (name in listOf("2024.05.01 Rome", "IMG_1 (1).jpg", "a:b", "x.")) assertNull(name, badName(name, onShare = false))
        for (name in listOf("", " ", ".", "..", "a/b")) assertNotNull(name, badName(name, onShare = false))
        for (name in listOf("a\\b", "a:b", "a*", "a?", "a\"b", "<a>", "a|b", "x.", "x ")) assertNotNull(name, badName(name, onShare = true))
        assertNull(badName("2017.10.21. Graz", onShare = true))
    }
}
