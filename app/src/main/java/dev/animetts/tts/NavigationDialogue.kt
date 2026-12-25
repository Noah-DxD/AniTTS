package dev.animetts.tts

import java.text.Normalizer
import java.util.Locale

/**
 * On-device Japanese dialogue rewriting for complete navigation instructions.
 * It only changes wording: unsupported or ambiguous text and unsafe templates fall back to the original.
 */
internal object NavigationDialogue {
    val profiles = listOf("original", "kaoruko", "vladilena", "rem", "custom")

    data class Result(
        val original: String,
        val text: String,
        val profile: String,
        val kind: String? = null,
        val changed: Boolean = false,
        val reason: String = "unchanged",
    )

    internal data class Parsed(
        val kind: String,
        val context: Map<String, String>,
        val variant: String? = null,
    )

    private data class Distance(val qualifier: String, val value: String, val unit: String, val end: Int) {
        val number: String get() = qualifier + value
    }

    private data class Lane(val side: String, val ordinal: String?, val end: Int) {
        val variant: String get() = if (ordinal == null) "side" else "ordinal"
    }

    private const val NUMBER = "[0-9０-９]+(?:[.．][0-9０-９]+)?"
    private val spaces = Regex("[\\s　]+")
    private val distanceAtStart = Regex("^(?:(およそ|約|あと))?($NUMBER)(キロメートル|メートル|km|KM|m|M)先")
    private val ordinalLaneAtStart = Regex("^(右|左)から([0-9０-９]+)番目(?:の)?車線")
    private val sideLaneAtStart = Regex("^(右|左|中央)車線")
    private val routeRefresh = Regex("^オンラインに戻った(?:ので|から)、?経路が更新されました$")
    private val departure = Regex("^(北東|北西|南東|南西|北|南|東|西)(?:に|へ)進みます$")
    private val turnArrivalChain = Regex(
        "^(右|左)方向(?:です)?[。、](?:その先|続いて)、?目的地は(右|左)側です$"
    )
    private val turnChain = Regex(
        "^(右|左)折して[、,]続いて[、,]?(?:次の信号を)?(右|左)折してください$"
    )
    private val arrivalSide = Regex(
        "^(?:まもなく)?目的地は(右|左)側です。?(?:お疲れ様でした|お疲れさまです|到着しました)?$"
    )
    private val arrivalPlain = Regex(
        "^(?:まもなく)?目的地に(?:到着しました|到着です|着きました)(?:お疲れ様でした)?$"
    )
    private val roundabout = Regex(
        "^ラウンドアバウトの?(?:第)?([0-9０-９一二三四五六七八九十]+)番目の出口(?:から)?(?:出てください|出ます|です)$"
    )
    private val uturn = Regex("^Uターン(?:してください|します|です)$")
    private val keep = Regex("^(左|右)(?:側|車線)を(?:キープ|維持)(?:して(?:ください)?)?$")
    private val fork = Regex("^(左|右)(?:に)?(?:分かれ|分岐)(?:て(?:進んでください)?|ます)?$")
    private val turn = Regex(
        "^(すぐに)?(右|左)(?:折|方向|に曲がって|へ曲がって|に曲がります)(?:してください|します|です)?$"
    )
    private val straight = Regex(
        "^(?:そのまま)?(?:(?:直進|まっすぐ)(?:に)?(?:進んでください|進みます|進む|してください|します)?|進んでください|進みます|進む)$"
    )
    private val motorwayEntry = Regex(
        "^(${roadPattern()})(?:に|へ)?(?:入って|入り|入ります|乗って|乗ります|進んで)(?:進んでください|進みます)?(?:ください|ます)?$"
    )
    private val motorwayExit = Regex(
        "^(${roadPattern()})(?:の)?(?:([0-9０-９]+)番出口)?(?:から|を)?(?:出てください|出ます|出る|降りてください|降ります)$"
    )

    private fun roadPattern(): String =
        "(?:[^、。]{0,24}(?:高速道路|自動車道|高速|有料道路)|高速道路|モーターウェイ|有料道路)"

    private val placeholder = Regex("\\{([a-z_]+)\\}")
    private val digits = Regex("[0-9０-９]+")
    private val directionToken = Regex("北東|北西|南東|南西|北|南|東|西|左|右|中央")

    private val templates: Map<String, Map<String, String>> = mapOf(
        "kaoruko" to mapOf(
            "departure" to "{direction}へ進んでね。",
            "route_refresh" to "オンラインに戻ったから、経路を更新したよ。",
            "lane_ramp_advance.ordinal" to "{distance}{unit}先、{lane_side}から{lane}番目の車線に入って、ランプに進んでね。",
            "lane_ramp_advance.side" to "{distance}{unit}先、{lane_side}車線に入って、ランプに進んでね。",
            "lane_ramp_reminder.ordinal" to "{lane_side}から{lane}番目の車線に入って、ランプに進んでね。",
            "lane_ramp_reminder.side" to "{lane_side}車線に入って、ランプに進んでね。",
            "lane_road_advance.side" to "{distance}{unit}先、{lane_side}車線を使って、その道路に入ってね。",
            "lane_road_advance.ordinal" to "{distance}{unit}先、{lane_side}から{lane}番目の車線を使って、その道路に入ってね。",
            "lane_road_reminder.side" to "{lane_side}車線を使って、その道路に入ってね。",
            "lane_road_reminder.ordinal" to "{lane_side}から{lane}番目の車線を使って、その道路に入ってね。",
            "lane_select.side" to "{lane_side}車線を使ってね。",
            "lane_select.ordinal" to "{lane_side}から{lane}番目の車線を使ってね。",
            "turn_advance" to "あと{distance}{unit}で{direction}に曲がってね。",
            "turn_reminder" to "{direction}に曲がってね。",
            "turn_immediate" to "すぐに{direction}に曲がってね。",
            "continue_advance" to "あと{distance}{unit}まっすぐ進んでね。",
            "continue" to "そのまままっすぐ進んでね。",
            "roundabout_advance" to "{distance}{unit}先のラウンドアバウトで、{exit_number}番目の出口から出てね。",
            "roundabout" to "ラウンドアバウトの{exit_number}番目の出口から出てね。",
            "uturn_advance" to "あと{distance}{unit}でUターンしてね。",
            "uturn" to "Uターンしてね。",
            "keep" to "{direction}側をキープして進んでね。",
            "fork" to "{direction}へ分かれて進んでね。",
            "motorway_entry" to "{road_name}に入って進んでね。",
            "motorway_exit" to "{road_name}を出てね。",
            "motorway_exit.exit" to "{road_name}の{exit_number}番出口を出てね。",
            "arrival" to "目的地は{arrival_side}側だよ。お疲れ様。",
            "arrival_plain" to "目的地に着いたよ。お疲れ様。",
            "turn_arrival_chain" to "{direction}方向だよ。続いて{next_maneuver}。",
            "turn_chain" to "{direction}に曲がって、続いて{next_maneuver}。",
        ),
        "vladilena" to mapOf(
            "departure" to "{direction}へ進路を取ります。",
            "route_refresh" to "通信が復旧しました。経路を更新しました。",
            "lane_ramp_advance.ordinal" to "{distance}{unit}先、{lane_side}から{lane}番目の車線を維持し、ランプへ進みます。",
            "lane_ramp_advance.side" to "{distance}{unit}先、{lane_side}車線を維持し、ランプへ進みます。",
            "lane_ramp_reminder.ordinal" to "{lane_side}から{lane}番目の車線を維持し、ランプへ進みます。",
            "lane_ramp_reminder.side" to "{lane_side}車線を維持し、ランプへ進みます。",
            "lane_road_advance.side" to "{distance}{unit}先、{lane_side}車線を使用し、その道路へ進入します。",
            "lane_road_advance.ordinal" to "{distance}{unit}先、{lane_side}から{lane}番目の車線を使用し、その道路へ進入します。",
            "lane_road_reminder.side" to "{lane_side}車線を使用し、その道路へ進入します。",
            "lane_road_reminder.ordinal" to "{lane_side}から{lane}番目の車線を使用し、その道路へ進入します。",
            "lane_select.side" to "{lane_side}車線を選択してください。",
            "lane_select.ordinal" to "{lane_side}から{lane}番目の車線を選択してください。",
            "turn_advance" to "{distance}{unit}先で{direction}へ曲がります。",
            "turn_reminder" to "{direction}へ曲がります。",
            "turn_immediate" to "直ちに{direction}へ曲がります。",
            "continue_advance" to "{distance}{unit}そのまま直進します。",
            "continue" to "そのまま直進します。",
            "roundabout_advance" to "{distance}{unit}先のラウンドアバウトで{exit_number}番目の出口を使用します。",
            "roundabout" to "ラウンドアバウトの{exit_number}番目の出口を使用します。",
            "uturn_advance" to "{distance}{unit}先でUターンします。",
            "uturn" to "Uターンします。",
            "keep" to "{direction}側を維持します。",
            "fork" to "{direction}側へ進路を取ります。",
            "motorway_entry" to "{road_name}へ進入します。",
            "motorway_exit" to "{road_name}から離脱します。",
            "motorway_exit.exit" to "{road_name}の{exit_number}番出口から離脱します。",
            "arrival" to "目的地は{arrival_side}側です。任務完了です。",
            "arrival_plain" to "目的地に到着しました。任務完了です。",
            "turn_arrival_chain" to "{direction}方向です。続いて{next_maneuver}。",
            "turn_chain" to "{direction}へ曲がります。続いて{next_maneuver}。",
        ),
        "rem" to mapOf(
            "departure" to "{direction}へ進みますね。",
            "route_refresh" to "オンラインになりましたので、経路を更新しましたよ。",
            "lane_ramp_advance.ordinal" to "{distance}{unit}先、{lane_side}から{lane}番目の車線に入ってランプに進んでくださいね。",
            "lane_ramp_advance.side" to "{distance}{unit}先、{lane_side}車線に入ってランプに進んでくださいね。",
            "lane_ramp_reminder.ordinal" to "{lane_side}から{lane}番目の車線に入って、ランプに進んでくださいね。",
            "lane_ramp_reminder.side" to "{lane_side}車線に入って、ランプに進んでくださいね。",
            "lane_road_advance.side" to "{distance}{unit}先、{lane_side}車線を使ってその道路に入りましょうね。",
            "lane_road_advance.ordinal" to "{distance}{unit}先、{lane_side}から{lane}番目の車線を使ってその道路に入りましょうね。",
            "lane_road_reminder.side" to "{lane_side}車線を使ってその道路に入りましょうね。",
            "lane_road_reminder.ordinal" to "{lane_side}から{lane}番目の車線を使ってその道路に入りましょうね。",
            "lane_select.side" to "{lane_side}車線を使ってくださいね。",
            "lane_select.ordinal" to "{lane_side}から{lane}番目の車線を使ってくださいね。",
            "turn_advance" to "あと{distance}{unit}で{direction}に曲がってくださいね。",
            "turn_reminder" to "{direction}に曲がってくださいね。",
            "turn_immediate" to "すぐに{direction}に曲がってくださいね。",
            "continue_advance" to "あと{distance}{unit}まっすぐ進んでくださいね。",
            "continue" to "そのまままっすぐ進んでくださいね。",
            "roundabout_advance" to "{distance}{unit}先のラウンドアバウトで、{exit_number}番目の出口から出てくださいね。",
            "roundabout" to "ラウンドアバウトの{exit_number}番目の出口から出てくださいね。",
            "uturn_advance" to "{distance}{unit}先でUターンしてくださいね。",
            "uturn" to "Uターンしてくださいね。",
            "keep" to "{direction}側をキープして進んでくださいね。",
            "fork" to "{direction}側へ進んでくださいね。",
            "motorway_entry" to "{road_name}に入って進んでくださいね。",
            "motorway_exit" to "{road_name}を出てくださいね。",
            "motorway_exit.exit" to "{road_name}の{exit_number}番出口を出てくださいね。",
            "arrival" to "目的地は{arrival_side}側です。お疲れさまでした。",
            "arrival_plain" to "目的地に到着しました。お疲れさまでした。",
            "turn_arrival_chain" to "{direction}方向です。続いて{next_maneuver}。",
            "turn_chain" to "{direction}に曲がって、続いて{next_maneuver}。",
        ),
        "custom" to mapOf(
            "departure" to "{direction}へ進みます。",
            "route_refresh" to "オンラインに戻りました。経路を更新しました。",
            "lane_ramp_advance.ordinal" to "{distance}{unit}先、{lane_side}から{lane}番目の車線を使用してランプに進みます。",
            "lane_ramp_reminder.ordinal" to "{lane_side}から{lane}番目の車線を使用してランプに進みます。",
            "lane_road_advance.side" to "{distance}{unit}先、{lane_side}車線を使用してその道路に入ります。",
            "lane_road_reminder.side" to "{lane_side}車線を使用してその道路に入ります。",
            "turn_advance" to "{distance}{unit}先、{direction}折してください。",
            "turn_reminder" to "{direction}折してください。",
            "roundabout" to "ラウンドアバウトの{exit_number}番目の出口から出てください。",
            "uturn" to "Uターンしてください。",
            "motorway_entry" to "{road_name}に入ってください。",
            "motorway_exit" to "{road_name}を出てください。",
            "motorway_exit.exit" to "{road_name}の{exit_number}番出口を出てください。",
            "arrival" to "目的地は{arrival_side}側です。",
            "turn_chain" to "{direction}に曲がって、続いて{next_maneuver}。",
        ),
    )

    fun normalizeProfile(value: String?): String =
        value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in profiles } ?: "original"

    fun transform(text: String, profile: String): Result {
        val selected = normalizeProfile(profile)
        if (selected == "original") return Result(text, text, selected, reason = "original profile")
        val table = templates[selected] ?: return Result(text, text, selected, reason = "unknown profile")
        val parsed = parse(text) ?: return Result(text, text, selected, reason = "unsupported instruction")
        val keys = listOfNotNull(parsed.variant?.let { "${parsed.kind}.$it" }, parsed.kind)
        val template = keys.firstNotNullOfOrNull { table[it] }
            ?: return Result(text, text, selected, parsed.kind, reason = "no template")
        val rendered = render(template, parsed.context)
            ?: return Result(text, text, selected, parsed.kind, reason = "missing placeholder")
        val error = validate(text, rendered, parsed)
        if (error != null) return Result(text, text, selected, parsed.kind, reason = error)
        return Result(text, rendered, selected, parsed.kind, rendered != text,
            if (rendered == text) "unchanged wording" else "transformed")
    }

    private fun render(template: String, context: Map<String, String>): String? {
        var cursor = 0
        val output = StringBuilder()
        for (match in placeholder.findAll(template)) {
            output.append(template, cursor, match.range.first)
            val key = match.groupValues[1]
            val value = context[key] ?: return null
            output.append(value)
            cursor = match.range.last + 1
        }
        output.append(template, cursor, template.length)
        val leftovers = output.toString()
        if ('{' in leftovers || '}' in leftovers) return null
        return leftovers
    }

    internal fun validate(original: String, rendered: String, parsed: Parsed): String? {
        for ((key, value) in parsed.context) {
            if (key in SAFETY_FIELDS && value.isNotEmpty() && value !in rendered) {
                return "unsafe template omitted $key"
            }
        }
        val whole = compact(original)
        val shaped = compact(rendered)
        val originalDirections = directionToken.findAll(whole).map { it.value }.toSet()
        val renderedDirections = directionToken.findAll(shaped).map { it.value }.toSet()
        if (!originalDirections.containsAll(renderedDirections)) return "unsafe template added direction"
        val originalDigits = digits.findAll(norm(whole)).map { it.value }.toSet()
        val renderedDigits = digits.findAll(norm(shaped)).map { it.value }.toSet()
        if (!originalDigits.containsAll(renderedDigits)) return "unsafe template added number"
        val side = parsed.context["lane_side"]
        val lane = parsed.context["lane"]
        if (parsed.variant == "ordinal" && (side == null || lane == null || "${side}から${lane}番目" !in shaped)) {
            return "unsafe template changed lane position"
        }
        val exit = parsed.context["exit_number"]
        if (parsed.kind.startsWith("roundabout") && exit != null && exit !in shaped) {
            return "unsafe template changed exit"
        }
        val required = when {
            parsed.kind.startsWith("lane_ramp") -> listOf("車線", "ランプ")
            parsed.kind.startsWith("lane_road") -> listOf("車線", "道路")
            parsed.kind.startsWith("lane_select") -> listOf("車線")
            parsed.kind.startsWith("turn_chain") -> listOf("曲が|折")
            parsed.kind == "turn_arrival_chain" -> listOf("方向", "目的地")
            parsed.kind.startsWith("turn_") -> listOf("曲が|折")
            parsed.kind.startsWith("continue") -> listOf("直進|まっすぐ|そのまま|進")
            parsed.kind == "keep" -> listOf("キープ|維持|進")
            parsed.kind == "fork" -> listOf("分か|分岐")
            parsed.kind.startsWith("uturn") -> listOf("Uターン|ユーターン")
            parsed.kind == "motorway_entry" -> listOf("入|進|乗")
            parsed.kind == "motorway_exit" -> listOf("出|降")
            parsed.kind.startsWith("roundabout") -> listOf("ラウンドアバウト|環状交差点|ロータリー", "出口")
            parsed.kind.startsWith("arrival") -> listOf("目的地|到着|着")
            parsed.kind == "departure" -> listOf("進")
            parsed.kind == "route_refresh" -> listOf("経路|ルート", "更新|戻|復旧")
            else -> emptyList()
        }
        for (pattern in required) {
            if (!Regex(pattern).containsMatchIn(shaped)) return "unsafe template omitted $pattern"
        }
        return null
    }

    internal fun parse(text: String): Parsed? {
        val whole = compact(text).removeSuffix("。").removeSuffix("．").removeSuffix(".")
        if (whole.isEmpty() || whole.length > 400) return null
        if (routeRefresh.matches(whole)) return Parsed("route_refresh", emptyMap())
        departure.matchEntire(whole)?.let { return Parsed("departure", mapOf("direction" to it.groupValues[1])) }
        turnArrivalChain.matchEntire(whole)?.let {
            val side = it.groupValues[2]
            return Parsed("turn_arrival_chain", mapOf(
                "direction" to it.groupValues[1], "arrival_side" to side, "next_maneuver" to "目的地は${side}側"
            ))
        }
        turnChain.matchEntire(whole)?.let {
            return Parsed("turn_chain", mapOf(
                "direction" to it.groupValues[1],
                "next_maneuver" to "${it.groupValues[2]}に曲がって",
            ))
        }
        arrivalSide.matchEntire(whole)?.let {
            return Parsed("arrival", mapOf("arrival_side" to it.groupValues[1]))
        }
        if (arrivalPlain.matches(whole)) return Parsed("arrival_plain", emptyMap())

        val distance = leadingDistance(whole)
        val rest = if (distance == null) whole else whole.substring(distance.end)
            .trimStart('、', ',').removePrefix("で").trimStart('、', ',')
        val lane = parseLane(rest)
        if (lane != null) {
            val after = rest.substring(lane.end)
            val laneContext = buildMap {
                distance?.let { put("distance", it.number); put("unit", it.unit) }
                put("lane_side", lane.side)
                put("lane", lane.ordinal ?: lane.side)
            }
            if (Regex("^(?:を使用して|を使って|を使用し|で)ランプ(?:に|へ)(?:進みます|進んでください|進む)$")
                    .matches(after)) {
                return Parsed(if (distance == null) "lane_ramp_reminder" else "lane_ramp_advance", laneContext, lane.variant)
            }
            if (Regex("^(?:を使用|を使って|を使用し)、?その道路に(?:はいります|入ります|入ってください)$").matches(after)) {
                return Parsed(if (distance == null) "lane_road_reminder" else "lane_road_advance", laneContext, lane.variant)
            }
            if (Regex("^(?:を使用して|を使って|を使用|で)ください$").matches(after)) {
                return Parsed("lane_select", laneContext, lane.variant)
            }
            return null
        }

        val context = mutableMapOf<String, String>()
        distance?.let { context["distance"] = it.number; context["unit"] = it.unit }
        roundabout.matchEntire(rest)?.let {
            val exit = it.groupValues[1]
            if (!validExit(exit)) return null
            context["exit_number"] = exit
            return Parsed(if (distance == null) "roundabout" else "roundabout_advance", context)
        }
        if (uturn.matches(rest)) {
            return Parsed(if (distance == null) "uturn" else "uturn_advance", context)
        }
        keep.matchEntire(rest)?.let { context["direction"] = it.groupValues[1]; return Parsed("keep", context) }
        fork.matchEntire(rest)?.let { context["direction"] = it.groupValues[1]; return Parsed("fork", context) }
        motorwayEntry.matchEntire(rest)?.let {
            context["road_name"] = it.groupValues[1]
            return Parsed("motorway_entry", context)
        }
        motorwayExit.matchEntire(rest)?.let {
            context["road_name"] = it.groupValues[1]
            if (it.groupValues[2].isNotEmpty()) context["exit_number"] = it.groupValues[2]
            return Parsed("motorway_exit", context, if (it.groupValues[2].isEmpty()) null else "exit")
        }
        turn.matchEntire(rest)?.let {
            context["direction"] = it.groupValues[2]
            if (it.groupValues[1].isNotEmpty()) return Parsed("turn_immediate", context)
            return Parsed(if (distance == null) "turn_reminder" else "turn_advance", context)
        }
        if (straight.matches(rest)) return Parsed(if (distance == null) "continue" else "continue_advance", context)
        return null
    }

    private fun leadingDistance(text: String): Distance? {
        val match = distanceAtStart.matchAt(text, 0) ?: return null
        val end = match.range.last + 1
        if (end < text.length && text[end] !in charArrayOf('、', ',', '．', '.')) {
            val next = text[end]
            if (next !in charArrayOf('右', '左', 'ラ', 'U', '高', 'モ', '有', '首', 'で')) return null
        }
        return Distance(match.groupValues[1], match.groupValues[2], match.groupValues[3], end)
    }

    private fun parseLane(text: String): Lane? {
        ordinalLaneAtStart.matchAt(text, 0)?.let {
            return Lane(it.groupValues[1], it.groupValues[2], it.range.last + 1)
        }
        sideLaneAtStart.matchAt(text, 0)?.let {
            return Lane(it.groupValues[1], null, it.range.last + 1)
        }
        return null
    }

    private fun validExit(raw: String): Boolean {
        val value = norm(raw).toIntOrNull() ?: when (raw) {
            "一" -> 1; "二" -> 2; "三" -> 3; "四" -> 4; "五" -> 5
            "六" -> 6; "七" -> 7; "八" -> 8; "九" -> 9; "十" -> 10
            else -> null
        }
        return value in 1..10
    }

    private fun compact(text: String): String =
        spaces.replace(text.trim(), "").replace('，', '、')

    private fun norm(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)

    private val SAFETY_FIELDS = setOf(
        "distance", "unit", "direction", "lane", "lane_count", "lane_side",
        "street_name", "road_number", "road_name", "exit_number", "next_maneuver", "arrival_side",
    )
}
