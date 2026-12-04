package com.rshock.quanjing.util

import android.content.Context
import android.graphics.PointF
import com.rshock.quanjing.core.BattleAction
import com.rshock.quanjing.core.BattleActionType
import com.rshock.quanjing.core.BattleTeam
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 战斗代打存档（新增功能）：
 * - 多队伍：名称 + 每回合操作顺序
 * - 5 个卡牌位置（不取颜色）
 * - 1 个回合检测点：固定位置、固定颜色，不受队伍影响
 * - 当前队伍/回合、异常状态、普通延迟 / 大招延迟 / 划动距离
 *
 * 注意：Global 故意用普通 class（不用 data class），保证每次 load 出来的对象
 * 引用都不同，Compose 在任何修改后都能重新组合。
 */
object BattleStore {

    private const val FILE = "battle_saves.json"

    class Global(
        var teams: MutableList<BattleTeam> = mutableListOf(),
        var currentTeamId: String? = null,
        var currentTurn: Int = 1,
        /** 5 张角色卡牌中心 */
        var cardPoints: MutableList<PointF> = mutableListOf(),
        /** 第 6 个点：回合判定点（固定 UI 元素） */
        var turnPoint: PointF? = null,
        /** 玩家回合时该点的颜色 */
        var turnColor: Int = 0,
        /** 敌方回合时该点的颜色 */
        var enemyColor: Int = 0,
        var delayAction: Long = 500L,
        /** 大招动画独立延迟 */
        var ultimateDelay: Long = 1500L,
        /** 我方回合开始后，额外等待一会再出招 */
        var turnDelay: Long = 100L,
        var swipeDistance: Float = 500f,
        /** 回合点颜色容差 */
        var threshold: Int = 60,
        /** key=角色 1~5，value 包含 silence / paralyze / sleep */
        var abnormal: MutableMap<Int, MutableSet<String>> = mutableMapOf()
    ) {
        fun currentTeam(): BattleTeam? =
            teams.firstOrNull { it.id == currentTeamId } ?: teams.firstOrNull()
    }

    fun load(ctx: Context): Global {
        val file = File(ctx.filesDir, FILE)
        if (!file.exists()) return Global()
        return try {
            val root = JSONObject(file.readText())
            val g = Global()

            val teamsArr = root.optJSONArray("teams") ?: JSONArray()
            for (i in 0 until teamsArr.length()) {
                val o = teamsArr.optJSONObject(i) ?: continue
                val t = BattleTeam(
                    id = o.optString("id").ifEmpty { newId() },
                    name = o.optString("name").ifEmpty { "队伍${i + 1}" }
                )
                val orders = o.optJSONArray("orders")
                if (orders != null) {
                    for (turn in 0 until orders.length()) {
                        val actsArr = orders.optJSONArray(turn) ?: continue
                        val acts = mutableListOf<BattleAction>()
                        for (j in 0 until actsArr.length()) {
                            val a = actsArr.optJSONObject(j) ?: continue
                            val hero = a.optInt("h", 0)
                            if (hero !in 1..5) continue
                            acts.add(BattleAction(hero, BattleActionType.fromCode(a.optString("t", "A"))))
                        }
                        // 每回合每个角色只保留一个动作，最多 5 个
                        val seen = mutableSetOf<Int>()
                        acts.removeAll { !seen.add(it.hero) }
                        while (acts.size > 5) acts.removeAt(acts.size - 1)
                        t.orders.add(acts)
                    }
                }
                g.teams.add(t)
            }

            g.currentTeamId = root.optString("currentTeamId").ifEmpty { null }
            g.currentTurn = root.optInt("currentTurn", 1).coerceAtLeast(1)
            g.delayAction = root.optLong("delayAction", 500L).coerceAtLeast(0L)
            g.ultimateDelay = root.optLong("ultimateDelay", 1500L).coerceAtLeast(0L)
            g.turnDelay = root.optLong("turnDelay", 100L).coerceAtLeast(0L)
            g.swipeDistance = root.optDouble("swipeDistance", 500.0).toFloat()
            g.threshold = root.optInt("threshold", 60)

            val pts = root.optJSONArray("cardPoints")
            if (pts != null) {
                for (i in 0 until pts.length()) {
                    val p = pts.optJSONObject(i) ?: continue
                    g.cardPoints.add(PointF(p.optDouble("x", 0.0).toFloat(), p.optDouble("y", 0.0).toFloat()))
                }
            }

            val tp = root.optJSONObject("turnPoint")
            if (tp != null) {
                g.turnPoint = PointF(tp.optDouble("x", 0.0).toFloat(), tp.optDouble("y", 0.0).toFloat())
            }
            g.turnColor = root.optInt("turnColor", 0)
            g.enemyColor = root.optInt("enemyColor", 0)

            // 旧版本默认值迁移到新默认值
            if (g.delayAction == 120L) g.delayAction = 500L
            if (g.ultimateDelay == 900L) g.ultimateDelay = 1500L
            if (g.swipeDistance == 260f) g.swipeDistance = 500f

            val abn = root.optJSONObject("abnormal")
            if (abn != null) {
                for (hero in 1..5) {
                    val arr = abn.optJSONArray(hero.toString()) ?: continue
                    val set = mutableSetOf<String>()
                    for (k in 0 until arr.length()) set.add(arr.optString(k))
                    if (set.isNotEmpty()) g.abnormal[hero] = set
                }
            }

            if (g.currentTeamId == null) g.currentTeamId = g.teams.firstOrNull()?.id
            g
        } catch (_: Exception) {
            Global()
        }
    }

    fun save(ctx: Context, g: Global) {
        try {
            val root = JSONObject()

            val teamsArr = JSONArray()
            for (t in g.teams) {
                val o = JSONObject()
                o.put("id", t.id)
                o.put("name", t.name)
                val ordersArr = JSONArray()
                for (acts in t.orders) {
                    val actsArr = JSONArray()
                    for (a in acts) {
                        actsArr.put(JSONObject().put("h", a.hero).put("t", a.type.code()))
                    }
                    ordersArr.put(actsArr)
                }
                o.put("orders", ordersArr)
                teamsArr.put(o)
            }
            root.put("teams", teamsArr)
            root.put("currentTeamId", g.currentTeamId ?: "")
            root.put("currentTurn", g.currentTurn)
            root.put("delayAction", g.delayAction)
            root.put("ultimateDelay", g.ultimateDelay)
            root.put("turnDelay", g.turnDelay)
            root.put("swipeDistance", g.swipeDistance.toDouble())
            root.put("threshold", g.threshold)

            val pts = JSONArray()
            for (p in g.cardPoints) {
                pts.put(JSONObject().put("x", p.x.toDouble()).put("y", p.y.toDouble()))
            }
            root.put("cardPoints", pts)

            g.turnPoint?.let { p ->
                root.put("turnPoint", JSONObject().put("x", p.x.toDouble()).put("y", p.y.toDouble()))
            }
            root.put("turnColor", g.turnColor)
            root.put("enemyColor", g.enemyColor)

            val abn = JSONObject()
            for ((hero, set) in g.abnormal) {
                if (set.isEmpty()) continue
                abn.put(hero.toString(), JSONArray(set.toList()))
            }
            root.put("abnormal", abn)

            File(ctx.filesDir, FILE).writeText(root.toString())
        } catch (_: Exception) {
        }
    }

    fun addTeam(g: Global, name: String): BattleTeam {
        val t = BattleTeam(newId(), name.ifBlank { "队伍${g.teams.size + 1}" })
        g.teams.add(t)
        if (g.currentTeamId == null) g.currentTeamId = t.id
        return t
    }

    fun deleteTeam(ctx: Context, g: Global, teamId: String) {
        g.teams.removeAll { it.id == teamId }
        if (g.currentTeamId == teamId) g.currentTeamId = g.teams.firstOrNull()?.id
        save(ctx, g)
    }

    fun setAbnormal(g: Global, hero: Int, flag: String, on: Boolean) {
        val set = g.abnormal.getOrPut(hero) { mutableSetOf() }
        if (on) set.add(flag) else set.remove(flag)
        if (set.isEmpty()) g.abnormal.remove(hero)
    }

    fun hasAbnormal(g: Global, hero: Int, flag: String): Boolean =
        g.abnormal[hero]?.contains(flag) == true

    private fun newId(): String = java.util.UUID.randomUUID().toString()
}
