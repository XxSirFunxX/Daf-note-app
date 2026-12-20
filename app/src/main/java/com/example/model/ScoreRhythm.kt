package com.example.model

import java.math.BigInteger

/** Duration expressed as an exact fraction of a whole note. */
data class NoteLength private constructor(
    val numerator: BigInteger,
    val denominator: BigInteger
) : Comparable<NoteLength> {
    operator fun plus(other: NoteLength): NoteLength = of(
        numerator * other.denominator + other.numerator * denominator,
        denominator * other.denominator
    )

    operator fun minus(other: NoteLength): NoteLength = of(
        numerator * other.denominator - other.numerator * denominator,
        denominator * other.denominator
    )

    override fun compareTo(other: NoteLength): Int =
        (numerator * other.denominator).compareTo(other.numerator * denominator)

    override fun toString(): String = if (denominator == BigInteger.ONE) "$numerator"
        else "$numerator/$denominator"

    companion object {
        val ZERO = of(BigInteger.ZERO, BigInteger.ONE)

        fun parse(text: String?): NoteLength? {
            val parts = fractionParts(text) ?: return null
            return of(parts.first.toBigInteger(), parts.second.toBigInteger())
        }

        private fun of(top: BigInteger, bottom: BigInteger): NoteLength {
            val gcd = top.gcd(bottom)
            return NoteLength(top / gcd, bottom / gcd)
        }
    }
}

data class StaffMeter private constructor(val beats: Int, val beatUnit: Int) {
    val capacity: NoteLength get() = NoteLength.parse(toString())!!

    override fun toString(): String = "$beats/$beatUnit"

    companion object {
        val DEFAULT = StaffMeter(2, 4)

        fun parse(text: String?): StaffMeter? {
            val (beats, unit) = fractionParts(text, allowWhole = false) ?: return null
            if (beats > 64 || unit > 64 || (unit and (unit - 1)) != 0) return null
            return StaffMeter(beats, unit)
        }

        fun fromSymbol(type: SymbolType, text: String? = null): StaffMeter? = when (type) {
            SymbolType.TIME_2_4 -> DEFAULT
            SymbolType.TIME_3_4 -> StaffMeter(3, 4)
            SymbolType.TIME_4_4 -> StaffMeter(4, 4)
            SymbolType.TIME_6_8 -> StaffMeter(6, 8)
            SymbolType.TIME_7_8 -> StaffMeter(7, 8)
            SymbolType.TIME_CUSTOM -> parse(text)
            else -> null
        }
    }
}

private fun fractionParts(text: String?, allowWhole: Boolean = true): Pair<Int, Int>? {
    val parts = text?.trim()?.split('/') ?: return null
    if (parts.size != 2 && !(allowWhole && parts.size == 1)) return null
    fun positiveInt(value: String): Int? {
        val normalized = value.trim().map { it.digitToIntOrNull() ?: return null }.joinToString("")
        return normalized.toIntOrNull()?.takeIf { it > 0 }
    }
    val top = positiveInt(parts[0]) ?: return null
    val bottom = if (parts.size == 2) positiveInt(parts[1]) ?: return null else 1
    return top to bottom
}

fun ScoreSymbol.noteLength(): NoteLength? {
    NoteLength.parse(durationValue)?.let { return it }
    val value = when (type) {
        SymbolType.NOTE_WHOLE, SymbolType.REST_WHOLE -> "1"
        SymbolType.NOTE_HALF, SymbolType.REST_HALF -> "1/2"
        SymbolType.NOTE_QUARTER, SymbolType.REST_QUARTER -> "1/4"
        SymbolType.NOTE_EIGHTH, SymbolType.REST_EIGHTH -> "1/8"
        SymbolType.NOTE_SIXTEENTH, SymbolType.REST_SIXTEENTH -> "1/16"
        SymbolType.NOTE_THIRTYSECOND, SymbolType.REST_THIRTYSECOND -> "1/32"
        SymbolType.NOTE_SIXTYFOURTH, SymbolType.REST_SIXTYFOURTH -> "1/64"
        else -> return null
    }
    return NoteLength.parse(value)
}

internal data class RhythmEvent(val group: String, val length: NoteLength)

internal data class RhythmMeasure(val index: Int, val events: List<RhythmEvent>) {
    val used: NoteLength = events.fold(NoteLength.ZERO) { total, event -> total + event.length }
}

internal data class StaffRhythm(
    val meter: StaffMeter,
    val measures: List<RhythmMeasure>
) {
    val entryMeasure: Int
        get() {
            var next = 0
            for (measure in measures) {
                if (measure.index != next || measure.used != meter.capacity) break
                next++
            }
            return next
        }

    val remaining: NoteLength
        get() = meter.capacity - (measures.find { it.index == entryMeasure }?.used ?: NoteLength.ZERO)

    fun layout(staff: StaffSystem): StaffRhythmLayout {
        val entry = entryMeasure
        val indexes = (measures.map { it.index } + entry).distinct().sorted()
        val measuresByIndex = measures.associateBy { it.index }
        val columnCount = measures.sumOf { it.events.size + 1 } + if (entry in measuresByIndex) 1 else 2
        val start = staff.left + 49f
        val spacing = ((staff.right - start - 12f) / (columnCount - 1)).coerceIn(0f, 35f)
        val eventPositions = mutableMapOf<String, Float>()
        val barPositions = mutableListOf<Float>()
        var column = 0
        var cursorX = start
        for (index in indexes) {
            val measure = measuresByIndex[index]
            for (event in measure?.events.orEmpty()) {
                eventPositions[event.group] = start + column++ * spacing
            }
            if (index == entry) cursorX = start + column++ * spacing
            if (measure?.used == meter.capacity) barPositions.add(start + column * spacing)
            column++
        }
        return StaffRhythmLayout(eventPositions, barPositions, cursorX)
    }
}

internal data class StaffRhythmLayout(
    val eventPositions: Map<String, Float>,
    val barPositions: List<Float>,
    val cursorX: Float
)

internal fun ScorePage.staffRhythm(index: Int): StaffRhythm? {
    val meter = StaffMeter.parse(staffMeters.getOrNull(index)) ?: return null
    val measures = symbols.asSequence()
        .filter { it.rhythmStaff == index && it.rhythmMeasure != null && it.rhythmGroup != null }
        .groupBy { it.rhythmMeasure!! }
        .toSortedMap()
        .map { (measure, symbols) ->
            val events = symbols.distinctBy { it.rhythmGroup }.mapNotNull { symbol ->
                symbol.noteLength()?.let { RhythmEvent(symbol.rhythmGroup!!, it) }
            }
            RhythmMeasure(measure, events)
        }
    return StaffRhythm(meter, measures)
}

internal fun ScorePage.withRhythmPositions(): ScorePage {
    if (staffMeters.isEmpty()) return this
    val positions = generateStaves().associate { staff ->
        staff.index to staffRhythm(staff.index)?.layout(staff)?.eventPositions.orEmpty()
    }
    return copy(symbols = symbols.map { symbol ->
        val staff = symbol.rhythmStaff ?: return@map symbol
        val group = symbol.rhythmGroup ?: return@map symbol
        val x = positions[staff]?.get(group) ?: return@map symbol
        if (x == symbol.x) symbol else symbol.copy(x = x)
    })
}

internal fun ScorePage.nearestStaff(y: Float): StaffSystem? =
    generateStaves().minByOrNull { kotlin.math.abs((it.line1Y + it.line4Y) / 2f - y) }

/** Reinterpret a legacy row only if its existing symbols describe an unambiguous rhythm. */
internal fun ScorePage.withStaffMeter(index: Int, meter: StaffMeter): ScorePage? {
    val staves = generateStaves()
    if (index !in staves.indices) return null
    val meters = List(stavesCount) { if (it == index) meter.toString() else staffMeters.getOrNull(it) }
    val rhythm = staffRhythm(index)
    if (rhythm != null) {
        return if (rhythm.measures.any { it.used > meter.capacity }) null
        else copy(staffMeters = meters).withRhythmPositions()
    }

    val rowSymbols = symbols.filter { symbol ->
        staves.minByOrNull { kotlin.math.abs((it.line1Y + it.line4Y) / 2f - symbol.y) }?.index == index
    }
    val timed = rowSymbols.filter { it.noteLength() != null }
    val oldBars = rowSymbols.filter { it.category == SymbolCategory.BAR_LINES }
    val oldMeters = rowSymbols.filter { it.category == SymbolCategory.TIME_SIGNATURES }
    if (oldBars.any { it.type != SymbolType.BAR_SINGLE } || oldMeters.size > 1) return null
    if (oldMeters.any { sign -> timed.any { it.x <= sign.x } }) return null

    val updated = mutableMapOf<String, ScoreSymbol>()
    val replaced = oldMeters.mapTo(mutableSetOf()) { it.id }
    var measure = 0
    var used = NoteLength.ZERO
    var canReplaceBar = false
    for (column in (timed + oldBars).groupBy { it.x }.toSortedMap().values) {
        val bar = column.singleOrNull { it.type == SymbolType.BAR_SINGLE }
        if (bar != null) {
            if (column.size != 1 || !canReplaceBar) return null
            replaced.add(bar.id)
            canReplaceBar = false
            continue
        }
        val first = column.first()
        val duration = first.noteLength() ?: return null
        if (column.any { it.noteLength() != duration } ||
            (column.size > 1 && column.any { it.category == SymbolCategory.RESTS })
        ) return null
        used += duration
        if (used > meter.capacity) return null
        for (symbol in column) {
            updated[symbol.id] = symbol.copy(
                durationValue = duration.toString(),
                rhythmStaff = index,
                rhythmMeasure = measure,
                rhythmGroup = first.id
            )
        }
        canReplaceBar = used == meter.capacity
        if (canReplaceBar) {
            used = NoteLength.ZERO
            measure++
        }
    }
    val originalPositions = symbols.filterNot { it.id in replaced }
    val insertionOrder = updated.values.toList()
    val convertedSymbols = originalPositions.filterNot { it.id in updated } + insertionOrder
    return copy(staffMeters = meters, symbols = convertedSymbols).withRhythmPositions()
}
