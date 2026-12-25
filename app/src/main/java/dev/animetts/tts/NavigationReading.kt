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
        """($START$GAP)(${compass.keys.joinToString("|")})(?=$GAP(?:(?:へ|に)$GAP(?:進|向)|方(?:向|面)|[。．.]?$))"""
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
    private val counter = Regex(
        """(?<![0-9０-９〇零一二三四五六七八九十百千点・.．\-−])($NUMBER)$GAP(番目(?=$GAP(?:の)?$GAP(?:車線|出口))|番(?=$GAP(?:出口|車線))|車線)"""
    )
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
        val bearings = heading.replace(sentence) { m -> m.groupValues[1] + compass.getValue(m.groupValues[2]) }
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
