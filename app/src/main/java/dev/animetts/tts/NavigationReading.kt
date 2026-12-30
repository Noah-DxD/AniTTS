package dev.animetts.tts

/** Fish prompt only. Never use this string for matching, display, identity or pack indexing. */
internal object NavigationReading {
    private val compass = mapOf(
        "北東" to "ほくとう", "北西" to "ほくせい", "南東" to "なんとう", "南西" to "なんせい",
        "北" to "きた", "東" to "ひがし", "南" to "みなみ", "西" to "にし"
    )
    private const val GAP = """[\p{Zs}\t]*"""
    private const val START = """(?:^|[、。，,！？])"""
    private val heading = Regex(
        """($START$GAP(?:まず)?)(${compass.keys.joinToString("|")})(?=$GAP(?:(?:へ|に)$GAP(?:進|向)|に行(?:きましょう|って、)|の(?:方|ほう)(?:ですよ|、)|方(?:向|面)|[。．.]?$))"""
    )
    private const val NUMBER = NavigationText.NUMERAL
    private val distance = Regex(
        """((?:$START$GAP(?:およそ|約|あと)?|を|そのまま|さらに)$GAP)($NUMBER)$GAP(${NavigationText.UNITS})(?=$GAP(?:先|進|手前|後|のち|です|[、。，,]|$))"""
    )
    private val road = Regex("""((?:国道|県道|都道|府道|道道)$GAP)($NUMBER)${GAP}号(?=線|を|で|に|へ|の|から|[、。，,]|$GAP$)""")
    private val roads = mapOf("国道" to "こくどう", "県道" to "けんどう", "都道" to "とどう",
        "府道" to "ふどう", "道道" to "どうどう")
    private val action = Regex(
        """(左方向|右方向|左折|右折)(?=(?:して|しま|です|だよ|ですね|ですよ|[、。，,]|$))"""
    )
    private val landmark = Regex("""^(一時停止の道路標識で、|信号を)(?=[左右]方向です(?:[、。]|$))""")
    private val counter = Regex(
        """(?<![0-9０-９〇零一二三四五六七八九十百千点・.．\-−])($NUMBER)$GAP(番目(?=$GAP(?:の)?$GAP(?:車線|出口))|番(?=$GAP(?:出口|車線))|車線)"""
    )
    /** Words that Fish misread in short cues, each with the reading that transcribed correctly in repeated takes.
     * Every rule needs its navigation context, so names keep their characters. */
    private val phrases = listOf(
        Regex("""斜め([左右])方向に曲がり(?=ます)""") to { m: MatchResult -> "ななめ" + side(m.groupValues[1]) + "ほうこうにまがり" },
        Regex("""斜め([左右])方向(?=[にへ])""") to { m: MatchResult -> "ななめ" + side(m.groupValues[1]) + "ほうこう" },
        Regex("""目的地は([左右])側(?=です)""") to { m -> "もくてきちは" + side(m.groupValues[1]) + "がわ" },
        Regex("""目的地(?=です)""") to { _ -> "もくてきち" },
        Regex("""(ロータリーの)$GAP([1-9１-９])$GAP(?:つ目|番目)(?=の出口)""") to { m ->
            NavigationText.normalizeNumber(m.groupValues[2])?.toIntOrNull()?.let { m.groupValues[1] + "、" + ordinals[it - 1] } ?: m.value
        },
        Regex("""(?<![目め]の)出口(?=を出(?:ます|て))""") to { _ -> "でぐち" },
        Regex("""中央車線(?=[をに])""") to { _ -> "ちゅうおうしゃせん" },
        Regex("""続いて[\p{Zs}\t、]*直進(?=し)""") to { _ -> "続いて、ちょくしん" },
        Regex("""(^|[、。]$GAP)直進(?=しま)""") to { m -> m.groupValues[1] + "ちょくしん" },
        Regex("""[UＵ]${GAP}ターン(?=し)""") to { _ -> "ユーターン" },
        Regex("""その道路に(?=はいり)""") to { _ -> "その道路に、" },
        // Without this, 方 can also be かた.
        Regex("""((?:[東西南北右左]|出口|ランプ)の)方(?=ですよ|だよ|にあるよ|、)""") to { m -> m.groupValues[1] + "ほう" },
    )
    private val ordinals = listOf("ひとつめ", "ふたつめ", "みっつめ", "よっつめ", "いつつめ", "むっつめ", "ななつめ", "やっつめ", "ここのつめ")
    private fun side(kanji: String) = if (kanji == "左") "ひだり" else "みぎ"
    private val units = listOf("ぜろ", "いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう")
    private fun integer(n: Int): String = buildString {
        if (n == 0) append(units[0])
        val thousands = n / 1000
        val hundreds = n / 100 % 10
        val tens = n / 10 % 10
        append(when (thousands) {
            0 -> ""
            1 -> "せん"
            3 -> "さんぜん"
            8 -> "はっせん"
            else -> units[thousands] + "せん"
        })
        append(when (hundreds) {
            0 -> ""
            1 -> "ひゃく"
            2 -> "ニヒャク"
            4 -> "ヨンヒャク"
            3 -> "さんびゃく"
            6 -> "ろっぴゃく"
            8 -> "ハッピャク"
            else -> units[hundreds] + "ひゃく"
        })
        if (tens > 0) append((if (tens > 1) units[tens] else "") + "じゅう")
        if (n % 10 != 0) append(units[n % 10])
    }

    private fun cardinal(value: String): String = buildString {
        append(integer(value.substringBefore('.').toInt()))
        if ('.' in value) {
            append("てん")
            for (digit in value.substringAfter('.')) append(units[digit - '0'])
        }
    }

    private fun number(raw: String) = NavigationText.normalizeNumber(raw)?.toIntOrNull()?.takeIf { it > 0 }

    fun forFish(sentence: String): String {
        val instruction = landmark.replace(sentence) {
            if (it.value == "信号を") "しんごうを" else "いちじていしの道路標識で、"
        }
        val words = phrases.fold(instruction) { text, (pattern, reading) -> pattern.replace(text, reading) }
        val bearings = heading.replace(words) { m -> m.groupValues[1] + compass.getValue(m.groupValues[2]) }
        val measures = distance.replace(bearings) { m ->
            val d = NavigationText.distance(m.groupValues[2], m.groupValues[3]) ?: return@replace m.value
            m.groupValues[1] + cardinal(d.value) + d.unit.spokenText
        }
        val routes = road.replace(measures) { m ->
            val n = number(m.groupValues[2]) ?: return@replace m.value
            roads.getValue(m.groupValues[1].trim()) + integer(n) + "ごう"
        }
        val turns = action.replace(routes) { m ->
            when (m.value) {
                "左方向" -> "ひだりほうこう"
                "右方向" -> "みぎほうこう"
                "左折" -> "させつ"
                else -> "うせつ"
            }
        }
        return counter.replace(turns) { m ->
            val n = number(m.groupValues[1]) ?: return@replace m.value
            integer(n) + when (m.groupValues[2]) {
                "番目" -> "ばんめ"
                "番" -> "ばん"
                else -> "しゃせん"
            }
        }
    }
}
