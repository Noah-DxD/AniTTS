package dev.animetts.tts

import dev.animetts.tts.NavigationVariations.Style

/**
 * The most common Google Maps instructions have complete phrases in [NavigationPhrases]. For the rest,
 * Kaoruko changes the register of a recognized instruction at its very end. Keep the
 * source prefix verbatim, including earlier actions, units, qualifiers and particles.
 * Never rebuild an instruction from a lossy bag of slots.
 */
internal object NavigationVariations {
    /** Names and order are part of the library format. Only add new styles at the end. */
    enum class Style { ORIGINAL, DIRECT, GENTLE, ENCOURAGING, WARM }
    enum class Context { ROUTINE, ADVANCE, URGENT, ARRIVAL }
    data class Wording(val style: Style, val text: String)

    /** How many wordings of one instruction take turns. The owner can change it at any time. */
    enum class Variety(val wordings: Int) {
        SIMPLE(1), VARIED(3), RICH(Style.entries.size);

        /** The wording closest to Google Maps stays. The first additions differ from it the most. */
        fun of(candidates: List<NavigationLibrary.Take>): List<NavigationLibrary.Take> {
            val texts = texts(candidates).toSet()
            return candidates.filter { it.wording.text in texts }
        }

        fun texts(candidates: List<NavigationLibrary.Take>): List<String> =
            candidates.sortedBy { preference.indexOf(it.wording.style) }.map { it.wording.text }.distinct().take(wordings)
    }
    private val preference = listOf(Style.ORIGINAL, Style.WARM, Style.GENTLE, Style.DIRECT, Style.ENCOURAGING)

    // Longest match first. The three forms are a short cue, a close reminder and a
    // suggestion inclusive of the driver. No extra timing, direction or safety claims.
    private val endings = linkedMapOf(
        "進みます" to listOf("進んで", "進んでね", "進みましょう"),
        "曲がります" to listOf("曲がって", "曲がってね", "曲がりましょう"),
        "入ります" to listOf("入って", "入ってね", "入りましょう"),
        "はいります" to listOf("はいって", "はいってね", "はいりましょう"),
        "降ります" to listOf("降りて", "降りてね", "降りましょう"),
        "乗ります" to listOf("乗って", "乗ってね", "乗りましょう"),
        "出ます" to listOf("出て", "出てね", "出ましょう"),
        "します" to listOf("して", "してね", "しましょう"),
        "しました" to listOf("したよ", "しましたね", "しましたよ"),
        "着きました" to listOf("着いたよ", "着きましたね", "着きましたよ"),
        "更新されました" to listOf("更新されたよ", "更新されましたね", "更新されましたよ"),
        "です" to listOf("だよ", "ですよ", "ですね"),
        "進む" to listOf("進んで", "進んでね", "進みましょう"),
        "出る" to listOf("出て", "出てね", "出ましょう"),
        "右折" to listOf("右折して", "右折してね", "右折しましょう"),
        "左折" to listOf("左折して", "左折してね", "左折しましょう"),
        "直進" to listOf("直進して", "直進してね", "直進しましょう"),
    )

    // The legacy dialogue grammar consumes 車線 as a lane selection before testing keep.
    private val keepLane = Regex("^(?:右|左|中央)車線を(?:キープ|維持)してください[。．.]?$")

    /** The original first, then the other wordings to record. */
    fun forText(source: String): List<Wording> {
        NavigationPackArchive.validateText(source)
        val phrases = NavigationPhrases.forText(source)
        if (phrases.isEmpty()) return endings(source)
        return (listOf(Wording(Style.ORIGINAL, source)) + phrases).sortedBy { preference.indexOf(it.style) }
    }

    /** A wording that a library may contain for [source]. Includes those of libraries made before the phrases. */
    fun find(source: String, style: String, text: String): Wording? {
        NavigationPackArchive.validateText(source)
        if (style == Style.ORIGINAL.name) return if (text == source) Wording(Style.ORIGINAL, source) else null
        return (NavigationPhrases.forText(source) + endings(source)).find { it.style.name == style && it.text == text }
    }

    private fun endings(source: String): List<Wording> {
        val original = Wording(Style.ORIGINAL, source)
        if (source.length > 400 || source.any(Char::isISOControl) ||
            (NavigationDialogue.parse(source) == null && NavigationText.parse(source) == null && !keepLane.matches(source))
        ) return listOf(original)
        val body = source.trimEnd().removeSuffix("。").removeSuffix("．").removeSuffix(".")
        val alternatives = when {
            // Reserve encouragement for confirmed arrivals. Never imply arrival on approach.
            body == "目的地に到着しました" || body == "目的地に着きました" ->
                listOf("目的地に着いたよ", "目的地に着いたね。お疲れさま", "目的地に到着しましたよ")
            body.endsWith("右折します") || body.endsWith("左折します") ->
                listOf(body.removeSuffix("します") + "して", body.removeSuffix("折します") + "に曲がってね",
                    body.removeSuffix("します") + "しましょう")
            body.endsWith("てください") || body.endsWith("でください") -> {
                val stem = body.removeSuffix("ください")
                listOf(stem, stem + "ね", stem + "くださいね")
            }
            else -> {
                val (ending, forms) = endings.entries.firstOrNull { body.endsWith(it.key) }
                    ?: return listOf(original)
                forms.map { body.removeSuffix(ending) + it }
            }
        }
        return (listOf(original) + alternatives.mapIndexed { i, text ->
            Wording(Style.entries[i + 1], "$text。")
        }).distinctBy { it.text }
    }

    // Extract a separate distance for delivery. The bank still receives the exact input.
    private val leadingDistance = Regex(
        """^[\p{Zs}\t]*(?:(?:あと|約|およそ)[\p{Zs}\t]*)?(${NavigationText.NUMERAL})[\p{Zs}\t]*(${NavigationText.UNITS})[\p{Zs}\t]*(?:先|進んだ後|進んだ先)"""
    )
    fun context(source: String): Context {
        val metres = leadingDistance.find(source)?.let { NavigationText.distance(it.groupValues[1], it.groupValues[2]) }
            ?.let { it.value.toBigDecimal().movePointRight(if (it.unit == NavigationUnit.KILOMETRES) 3 else 0) }
        return when {
            source.contains("すぐに") || source.startsWith("ここで") || (metres != null && metres <= 50.toBigDecimal()) ||
                source.contains("続いて") -> Context.URGENT
            source.contains("目的地") || source.contains("到着") -> Context.ARRIVAL
            source.contains("先") || source.contains("進んだ後") -> Context.ADVANCE
            else -> Context.ROUTINE
        }
    }
}

/** Per playback session. Prediction and failed reads must never consume the next take. */
internal class KaorukoDelivery {
    private val recent = ArrayDeque<NavigationLibrary.Take>()

    /** [reserved] takes are prepared but not played yet. They only spread the styles over the instructions ahead. */
    fun choose(candidates: List<NavigationLibrary.Take>, context: NavigationVariations.Context,
               variety: NavigationVariations.Variety = NavigationVariations.Variety.RICH,
               reserved: List<NavigationLibrary.Take> = emptyList()): NavigationLibrary.Take {
        val urgent = context == NavigationVariations.Context.URGENT
        val order = when (context) {
            NavigationVariations.Context.URGENT -> listOf(Style.DIRECT, Style.GENTLE, Style.ORIGINAL, Style.WARM, Style.ENCOURAGING)
            NavigationVariations.Context.ADVANCE -> listOf(Style.ENCOURAGING, Style.GENTLE, Style.WARM, Style.ORIGINAL, Style.DIRECT)
            NavigationVariations.Context.ARRIVAL -> listOf(Style.GENTLE, Style.ENCOURAGING, Style.WARM, Style.ORIGINAL, Style.DIRECT)
            NavigationVariations.Context.ROUTINE -> listOf(Style.GENTLE, Style.DIRECT, Style.WARM, Style.ENCOURAGING, Style.ORIGINAL)
        }
        val styles = recent + reserved
        return variety.of(if (urgent) short(candidates) else candidates).minWith(compareBy<NavigationLibrary.Take>(
            { candidate -> recent.indexOfLast { it.wording.text == candidate.wording.text } },
            { candidate -> recent.indexOfLast { it.sha256 == candidate.sha256 } },
            { candidate -> styles.indexOfLast { it.wording.style == candidate.wording.style } },
            { if (urgent) it.size else 0 },
            { order.indexOf(it.wording.style) },
            { it.number },
        ))
    }

    /** Close to a turn, nothing may take much longer than the sentence from Google Maps. */
    private fun short(candidates: List<NavigationLibrary.Take>): List<NavigationLibrary.Take> {
        val usual = candidates.filter { it.wording.style == Style.ORIGINAL }.ifEmpty { candidates }.minOf { it.size }
        return candidates.filter { it.wording.style == Style.ORIGINAL || it.size <= usual * 5L / 4 }
    }

    fun delivered(take: NavigationLibrary.Take) {
        if (recent.size == 128) recent.removeFirst()
        recent.addLast(take)
    }
}
