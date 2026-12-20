package com.example

import com.example.model.NoteLength
import com.example.model.ScorePage
import com.example.model.ScoreSymbol
import com.example.model.StaffMeter
import com.example.model.SymbolType
import com.example.model.noteLength
import com.example.model.staffRhythm
import com.example.model.withRhythmPositions
import com.example.model.withStaffMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreRhythmTest {
    @Test
    fun equalDurationsFillTwoFourRegardlessOfNoteCount() {
        val combinations = listOf(
            List(2) { SymbolType.NOTE_QUARTER },
            List(4) { SymbolType.NOTE_EIGHTH },
            List(8) { SymbolType.NOTE_SIXTEENTH },
            List(32) { SymbolType.NOTE_SIXTYFOURTH },
            listOf(SymbolType.NOTE_QUARTER, SymbolType.NOTE_EIGHTH, SymbolType.REST_EIGHTH)
        )
        for (types in combinations) {
            val page = pageWith(types)
            val rhythm = checkNotNull(page.staffRhythm(0))
            val measure = rhythm.measures.single()
            val staff = page.generateStaves().first()
            assertEquals(StaffMeter.DEFAULT.capacity, measure.used)
            assertEquals(1, rhythm.entryMeasure)
            assertEquals(1, rhythm.layout(staff).barPositions.size)
            assertTrue(rhythm.layout(staff).cursorX <= staff.right)
        }
    }

    @Test
    fun simultaneousNotesShareOneDurationAndHorizontalPosition() {
        val first = note(SymbolType.NOTE_QUARTER, "tom")
        val second = note(SymbolType.NOTE_QUARTER, "bak")
            .copy(rhythmGroup = first.rhythmGroup, y = 110f)
        val page = ScorePage(staffMeters = listOf("2/4"), symbols = listOf(first, second))
            .withRhythmPositions()
        val rhythm = checkNotNull(page.staffRhythm(0))
        assertEquals(1, rhythm.measures.single().events.size)
        assertEquals(NoteLength.parse("1/4"), rhythm.remaining)
        assertEquals(page.symbols[0].x, page.symbols[1].x, 0f)
        assertTrue(rhythm.layout(page.generateStaves().first()).barPositions.isEmpty())
    }

    @Test
    fun sixEightKeepsItsOwnCapacityAndChecksRemainingDuration() {
        val page = pageWith(List(5) { SymbolType.NOTE_EIGHTH }, "۶/۸")
            .copy(staffMeters = listOf("۶/۸", "2/4"))
        val rhythm = checkNotNull(page.staffRhythm(0))
        assertEquals(NoteLength.parse("1/8"), rhythm.remaining)
        assertTrue(checkNotNull(note(SymbolType.NOTE_QUARTER, "quarter").noteLength()) > rhythm.remaining)
        assertEquals(NoteLength.parse("1/2"), page.staffRhythm(1)?.remaining)
        assertNull(page.withStaffMeter(0, StaffMeter.DEFAULT))
    }

    @Test
    fun deletionReopensEarlierMeasureWithoutReassigningTheFollowingNotes() {
        val first = note(SymbolType.NOTE_QUARTER, "first")
        val later = note(SymbolType.NOTE_HALF, "later").copy(rhythmMeasure = 1)
        val page = ScorePage(staffMeters = listOf("2/4"), symbols = listOf(first, later))
        val rhythm = checkNotNull(page.staffRhythm(0))
        assertEquals(0, rhythm.entryMeasure)
        assertEquals(NoteLength.parse("1/4"), rhythm.remaining)
        assertEquals(1, rhythm.layout(page.generateStaves().first()).barPositions.size)
    }

    @Test
    fun legacyPlacementSurvivesUntilMeterIsExplicitlyApplied() {
        val legacy = ScorePage(symbols = listOf(
            ScoreSymbol(type = SymbolType.NOTE_QUARTER, x = 170f, y = 140f),
            ScoreSymbol(type = SymbolType.NOTE_QUARTER, x = 140f, y = 155f),
            ScoreSymbol(type = SymbolType.BAR_SINGLE, x = 205f, y = 136f)
        ))
        assertEquals(legacy, legacy.withRhythmPositions())
        val migrated = checkNotNull(legacy.withStaffMeter(0, StaffMeter.DEFAULT))
        val rhythm = checkNotNull(migrated.staffRhythm(0))
        assertEquals(2, migrated.symbols.size)
        assertEquals(legacy.symbols[1].id, migrated.symbols.first().id)
        assertEquals(1, rhythm.layout(migrated.generateStaves().first()).barPositions.size)
    }

    private fun pageWith(types: List<SymbolType>, meter: String = "2/4"): ScorePage =
        ScorePage(staffMeters = listOf(meter), symbols = types.mapIndexed { index, type ->
            note(type, "note-$index")
        })

    private fun note(type: SymbolType, id: String): ScoreSymbol =
        ScoreSymbol(id = id, type = type, x = 100f, y = 155f, rhythmStaff = 0,
            rhythmMeasure = 0, rhythmGroup = id)
}
