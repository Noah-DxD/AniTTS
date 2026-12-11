package dev.animetts.tts

/** A deliberately bounded Japanese pack. Exact user-supplied phrases can be prepared separately. */
object NavigationCatalog {
    enum class Category { DISTANCES, MANEUVERS, ROUNDABOUTS, ANNOUNCEMENTS }
    enum class DistanceCoverage { ESSENTIAL, COMMON, EXTENDED }

    internal val basicManeuvers = mapOf(
        "左折してください" to NavigationManeuver.TURN_LEFT,
        "右折してください" to NavigationManeuver.TURN_RIGHT,
        "直進してください" to NavigationManeuver.STRAIGHT,
        "左側を進んでください" to NavigationManeuver.KEEP_LEFT,
        "右側を進んでください" to NavigationManeuver.KEEP_RIGHT,
        "斜め左方向へ進んでください" to NavigationManeuver.SLIGHT_LEFT,
        "斜め右方向へ進んでください" to NavigationManeuver.SLIGHT_RIGHT,
        "左へ大きく曲がってください" to NavigationManeuver.SHARP_LEFT,
        "右へ大きく曲がってください" to NavigationManeuver.SHARP_RIGHT,
        "Ｕターンしてください" to NavigationManeuver.U_TURN,
        "合流してください" to NavigationManeuver.MERGE,
        "分岐を左へ進んでください" to NavigationManeuver.KEEP_LEFT,
        "分岐を右へ進んでください" to NavigationManeuver.KEEP_RIGHT,
        "高速道路に入ってください" to NavigationManeuver.ENTER_MOTORWAY,
        "高速道路を降りてください" to NavigationManeuver.LEAVE_MOTORWAY,
        "出口から出てください" to NavigationManeuver.TAKE_EXIT,
        "次の出口から出てください" to NavigationManeuver.TAKE_EXIT,
        "道なりに進んでください" to NavigationManeuver.STRAIGHT,
    )

    internal val roundaboutManeuvers = mapOf(
        "ラウンドアバウトに入ってください" to NavigationManeuver.ENTER_ROUNDABOUT,
        "ラウンドアバウトを出てください" to NavigationManeuver.LEAVE_ROUNDABOUT,
        "ラウンドアバウトをそのまま進んでください" to NavigationManeuver.CONTINUE_ROUNDABOUT,
    )

    internal val announcements = listOf(
        "ルートを再検索します",
        "ルートを再計算します",
        "リルートします",
        "目的地に到着しました",
        "経由地に到着しました",
        "案内を開始します",
        "この先、トンネルに入ります",
        "この先、渋滞しています",
        "この先、通行止めです",
        "速度を落としてください",
        "この先、速度取締機があります",
        "ＧＰＳ信号が途切れました",
    )

    private val essentialMetres = listOf(50, 100, 200, 300, 500, 700, 800, 1000)
    private val commonMetres = essentialMetres + listOf(10, 20, 30, 80, 150, 250, 320, 400, 450, 600, 900)
    private val essentialKilometres = listOf("1", "2")
    private val commonKilometres = essentialKilometres + listOf("0.5", "0.8", "1.2", "1.5", "2.5", "3", "5", "10")

    private fun spokenDistances(coverage: DistanceCoverage): List<String> {
        val metres = when (coverage) {
            DistanceCoverage.ESSENTIAL -> essentialMetres
            DistanceCoverage.COMMON -> commonMetres
            DistanceCoverage.EXTENDED -> commonMetres + (10..100 step 10) + (100..1000 step 50)
        }.distinct().sorted()
        val kilometres = when (coverage) {
            DistanceCoverage.ESSENTIAL -> essentialKilometres
            DistanceCoverage.COMMON -> commonKilometres
            DistanceCoverage.EXTENDED -> commonKilometres + listOf("0.2", "0.3", "0.6", "0.7", "0.9", "1.3", "1.8", "4", "6", "8", "15", "20")
        }.sortedBy(String::toDouble)
        return metres.map { "${it}メートル" } + kilometres.map { "${it}キロメートル" }
    }

    fun phrases(categories: Set<Category>, distances: DistanceCoverage): List<String> = buildList {
        if (Category.MANEUVERS in categories) {
            addAll(basicManeuvers.keys.map { "$it。" })
            addAll(listOf(
                "次の交差点を左折してください。", "次の交差点を右折してください。",
                "次の信号を左折してください。", "次の信号を右折してください。",
                "すぐに左折してください。", "すぐに右折してください。",
                "左方向です。", "右方向です。", "左折です。", "右折です。",
            ))
        }
        if (Category.ROUNDABOUTS in categories) {
            addAll(roundaboutManeuvers.keys.map { "$it。" })
            addAll((1..10).map { "ラウンドアバウトの${it}番目の出口から出てください。" })
        }
        if (Category.ANNOUNCEMENTS in categories) {
            addAll(announcements.map { "$it。" })
            addAll(listOf(30, 40, 50, 60, 80, 100).map { "制限速度は時速${it}キロメートルです。" })
        }
        if (Category.DISTANCES in categories) {
            addAll(spokenDistances(distances).map { "${it}先、直進してください。" })
            // Prioritize frequent turn distances instead of multiplying the whole distance and action lists.
            val turns = when (distances) {
                DistanceCoverage.ESSENTIAL -> listOf(100, 300)
                DistanceCoverage.COMMON -> listOf(100, 200, 300, 500)
                DistanceCoverage.EXTENDED -> listOf(50, 100, 200, 300, 400, 500, 800, 1000)
            }
            addAll(turns.flatMap { listOf("${it}メートル先、左折してください。", "${it}メートル先、右折してください。") })
        }
    }

    fun fragments(categories: Set<Category>, distances: DistanceCoverage): List<String> = buildList {
        if (Category.DISTANCES in categories) addAll(spokenDistances(distances).map { "${it}先、" })
        if (Category.MANEUVERS in categories) {
            addAll(listOf("この先、", "続いて、", "右折して、", "左折して、"))
        }
        // Fixed complete clauses carry the same punctuation in a pack and in a modular request.
        // A caller can use their prepared full-phrase audio for these suffixes.
    }
}
