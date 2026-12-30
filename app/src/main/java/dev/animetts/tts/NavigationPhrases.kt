package dev.animetts.tts

import dev.animetts.tts.NavigationVariations.Style

/**
 * Four more ways to say the most common Google Maps instructions. Distance, side, lanes, exit number and the
 * order of the actions come from the source. Anything this grammar doesn't match completely gets no phrases.
 */
internal object NavigationPhrases {
    /** The order of the four texts in every list below. */
    private val styles = listOf(Style.DIRECT, Style.WARM, Style.GENTLE, Style.ENCOURAGING)
    private const val DIRECT = 0
    private const val WARM = 1
    private const val GENTLE = 2
    private const val ENCOURAGING = 3

    /** [last] ends a sentence and [next] leads to another action. [toward] names the target before a lane. */
    private class Action(val last: List<String>, val next: List<String>, val toward: String? = null,
                         val junction: Boolean = false)

    private const val LANE = "(?:右|左|中央)車線|(?:右|左)側 [2-9] 車線|(?:右|左)から [2-9] 番目の車線"
    private const val COMPASS = "北東|北西|南東|南西|北|南|東|西"
    private val distance = Regex("^およそ ([1-9][0-9]{0,3}(?:\\.[0-9])?) (メートル|キロ)先、、(.+)$")
    private val along = Regex("^そのまま ?([1-9][0-9]{0,3}(?:\\.[0-9])?) ?(m|メートル|キロ) ?進みます$")
    private val junction = Regex("^ジャンクションで、($LANE)を使用$")
    private val laned = Regex("^($LANE)を使用(?:して|、)(.+)$")
    private val direction = Regex("^(右|左)方向です$")
    private val slight = Regex("^斜め(右|左)方向に曲がります$")
    private val slightRamp = Regex("^斜め(右|左)方向に曲がり、?ランプにはいります$")
    private val turnRamp = Regex("^(右|左)折してランプにはいります$")
    private val heading = Regex("^($COMPASS)に進みます$")
    private val keep = Regex("^(右|左|中央)車線を進みます$")
    private val sideRamp = Regex("^(右|左)側のランプを進みます$")
    private val rotaryExit = Regex("^ロータリーの([1-9]) つ目の出口を出ます$")
    private val sideArrival = Regex("^目的地は(右|左)側です$")
    private const val THANKS = "。お疲れ様でした"

    fun forText(source: String): List<NavigationVariations.Wording> {
        val texts = phrases(source.removeSuffix("。")) ?: return emptyList()
        // Follow the source, so that a sentence without a full stop sounds the same way in every wording.
        val end = if (source.endsWith("。")) "。" else ""
        return styles.zip(texts) { style, text -> NavigationVariations.Wording(style, text + end) }
    }

    private fun phrases(body: String): List<String>? {
        if (body == "目的地に到着しました") return listOf("目的地に着いたよ", "目的地に到着しましたよ",
            "目的地に着いたね。お疲れさま", "到着しましたね。お疲れさまでした")
        if (body.endsWith(THANKS)) {
            val side = sideArrival.find(body.removeSuffix(THANKS))?.groupValues?.get(1) ?: return null
            return listOf("目的地は${side}側だよ。お疲れさま", "${side}側が目的地ですよ。お疲れ様でした",
                "目的地は${side}の方にあるよ。お疲れさまでした", "お疲れ様でした。目的地は${side}側ですよ")
        }
        along.find(body)?.let {
            val length = "${it.groupValues[1]} ${if (it.groupValues[2] == "キロ") "キロ" else "メートル"}"
            return listOf("そのまま ${length}だよ", "$length、そのまま進もうね", "このまま ${length}進んでね",
                "このまま ${length}行きましょう")
        }
        val ahead = distance.find(body)
        val length = ahead?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
        val parts = (ahead?.groupValues?.get(3) ?: body).split("、続いて ")
        val arrival = destination(parts.last(), length)
        if (parts.size == 1) {
            if (arrival != null) return arrival
            val only = action(body = parts[0]) ?: return null
            return if (length == null) only.last else approach(length, only.junction).zip(only.last) { a, b -> a + b }
        }
        if (parts.size != 2) return null
        val first = action(parts[0]) ?: return null
        val start = if (length == null) first.next else approach(length, first.junction).zip(first.next) { a, b -> a + b }
        if (arrival != null) {
            // Only a plain turn leads to a destination. The last two forms need a conditional ending.
            val side = direction.find(parts[0])?.groupValues?.get(1) ?: return null
            val lead = if (length == null) List(4) { "" } else approach(length, false)
            val end = requireNotNull(destination(parts[1], null))
            return listOf("${lead[DIRECT]}まず$side、続いて${end[DIRECT]}", "${lead[WARM]}${side}の方、そのあと${end[WARM]}",
                "${lead[GENTLE]}${side}方向に進んだら、${end[GENTLE]}", "${lead[ENCOURAGING]}${side}に行くと、${end[ENCOURAGING]}")
        }
        val second = action(parts[1]) ?: return null
        return listOf((if (length == null) "まず" else "") + start[DIRECT] + "、続いて" + second.last[DIRECT],
            start[WARM] + "、そのあと" + second.last[WARM], start[GENTLE] + "、それから" + second.last[GENTLE],
            start[ENCOURAGING] + "、続いて" + second.last[ENCOURAGING])
    }

    private fun approach(length: String, junction: Boolean) = listOf("およそ ${length}先、", "約 ${length}先、",
        if (junction) "あと ${length}くらいで" else "あと ${length}くらいで、",
        if (junction) "およそ ${length}先の" else "およそ ${length}先で、")

    /** Never says that the driver has already arrived. */
    private fun destination(body: String, length: String?): List<String>? {
        if (body == "目的地です") return if (length == null) listOf("目的地だよ", "目的地ですよ", "目的地があるよ", "目的地がありますよ")
            else listOf("およそ ${length}先、目的地だよ", "約 ${length}先が、目的地ですよ", "あと ${length}くらいで、目的地に着くよ",
                "およそ ${length}先に、目的地がありますよ")
        val side = sideArrival.find(body)?.groupValues?.get(1) ?: return null
        val forms = listOf("目的地は${side}側だよ", "${side}側が目的地ですよ", "目的地は${side}の方だよ", "${side}側に目的地がありますよ")
        return if (length == null) forms else listOf("およそ ${length}先、", "約 ${length}先、", "あと ${length}くらいで、",
            "およそ ${length}先、").zip(forms) { a, b -> a + b }
    }

    private fun action(body: String): Action? {
        junction.find(body)?.let {
            val lane = it.groupValues[1]
            return Action(
                listOf("ジャンクションで${lane}だよ", "ジャンクションは、${lane}ですよ", "ジャンクション、${lane}を使ってね",
                    "ジャンクションで、${lane}を通りましょう"),
                listOf("ジャンクションで$lane", "ジャンクションは、$lane", "ジャンクション、${lane}を使って",
                    "ジャンクションで、${lane}を通って"), junction = true)
        }
        laned.find(body)?.let {
            val (lane, rest) = it.destructured
            val plain = plain(rest) ?: return null
            val toward = plain.toward ?: return null
            return Action(
                listOf("${lane}で${plain.last[DIRECT]}", "${toward}は、${lane}ですよ", "${lane}を使って、${plain.last[GENTLE]}",
                    "${lane}を通って、${plain.last[ENCOURAGING]}"),
                listOf("${lane}で${plain.next[DIRECT]}", "${toward}は、$lane", "${lane}を使って、${plain.next[GENTLE]}",
                    "${lane}を通って、${plain.next[ENCOURAGING]}"))
        }
        return plain(body)
    }

    private fun plain(body: String): Action? {
        fun side(pattern: Regex) = pattern.find(body)?.groupValues?.get(1)
        side(direction)?.let {
            return Action(listOf("${it}だよ", "${it}の方ですよ", "${it}方向に進んでね", "${it}に行きましょう"),
                listOf(it, "${it}の方", "${it}方向に進んで", "${it}に行って"), "${it}方向へ")
        }
        side(slight)?.let {
            return Action(listOf("斜め${it}だよ", "斜め${it}の方ですよ", "斜め${it}に曲がってね", "斜め${it}に行きましょう"),
                listOf("斜め$it", "斜め${it}の方", "斜め${it}に曲がって", "斜め${it}に行って"), "斜め${it}へ")
        }
        side(slightRamp)?.let {
            return Action(listOf("斜め${it}のランプに入るよ", "斜め${it}のランプの方ですよ", "斜め${it}に曲がって、ランプに入ってね",
                    "斜め${it}に行って、ランプに入りましょう"),
                listOf("斜め${it}のランプに入って", "斜め${it}のランプの方", "斜め${it}に曲がって、ランプに入って",
                    "斜め${it}に行って、ランプに入って"), "斜め${it}のランプへ")
        }
        side(turnRamp)?.let {
            return Action(listOf("${it}折してランプに入るよ", "${it}折して、ランプの方ですよ", "${it}に曲がって、ランプに入ってね",
                    "${it}折して、ランプに進みましょう"),
                listOf("${it}折してランプに入って", "${it}折して、ランプの方", "${it}に曲がって、ランプに入って",
                    "${it}折して、ランプに進んで"))
        }
        side(heading)?.let {
            return Action(listOf("${it}に進むよ", "${it}の方ですよ", "${it}に向かってね", "${it}に行きましょう"),
                listOf("${it}に進んで", "${it}の方", "${it}に向かって", "${it}に行って"))
        }
        side(keep)?.let {
            val lane = if (it == "中央") "中央の車線" else "${it}の車線"
            return Action(listOf("${it}車線だよ", "${lane}ですよ", "${it}車線を進んでね", "${lane}を行きましょう"),
                listOf("${it}車線を進んで", lane, "${it}車線を進んで", "${lane}を行って"))
        }
        side(sideRamp)?.let {
            return Action(listOf("${it}側のランプだよ", "${it}のランプの方ですよ", "${it}側のランプを進んでね", "${it}のランプを行きましょう"),
                listOf("${it}側のランプを進んで", "${it}のランプの方", "${it}側のランプを進んで", "${it}のランプを行って"))
        }
        side(rotaryExit)?.let {
            val exit = "$it つ目の出口"
            return Action(listOf("ロータリーの${exit}を出るよ", "ロータリーは、${exit}ですよ", "ロータリーの${exit}に進んでね",
                    "ロータリーの${exit}から出ましょう"),
                listOf("ロータリーの${exit}を出て", "ロータリーは、$exit", "ロータリーの${exit}に進んで", "ロータリーの${exit}から出て"))
        }
        return fixed[body]
    }

    private val fixed = mapOf(
        "出口を出ます" to Action(listOf("出口を出るよ", "出口の方ですよ", "出口に進んでね", "出口から出ましょう"),
            listOf("出口を出て", "出口の方", "出口に進んで", "出口から出て"), "出口へ"),
        "ランプに進みます" to Action(listOf("ランプに進むよ", "ランプの方ですよ", "ランプに進んでね", "ランプに行きましょう"),
            listOf("ランプに進んで", "ランプの方", "ランプに進んで", "ランプに行って"), "ランプへ"),
        "その道路にはいります" to Action(listOf("その道に入るよ", "その道路に入りますよ", "その道路に入ってね", "その道に進みましょう"),
            listOf("その道に入って", "その道路に入り", "その道路に入って", "その道に進んで"), "その道路へ"),
        "直進します" to Action(listOf("直進だよ", "まっすぐですよ", "直進してね", "まっすぐ行きましょう"),
            listOf("直進して", "まっすぐ", "直進して", "まっすぐ行って"), "直進"),
        "道なりに進みます" to Action(listOf("道なりだよ", "道に沿って進みますよ", "道なりに進んでね", "道に沿って行きましょう"),
            listOf("道なりに進んで", "道に沿って進み", "道なりに進んで", "道に沿って行って")),
        "ロータリーから直進します" to Action(
            listOf("ロータリーは直進だよ", "ロータリーは、まっすぐですよ", "ロータリーを直進してね", "ロータリーをまっすぐ行きましょう"),
            listOf("ロータリーは直進", "ロータリーは、まっすぐ", "ロータリーを直進して", "ロータリーをまっすぐ行って")),
        "ロータリーを出ます" to Action(
            listOf("ロータリーを出るよ", "ロータリーから出ますよ", "ロータリーを出てね", "ロータリーを抜けましょう"),
            listOf("ロータリーを出て", "ロータリーから出て", "ロータリーを出て", "ロータリーを抜けて")),
        "U ターンします" to Action(listOf("U ターンだよ", "U ターンになりますよ", "U ターンしてね", "U ターンしましょう"),
            listOf("U ターンして", "U ターンになり", "U ターンして", "U ターンして")),
    )
}
