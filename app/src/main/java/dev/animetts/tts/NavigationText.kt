package dev.animetts.tts

enum class NavigationUnit(val spokenText: String) {
    METRES("メートル"), KILOMETRES("キロメートル"),
}

data class NavigationDistance(val value: String, val unit: NavigationUnit, val approximate: Boolean = false) {
    val text: String get() = (if (approximate) "およそ" else "") + value + unit.spokenText

    // Keep the observed written Japanese for 進んだ後. Older templates retain their v0.9 keys.
    internal fun withSuffix(suffix: String): String {
        if (suffix != "進んだ後") return text + suffix
        val digits = "零一二三四五六七八九"
        val places = listOf("", "十", "百", "千")
        val whole = value.substringBefore('.')
        return buildString {
            if (approximate) append("およそ")
            if (whole == "0") append(digits[0])
            for ((index, char) in whole.withIndex()) {
                val place = whole.lastIndex - index
                if (char == '0') continue
                if (char != '1' || place == 0) append(digits[char - '0'])
                append(places[place])
            }
            if ('.' in value) {
                append('点')
                for (char in value.substringAfter('.')) append(digits[char - '0'])
            }
            append(unit.spokenText)
            append(suffix)
        }
    }
}

enum class NavigationManeuver {
    TURN_LEFT, TURN_RIGHT, STRAIGHT, KEEP_LEFT, KEEP_RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT,
    SHARP_LEFT, SHARP_RIGHT, U_TURN, MERGE, ENTER_MOTORWAY, LEAVE_MOTORWAY, TAKE_EXIT,
    ENTER_ROUNDABOUT, LEAVE_ROUNDABOUT, CONTINUE_ROUNDABOUT, ARRIVE, HEAD_TOWARD, LANE_LEFT, LANE_RIGHT,
}

enum class NavigationNameKind { STREET, ROAD_NUMBER, MOTORWAY, DESTINATION }

sealed interface NavigationSegment {
    val text: String
    val distance: NavigationDistance?
    val maneuver: NavigationManeuver?

    data class Fixed(
        override val text: String,
        override val distance: NavigationDistance? = null,
        override val maneuver: NavigationManeuver? = null,
        val exitNumber: Int? = null,
    ) : NavigationSegment

    data class Dynamic(
        override val text: String,
        val name: String,
        val context: String,
        val kind: NavigationNameKind = NavigationNameKind.STREET,
        override val maneuver: NavigationManeuver? = null,
        override val distance: NavigationDistance? = null,
    ) : NavigationSegment
}

data class NavigationInstruction(val text: String, val segments: List<NavigationSegment>) {
    /** For composition only. Never collapse a name into a fixed clip that bypasses review. */
    internal fun preferPreparedTail(available: (String) -> Boolean): NavigationInstruction {
        if (segments.size < 3 || segments.first().distance == null ||
            segments.any { it !is NavigationSegment.Fixed }) return this
        val tail = segments.drop(1).joinToString("") { it.text }
        if (!available(tail)) return this
        return copy(segments = listOf(segments.first(), NavigationSegment.Fixed(tail)))
    }
}

/**
 * Parses complete, recognized Japanese requests. Hybrids can split at an original clause
 * boundary. A clause with a name keeps its particle and action for pronunciation context.
 */
object NavigationText {
    private const val SPACE = "[ 　]"
    internal const val NUMERAL = "[0-9０-９〇零一二三四五六七八九十百千.．点・]{1,14}"
    internal const val UNITS = "キロメートル|キロ|㎞|[kKｋＫ][mMｍＭ]|メートル|㍍|[mMｍＭ]"
    private const val DISTANCE = "($NUMERAL)$SPACE*($UNITS)"
    private const val NAME_CHAR = "[\\p{L}\\p{Nd}々・ー‐‑－-]"
    private const val NAME = "$NAME_CHAR+(?:$SPACE$NAME_CHAR+)*"

    private val separators = Regex("[、，,。]|(?<=[すいた])[.．]")
    private val spacedRepeat = Regex("^再び$SPACE+(?=[左右](?:車線を通行します|折します|折して)$)")
    private val distanceAhead = Regex("$DISTANCE$SPACE*(先|進んだ先|のち|進んだ後)")
    private val afterAction = Regex("$DISTANCE$SPACE*進んだ後$SPACE*(.+)")
    private val distanceAction = Regex("$DISTANCE$SPACE*(先|進んだ先|のち)(を|で)?$SPACE*(.+)")
    private val distanceProgress = Regex("$DISTANCE$SPACE*(進んでください|進みます|進み|進んで)")
    private val speed = Regex("(制限速度は(?:時速)?)$SPACE*($NUMERAL)$SPACE*(キロメートル毎時です|キロメートルです|キロです)")
    private val roundaboutExit = Regex("(ラウンドアバウト|環状交差点|ロータリー)(で|の)(第?)($NUMERAL)(番目の出口|番出口)(から出てください|を出てください|を出ます|から出て|を出て)")
    private val ordinalExit = Regex("(?:出口は$SPACE*($NUMERAL)番目です|($NUMERAL)番目の出口を出て)")
    private val genericLocation = Regex("(次の交差点|次の信号|交差点|信号|突き当たり|橋を渡った先)(を|で)(.+)")
    private val namedDistance = Regex("($NAME)を$SPACE*$DISTANCE$SPACE*(進んでください|進みます|進み|進んで|進んだ後)")
    private val namedArrival = Regex("(目的地|経由地)の($NAME)に到着しました")
    private val destinationDirection = Regex("($NAME)方面(?:へ進んでください|に進んでください|です)")
    private val namedParticles = Regex("から|を|で|に|へ")
    private val nameShape = Regex(NAME)
    private val roadNumber = Regex(
        "(?:(?:国道|都道|道道|府道|県道|市道|町道|村道|主要地方道)?[0-9０-９〇零一二三四五六七八九十百千]+号(?:線)?|[ECＢBＥＣＫK][0-9０-９]{1,3}[A-Za-zＡ-Ｚａ-ｚ]?)",
    )
    private val streetEndings = listOf(
        "通り", "街道", "道路", "道", "線", "交差点", "橋", "入口", "出口", "ランプ",
        "インターチェンジ", "ジャンクション", "トンネル", "ロータリー", "バイパス",
    )
    private val motorwayEndings = listOf("高速道路", "自動車道", "高速", "首都高", "中央道", "道央道")
    private val motorwayNames = setOf("東名", "新東名", "名神", "新名神", "阪神高速")
    private val ambiguousNames = setOf("この通り", "その通り", "あの通り", "次の通り", "本道", "道路", "交差点", "トンネル", "入口", "出口")
    private val clauseWords = listOf(
        "を", "してください", "しない", "ではなく", "と言", "と書", "という", "の場合",
        "左折", "右折", "そのまま", "この先", "進んで", "進んだ後", "入って", "到着しました", "近くに", "住んで",
    )
    private val placeEndings = listOf("駅", "空港", "公園", "港", "神社", "学校", "市役所")
    private val terminalPunctuation = setOf('。', '．', '.')
    private val digits = "〇一二三四五六七八九"

    private val terminalActions = NavigationCatalog.basicManeuvers + mapOf(
        "左折します" to NavigationManeuver.TURN_LEFT,
        "右折します" to NavigationManeuver.TURN_RIGHT,
        "左車線を通行します" to NavigationManeuver.LANE_LEFT,
        "右車線を通行します" to NavigationManeuver.LANE_RIGHT,
        "左折です" to NavigationManeuver.TURN_LEFT,
        "右折です" to NavigationManeuver.TURN_RIGHT,
        "左に曲がってください" to NavigationManeuver.TURN_LEFT,
        "右に曲がってください" to NavigationManeuver.TURN_RIGHT,
        "左方向です" to NavigationManeuver.TURN_LEFT,
        "右方向です" to NavigationManeuver.TURN_RIGHT,
        "左へ進んでください" to NavigationManeuver.KEEP_LEFT,
        "右へ進んでください" to NavigationManeuver.KEEP_RIGHT,
        "左へ進んで下さい" to NavigationManeuver.SLIGHT_LEFT,
        "右へ進んで下さい" to NavigationManeuver.SLIGHT_RIGHT,
        "左後ろ側へ曲がってください" to NavigationManeuver.SHARP_LEFT,
        "右後ろ側へ曲がってください" to NavigationManeuver.SHARP_RIGHT,
        "左側を走行してください" to NavigationManeuver.KEEP_LEFT,
        "右側を走行してください" to NavigationManeuver.KEEP_RIGHT,
        "そのまま直進してください" to NavigationManeuver.STRAIGHT,
        "そのまま進んでください" to NavigationManeuver.STRAIGHT,
        "まっすぐ進んで下さい" to NavigationManeuver.STRAIGHT,
        "道なりに進んで下さい" to NavigationManeuver.STRAIGHT,
        "Uターンしてください" to NavigationManeuver.U_TURN,
        "Uターンして下さい" to NavigationManeuver.U_TURN,
        "環状交差点に入って下さい" to NavigationManeuver.ENTER_ROUNDABOUT,
    )
    private val continuingActions = mapOf(
        "左折して" to NavigationManeuver.TURN_LEFT,
        "右折して" to NavigationManeuver.TURN_RIGHT,
        "左に曲がって" to NavigationManeuver.TURN_LEFT,
        "右に曲がって" to NavigationManeuver.TURN_RIGHT,
        "直進して" to NavigationManeuver.STRAIGHT,
        "合流して" to NavigationManeuver.MERGE,
        "Ｕターンして" to NavigationManeuver.U_TURN,
        "Uターンして" to NavigationManeuver.U_TURN,
    )

    private enum class Lead { AHEAD, DISTANCE, SEQUENCE }
    private data class Clause(val segment: NavigationSegment, val lead: Lead? = null)
    private val immediateModifiers = listOf("すぐに", "まもなく", "間もなく", "再び", "ここで")
    private val latinStreet = Regex("[\\p{IsLatin}][\\p{IsLatin} -]{1,39}")

    fun parse(text: String): NavigationInstruction? {
        if (text.isEmpty() || text.length > 256 || text.any { it.isISOControl() }) return null
        val trimmed = text.trim()
        val last = trimmed.lastOrNull() ?: return null
        val body = if (last in terminalPunctuation) trimmed.dropLast(1) else trimmed
        val parts = body.split(separators).map(String::trim)
        if (parts.size > 6 || parts.any(String::isEmpty)) return null
        val punctuation = separators.findAll(body).map { if (it.value.single() in terminalPunctuation) "。" else "、" }.toList() + "。"
        val canonicalBody = parts.indices.joinToString("") { parts[it] + punctuation[it] }.dropLast(1)
        if (canonicalBody in NavigationCatalog.announcements) {
            val phrase = "$canonicalBody。"
            val maneuver = if (canonicalBody.endsWith("到着しました")) NavigationManeuver.ARRIVE else null
            return NavigationInstruction(phrase, listOf(NavigationSegment.Fixed(phrase, maneuver = maneuver)))
        }

        val segments = ArrayList<NavigationSegment>(parts.size)
        var previousLead: Lead? = null
        var hasAction = false
        for ((index, part) in parts.withIndex()) {
            val terminal = punctuation[index] == "。"
            val clause = parseClause(part, terminal) ?: return null
            when (clause.lead) {
                Lead.SEQUENCE -> if (!hasAction || previousLead != null) return null
                Lead.AHEAD -> if (previousLead != null) return null
                Lead.DISTANCE -> if (previousLead == Lead.DISTANCE) return null
                null -> hasAction = true
            }
            segments += clause.segment
            previousLead = clause.lead
        }
        return NavigationInstruction(segments.joinToString("") { it.text }, segments)
    }

    private fun parseClause(raw: String, terminal: Boolean): Clause? {
        val punctuation = if (terminal) "。" else "、"
        val numberPhrase = raw.removePrefix("およそ").trimStart(' ', '　')
        val approximate = numberPhrase != raw
        if (!terminal) {
            distanceAhead.matchEntire(numberPhrase)?.let { match ->
                val distance = distance(match.groupValues[1], match.groupValues[2], approximate) ?: return null
                return Clause(NavigationSegment.Fixed(distance.withSuffix(match.groupValues[3]) + punctuation, distance), Lead.DISTANCE)
            }
            if (raw in setOf("この先", "まもなく", "間もなく")) {
                return Clause(NavigationSegment.Fixed(raw + punctuation), Lead.AHEAD)
            }
            if (raw in setOf("続いて", "その後", "そのご")) return Clause(NavigationSegment.Fixed(raw + punctuation), Lead.SEQUENCE)
        }

        val action = modifiedAction(raw, terminal) ?: NavigationCatalog.roundaboutManeuvers[raw]
        if (action != null) return Clause(NavigationSegment.Fixed(raw.replace(spacedRepeat, "再び") + punctuation, maneuver = action))
        if (raw in NavigationCatalog.announcements) {
            val arrival = NavigationManeuver.ARRIVE.takeIf { raw.endsWith("到着しました") }
            return Clause(NavigationSegment.Fixed(raw + punctuation, maneuver = arrival))
        }

        genericLocation.matchEntire(raw)?.let { match ->
            action(match.groupValues[3], terminal)?.let {
                return Clause(NavigationSegment.Fixed(raw + punctuation, maneuver = it))
            }
        }
        distanceAction.matchEntire(numberPhrase)?.let { match ->
            val distance = distance(match.groupValues[1], match.groupValues[2], approximate) ?: return null
            action(match.groupValues[5], terminal)?.let {
                return Clause(NavigationSegment.Fixed(
                    distance.text + match.groupValues[3] + match.groupValues[4] + match.groupValues[5] + punctuation,
                    distance, it,
                ))
            }
        }
        // Without an explicit pause keep the whole distance + action together.
        afterAction.matchEntire(numberPhrase)?.let { match ->
            val distance = distance(match.groupValues[1], match.groupValues[2], approximate) ?: return null
            val tail = match.groupValues[3]
            val maneuver = modifiedAction(tail, terminal) ?: return null
            return Clause(NavigationSegment.Fixed(distance.withSuffix("進んだ後") + tail + punctuation, distance, maneuver))
        }
        distanceProgress.matchEntire(numberPhrase)?.let { match ->
            val distance = distance(match.groupValues[1], match.groupValues[2], approximate) ?: return null
            val tail = match.groupValues[3]
            if (terminal && tail in setOf("進み", "進んで")) return null
            return Clause(NavigationSegment.Fixed(distance.text + tail + punctuation, distance, NavigationManeuver.STRAIGHT))
        }
        speed.matchEntire(raw)?.let { match ->
            val number = normalizeNumber(match.groupValues[2]) ?: return null
            return Clause(NavigationSegment.Fixed(match.groupValues[1] + number + match.groupValues[3] + punctuation))
        }
        roundaboutExit.matchEntire(raw)?.let { match ->
            val circle = match.groupValues[1]
            val particle = match.groupValues[2]
            val ordinal = match.groupValues[3]
            val number = match.groupValues[4]
            val noun = match.groupValues[5]
            val tail = match.groupValues[6]
            val exit = normalizeNumber(number)?.toIntOrNull()?.takeIf { it in 1..10 } ?: return null
            if (terminal && tail.endsWith("て")) return null
            return Clause(NavigationSegment.Fixed(
                circle + particle + ordinal + exit + noun + tail + punctuation,
                maneuver = NavigationManeuver.TAKE_EXIT,
                exitNumber = exit,
            ))
        }
        ordinalExit.matchEntire(raw)?.let { match ->
            val statedExit = match.groupValues[1]
            val exit = normalizeNumber(statedExit.ifEmpty { match.groupValues[2] })?.toIntOrNull()?.takeIf { it in 1..10 }
                ?: return null
            val phrase = if (statedExit.isEmpty()) "${exit}番目の出口を出て" else "出口は${exit}番目です"
            return Clause(NavigationSegment.Fixed(phrase + punctuation, maneuver = NavigationManeuver.TAKE_EXIT, exitNumber = exit))
        }
        namedDistance.matchEntire(raw)?.let { match ->
            val name = match.groupValues[1]
            val kind = roadKind(name) ?: return null
            val distance = distance(match.groupValues[2], match.groupValues[3]) ?: return null
            val tail = match.groupValues[4]
            if (terminal && tail in setOf("進み", "進んで", "進んだ後")) return null
            val clause = named(name + "を" + distance.withSuffix(tail) + punctuation, name, kind,
                NavigationManeuver.STRAIGHT, "object", distance)
            return if (tail == "進んだ後") clause.copy(lead = Lead.DISTANCE) else clause
        }
        namedArrival.matchEntire(raw)?.let { match ->
            val name = match.groupValues[2]
            if (!validName(name)) return null
            return named(raw + punctuation, name, NavigationNameKind.DESTINATION, NavigationManeuver.ARRIVE, "arrival")
        }
        destinationDirection.matchEntire(raw)?.let { match ->
            val name = match.groupValues[1]
            if (!validName(name)) return null
            return named(raw + punctuation, name, NavigationNameKind.DESTINATION, NavigationManeuver.HEAD_TOWARD, "toward")
        }

        return namedManeuver(raw, punctuation, terminal)
    }

    private fun action(text: String, terminal: Boolean): NavigationManeuver? =
        terminalActions[text] ?: if (terminal) null else continuingActions[text]

    private fun modifiedAction(text: String, terminal: Boolean): NavigationManeuver? =
        action(text, terminal) ?: immediateModifiers.firstOrNull(text::startsWith)?.let {
            action(text.removePrefix(it).trimStart(' ', '　'), terminal)
        }

    private fun namedManeuver(raw: String, punctuation: String, terminal: Boolean): Clause? {
        for (particle in namedParticles.findAll(raw)) {
            val name = raw.substring(0, particle.range.first)
            val suffix = raw.substring(particle.range.last + 1)
            val towardTurn = particle.value == "へ" && suffix in setOf("左折します", "右折します")
            val kind = roadKind(name) ?: if (towardTurn && latinStreet.matches(name) && validName(name))
                NavigationNameKind.STREET else continue
            val maneuver = when (particle.value) {
                "を", "で" -> action(suffix, terminal)?.takeIf {
                    it in setOf(NavigationManeuver.TURN_LEFT, NavigationManeuver.TURN_RIGHT, NavigationManeuver.STRAIGHT, NavigationManeuver.KEEP_LEFT, NavigationManeuver.KEEP_RIGHT)
                } ?: when (suffix) {
                    "進んでください", "渡ってください", "進みます" -> NavigationManeuver.STRAIGHT.takeIf { particle.value == "を" }
                    "降りてください" -> NavigationManeuver.LEAVE_MOTORWAY.takeIf { particle.value == "を" && kind == NavigationNameKind.MOTORWAY }
                    else -> null
                }
                "に" -> when (suffix) {
                    "入ってください", "入ります" -> NavigationManeuver.ENTER_MOTORWAY.takeIf { kind != NavigationNameKind.STREET }
                    "合流してください", "合流します" -> NavigationManeuver.MERGE
                    else -> null
                }
                "から" -> NavigationManeuver.TAKE_EXIT.takeIf { suffix in setOf("出てください", "出ます") }
                "へ" -> if (towardTurn) action(suffix, terminal)
                    else NavigationManeuver.HEAD_TOWARD.takeIf { suffix == "進んでください" }
                else -> null
            } ?: continue
            return named(raw + punctuation, name, kind, maneuver, particle.value)
        }
        return null
    }

    private fun named(
        text: String,
        name: String,
        kind: NavigationNameKind,
        maneuver: NavigationManeuver,
        relation: String,
        distance: NavigationDistance? = null,
    ): Clause = Clause(NavigationSegment.Dynamic(
        text,
        name,
        "${kind.name.lowercase()}/${maneuver.name.lowercase()}/$relation",
        kind,
        maneuver,
        distance,
    ))

    private fun validName(name: String): Boolean {
        if (name.length !in 2..40 || !nameShape.matches(name) || name in ambiguousNames ||
            clauseWords.any(name::contains) || name.startsWith("再び")) {
            return false
        }
        // A second road or place introduced by a particle may be a separate location, not part of this name.
        return namedParticles.findAll(name).none { particle ->
            val prefix = name.substring(0, particle.range.first)
            classifyRoadName(prefix) != null || placeEndings.any(prefix::endsWith)
        }
    }

    private fun roadKind(name: String): NavigationNameKind? {
        if (!validName(name)) return null
        return classifyRoadName(name)
    }

    private fun classifyRoadName(name: String): NavigationNameKind? = when {
        roadNumber.matches(name) -> NavigationNameKind.ROAD_NUMBER
        name in motorwayNames || motorwayEndings.any(name::endsWith) -> NavigationNameKind.MOTORWAY
        streetEndings.any { name.length > it.length && name.endsWith(it) } -> NavigationNameKind.STREET
        else -> null
    }

    internal fun distance(number: String, unit: String, approximate: Boolean = false): NavigationDistance? {
        val value = normalizeNumber(number) ?: return null
        val kind = when (unit) {
            "メートル", "㍍", "m", "M", "ｍ", "Ｍ" -> NavigationUnit.METRES
            else -> NavigationUnit.KILOMETRES
        }
        return NavigationDistance(value, kind, approximate)
    }

    private fun decimalDigit(char: Char): Int = when (char) {
        in '0'..'9' -> char - '0'
        in '０'..'９' -> char - '０'
        '零' -> 0
        else -> digits.indexOf(char)
    }

    internal fun normalizeNumber(raw: String): String? {
        val parts = raw.split('.', '．', '点', '・')
        if (parts.size > 2 || parts[0].isEmpty()) return null
        val whole = normalizeInteger(parts[0]) ?: return null
        if (parts.size == 1) return whole
        val fractional = parts[1].map(::decimalDigit)
        if (fractional.size !in 1..3 || fractional.any { it < 0 }) return null
        return whole + "." + fractional.joinToString("")
    }

    private fun normalizeInteger(raw: String): String? {
        if (raw.all { it in '0'..'9' || it in '０'..'９' } || raw.all { it in digits || it == '零' }) {
            if (raw.length !in 1..4 || raw.length > 1 && decimalDigit(raw[0]) == 0) return null
            return raw.map(::decimalDigit).joinToString("")
        }
        var total = 0
        var previousPlace = 10_000
        var leadingDigit: Int? = null
        for (char in raw) {
            val place = when (char) {
                '千' -> 1000
                '百' -> 100
                '十' -> 10
                else -> null
            }
            if (place != null) {
                if (place >= previousPlace) return null
                total += (leadingDigit ?: 1) * place
                leadingDigit = null
                previousPlace = place
            } else {
                val digit = digits.indexOf(char)
                if (digit <= 0 || leadingDigit != null) return null
                leadingDigit = digit
            }
        }
        return (total + (leadingDigit ?: 0)).takeIf { it > 0 }?.toString()
    }
}
