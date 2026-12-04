package com.rshock.quanjing.core

/**
 * 战斗代打：数据模型 / 顺序解析 / 卡牌颜色判定
 * 备注：本文件为新增功能，不依赖原有征才任何逻辑。
 */

enum class BattleActionType {
    ATTACK, ULTIMATE, DEFEND;

    /** 表格里显示的简写 */
    fun label(): String = when (this) {
        ATTACK -> "攻"
        ULTIMATE -> "大"
        DEFEND -> "防"
    }

    fun code(): String = when (this) {
        ATTACK -> "A"
        ULTIMATE -> "U"
        DEFEND -> "D"
    }

    companion object {
        fun fromText(raw: String): BattleActionType? {
            val s = raw.trim()
            if (s.isEmpty()) return null
            return when {
                s == "攻" || s == "攻击" || s == "普攻" -> ATTACK
                s == "大" || s == "大招" -> ULTIMATE
                s == "防" || s == "防御" -> DEFEND
                s.equals("a", true) || s.equals("attack", true) -> ATTACK
                s.equals("u", true) || s.equals("ult", true) || s.equals("ultimate", true) -> ULTIMATE
                s.equals("d", true) || s.equals("def", true) || s.equals("defend", true) -> DEFEND
                else -> null
            }
        }

        fun fromCode(code: String): BattleActionType = when (code.uppercase()) {
            "U" -> ULTIMATE
            "D" -> DEFEND
            else -> ATTACK
        }
    }
}

/** 一次动作：1~5 号角色 + 动作类型 */
data class BattleAction(val hero: Int, val type: BattleActionType) {
    fun display(): String = "$hero${type.label()}"
}

/** 队伍存档：名称 + 每回合操作顺序（顺序即 1~5 的动作先后） */
data class BattleTeam(
    val id: String,
    var name: String,
    var orders: MutableList<MutableList<BattleAction>> = mutableListOf()
)

/**
 * 战斗顺序解析：
 * 支持截图里的格式：
 *   1t: 2大 > 3大 > 4大 > 1大 > 5大
 *   2t: 3攻 > 2攻 > 4攻 > 1攻 > 5攻
 * 同时兼容 "第1回合："、"1:"、全角数字、箭头/逗号分隔，以及 攻/大/防 与 A/U/D。
 */
object BattleOrderParser {

    private val turnLine = Regex("^(?:第)?(\\d+)\\s*(?:t|T|回合|turn)?\\s*[:：]\\s*(.+)$")
    private val tokenRegex = Regex("^([1-5])\\s*(.*)$")

    fun parse(text: String): MutableList<MutableList<BattleAction>>? {
        if (text.isBlank()) return null
        val byTurn = sortedMapOf<Int, MutableList<BattleAction>>()

        for (rawLine in text.lines()) {
            val line = normalizeDigits(rawLine.trim())
                .replace('：', ':')
                .replace('＞', '>')
            if (line.isEmpty()) continue
            val m = turnLine.find(line) ?: continue
            val turn = m.groupValues[1].toIntOrNull() ?: continue
            if (turn < 1) continue
            val body = m.groupValues[2]
            val acts = mutableListOf<BattleAction>()
            for (rawToken in body.split('>', '→', ',', '，', ';', '；', '、')) {
                val token = rawToken.trim().replace(" ", "")
                if (token.isEmpty()) continue
                parseToken(token)?.let { acts.add(it) }
            }
            // 每回合每个角色只保留一个动作，最多 5 个
            val seenHero = mutableSetOf<Int>()
            acts.removeAll { !seenHero.add(it.hero) }
            while (acts.size > 5) acts.removeAt(acts.size - 1)
            if (acts.isNotEmpty()) byTurn[turn] = acts
        }

        if (byTurn.isEmpty()) return null
        val maxTurn = byTurn.keys.maxOrNull() ?: return null
        val out = MutableList(maxTurn) { mutableListOf<BattleAction>() }
        for ((turn, acts) in byTurn) {
            if (turn in 1..maxTurn) out[turn - 1] = acts
        }
        return out
    }

    fun format(orders: List<List<BattleAction>>): String =
        orders.mapIndexed { i, acts ->
            "${i + 1}t: " + acts.joinToString(" > ") { it.display() }
        }.joinToString("\n")

    private fun parseToken(token: String): BattleAction? {
        val m = tokenRegex.find(token) ?: return null
        val hero = m.groupValues[1].toIntOrNull() ?: return null
        val rest = m.groupValues[2].trim()
        val type = if (rest.isEmpty()) BattleActionType.ATTACK
        else BattleActionType.fromText(rest) ?: return null
        return BattleAction(hero, type)
    }

    private fun normalizeDigits(s: String): String = buildString {
        for (ch in s) {
            append(
                when (ch) {
                    in '０'..'９' -> ('0' + (ch - '０'))
                    else -> ch
                }
            )
        }
    }
}

/**
 * 卡牌颜色判定：
 * - 角色行动后卡牌会变暗，直到玩家回合恢复原色
 * - 每张卡牌颜色不一样，所以基准色来自校准采样，不内置
 */
object BattleColor {

    /** 固定回合色：我方白色 / 敌方灰色（直接写在代码里） */
    val PLAYER_TURN: Int = 0xFFFFFFFF.toInt()
    val ENEMY_TURN: Int = 0xFF808080.toInt()
    const val TURN_TOL = 40

    fun distance(a: Int, b: Int): Int {
        val ar = (a shr 16) and 0xFF; val ag = (a shr 8) and 0xFF; val ab = a and 0xFF
        val br = (b shr 16) and 0xFF; val bg = (b shr 8) and 0xFF; val bb = b and 0xFF
        return maxOf(Math.abs(ar - br), Math.abs(ag - bg), Math.abs(ab - bb))
    }

    fun luminance(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (299 * r + 587 * g + 114 * b) / 1000
    }

    /** 与基准色相比是否已经变暗（保留给旧逻辑参考） */
    fun isDark(now: Int, base: Int, tol: Int = 60): Boolean {
        if (base == 0 || now == 0) return false
        val lb = luminance(base)
        val ln = luminance(now)
        return if (lb >= 50) {
            ln < (lb * 0.72f).toInt() || ln < lb - 45
        } else {
            distance(now, base) > tol
        }
    }
}
