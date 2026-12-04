package com.rshock.quanjing.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rshock.quanjing.auto.OcrEngine
import com.rshock.quanjing.core.BattleAction
import com.rshock.quanjing.core.BattleActionType
import com.rshock.quanjing.core.BattleOrderParser
import com.rshock.quanjing.core.BattleTeam
import com.rshock.quanjing.util.BattleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 战斗设置页（新增）
 * - 只保留“切换队伍”按钮（识别/校准/开始代打从长按菜单进入）
 * - 顺序使用三行数字表：上=大招，中=攻击，下=防御；数字=动作顺序，列=角色
 * - 延迟：普通动作延迟 / 大招动画独立延迟 / 划动距离
 * - 多队伍存档、顺序导入
 */
@Composable
fun BattleSettingsScreen(
    onBack: () -> Unit,
    onOpenRecruit: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var global by remember { mutableStateOf(BattleStore.load(ctx)) }
    var page by remember { mutableStateOf("main") }
    var editingTeamId by remember { mutableStateOf<String?>(null) }

    var showAddTeam by remember { mutableStateOf(false) }
    var addTeamName by remember { mutableStateOf("") }
    var renameTeamId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showSwitchTeam by remember { mutableStateOf(false) }
    var showImportText by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }

    var swipeText by remember { mutableStateOf(global.swipeDistance.toInt().toString()) }

    fun reload() {
        global = BattleStore.load(ctx)
        swipeText = global.swipeDistance.toInt().toString()
    }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    fun save() {
        BattleStore.save(ctx, global)
        reload()
    }

    fun applyImported(text: String): Boolean {
        val parsed = BattleOrderParser.parse(text)
        if (parsed == null) {
            toast("没有解析到回合顺序")
            return false
        }
        val team = global.currentTeam()
        if (team == null) {
            toast("请先添加队伍")
            return false
        }
        team.orders = parsed
        save()
        val incomplete = parsed.mapIndexedNotNull { index, acts ->
            if (acts.size < 5) "第${index + 1}回合（${acts.size}/5）" else null
        }
        if (incomplete.isNotEmpty()) {
            android.app.AlertDialog.Builder(ctx)
                .setTitle("导入提醒")
                .setMessage(
                    "已导入，但以下回合动作不足 5 个：\n" +
                            incomplete.joinToString("\n") +
                            "\n可能有角色漏点，请检查出招顺序。"
                )
                .setPositiveButton("知道了", null)
                .show()
        } else {
            toast("已导入 ${parsed.size} 个回合")
        }
        return true
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
            }
            if (bmp == null) {
                toast("读取图片失败")
                return@launch
            }
            val lines = OcrEngine.recognize(bmp)
            bmp.recycle()
            val text = lines.joinToString("\n") { it.text }
            if (!applyImported(text)) {
                importText = text
                showImportText = true
            }
        }
    }

    val team = global.currentTeam()

    if (page == "order" && editingTeamId != null) {
        val et = global.teams.firstOrNull { it.id == editingTeamId }
        if (et != null) {
            BattleOrderEditor(
                team = et,
                onChanged = { reload() },
                onBack = { page = "main"; editingTeamId = null },
                onImportImage = { imagePicker.launch("image/*") }
            )
            return
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        SettingsTabs(
            current = "battle",
            onRecruit = onOpenRecruit,
            onBattle = {}
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("战斗设置", fontSize = 22.sp, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onBack) { Text("返回") }
        }
        Spacer(Modifier.height(8.dp))

        // ===== 当前队伍 =====
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("当前队伍", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                Text(team?.name ?: "（还没有队伍，请先添加）", fontSize = 18.sp)
                if (team != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "顺序 ${team.orders.size} 回合 · 卡位 ${global.cardPoints.size}/5 · 回合点 " +
                                if (global.turnPoint != null && global.turnColor != 0) "已校准" else "未校准",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showSwitchTeam = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = global.teams.isNotEmpty()
                ) { Text("切换队伍") }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("队伍存档", fontSize = 16.sp)
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = {
                addTeamName = "队伍${global.teams.size + 1}"
                showAddTeam = true
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("添加队伍") }

        global.teams.forEach { t ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.name, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        if (t.id == global.currentTeamId) {
                            Text("当前", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Text("顺序 ${t.orders.size} 回合", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(6.dp))
                    Row {
                        TextButton(onClick = {
                            global.currentTeamId = t.id
                            save()
                        }) { Text("设为当前") }
                        TextButton(onClick = {
                            renameTeamId = t.id
                            renameText = t.name
                        }) { Text("命名") }
                        TextButton(onClick = {
                            global.currentTeamId = t.id
                            BattleStore.save(ctx, global)
                            editingTeamId = t.id
                            page = "order"
                        }) { Text("调整顺序") }
                        TextButton(onClick = {
                            BattleStore.deleteTeam(ctx, global, t.id)
                            reload()
                            toast("已删除")
                        }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()

        // ===== 划动 =====
        Spacer(Modifier.height(8.dp))
        Text("上划大招 / 下拉防御的距离（像素）", fontSize = 14.sp)
        OutlinedTextField(
            value = swipeText,
            onValueChange = { raw ->
                val v = raw.filter { c -> c.isDigit() }.take(4)
                swipeText = v
                v.toIntOrNull()?.let {
                    global.swipeDistance = it.toFloat().coerceAtLeast(40f)
                    BattleStore.save(ctx, global)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("默认 500") }
        )

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()

        // ===== 导入 =====
        Text("操作顺序导入", fontSize = 16.sp)
        Text(
            "格式：1t: 2大 > 3攻 > 4防；导入到当前队伍\n" +
                    "攻=攻击，大=大招，防=防御",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
        )
        Row {
            OutlinedButton(
                onClick = { imagePicker.launch("image/*") },
                modifier = Modifier.weight(1f)
            ) { Text("从图片导入") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = { importText = ""; showImportText = true },
                modifier = Modifier.weight(1f)
            ) { Text("从文字导入") }
        }
        Spacer(Modifier.height(24.dp))
    }

    // ---------- 对话框 ----------
    if (showAddTeam) {
        AlertDialog(
            onDismissRequest = { showAddTeam = false },
            title = { Text("添加队伍") },
            text = {
                OutlinedTextField(
                    value = addTeamName,
                    onValueChange = { addTeamName = it },
                    singleLine = true,
                    label = { Text("队伍名称") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    BattleStore.addTeam(global, addTeamName)
                    save()
                    showAddTeam = false
                }) { Text("添加") }
            },
            dismissButton = { TextButton(onClick = { showAddTeam = false }) { Text("取消") } }
        )
    }

    renameTeamId?.let { id ->
        AlertDialog(
            onDismissRequest = { renameTeamId = null },
            title = { Text("队伍命名") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = global.teams.firstOrNull { it.id == id }
                    if (t != null) t.name = renameText.ifBlank { "未命名" }
                    save()
                    renameTeamId = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameTeamId = null }) { Text("取消") } }
        )
    }

    if (showSwitchTeam) {
        AlertDialog(
            onDismissRequest = { showSwitchTeam = false },
            title = { Text("切换当前队伍") },
            text = {
                Column {
                    if (global.teams.isEmpty()) Text("暂无队伍")
                    global.teams.forEach { t ->
                        TextButton(
                            onClick = {
                                global.currentTeamId = t.id
                                save()
                                showSwitchTeam = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                t.name + if (t.id == global.currentTeamId) "（当前）" else "",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showSwitchTeam = false }) { Text("关闭") } }
        )
    }

    if (showImportText) {
        AlertDialog(
            onDismissRequest = { showImportText = false },
            title = { Text("粘贴操作顺序") },
            text = {
                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    label = { Text("1t: 2大 > 3大 > ...") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (applyImported(importText)) showImportText = false
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { showImportText = false }) { Text("取消") } }
        )
    }
}

/** 三行数字顺序编辑器：上=大招，中=攻击，下=防御 */
@Composable
private fun BattleOrderEditor(
    team: BattleTeam,
    onChanged: () -> Unit,
    onBack: () -> Unit,
    onImportImage: () -> Unit
) {
    val ctx = LocalContext.current
    var showTextImport by remember { mutableStateOf(false) }
    var textImport by remember { mutableStateOf("") }

    fun modify(block: (MutableList<MutableList<BattleAction>>) -> Unit) {
        val g = BattleStore.load(ctx)
        val t = g.teams.firstOrNull { it.id == team.id } ?: return
        block(t.orders)
        BattleStore.save(ctx, g)
        onChanged()
    }

    fun tapCell(turn: Int, hero: Int, type: BattleActionType) {
        modify { orders ->
            if (turn !in orders.indices) return@modify
            val acts = orders[turn]
            val idx = acts.indexOfFirst { it.hero == hero }
            if (idx >= 0) {
                if (acts[idx].type == type) acts.removeAt(idx)
                else acts[idx] = BattleAction(hero, type)
            } else if (acts.size < 5) {
                acts.add(BattleAction(hero, type))
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("返回") }
            Spacer(Modifier.width(8.dp))
            Text("顺序：${team.name}", fontSize = 20.sp, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "三行：上=大招，中=攻击，下=防御；列=角色 1~5；数字=出招顺序。\n" +
                    "依次点格子即可按 1→5 编号；再点已编号的格子可取消或改动作。",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.height(8.dp))
        Row {
            OutlinedButton(onClick = onImportImage, modifier = Modifier.weight(1f)) {
                Text("图片导入")
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = {
                    textImport = BattleOrderParser.format(team.orders)
                    showTextImport = true
                },
                modifier = Modifier.weight(1f)
            ) { Text("文字导入") }
        }
        Spacer(Modifier.height(8.dp))

        team.orders.forEachIndexed { ti, acts ->
            TurnGridCard(
                turn = ti,
                acts = acts,
                onTap = { hero, type -> tapCell(ti, hero, type) },
                onClear = { modify { orders -> if (ti in orders.indices) orders[ti].clear() } },
                onDelete = { modify { orders -> if (ti in orders.indices) orders.removeAt(ti) } }
            )
            Spacer(Modifier.height(8.dp))
        }

        OutlinedButton(
            onClick = { modify { orders -> orders.add(mutableListOf()) } },
            modifier = Modifier.fillMaxWidth()
        ) { Text("添加回合") }
        Spacer(Modifier.height(24.dp))
    }

    if (showTextImport) {
        AlertDialog(
            onDismissRequest = { showTextImport = false },
            title = { Text("文字导入顺序") },
            text = {
                OutlinedTextField(
                    value = textImport,
                    onValueChange = { textImport = it },
                    modifier = Modifier.fillMaxWidth().height(240.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val parsed = BattleOrderParser.parse(textImport)
                    if (parsed != null) {
                        modify { orders ->
                            orders.clear()
                            orders.addAll(parsed)
                        }
                        showTextImport = false
                    } else {
                        Toast.makeText(ctx, "解析失败", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showTextImport = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun TurnGridCard(
    turn: Int,
    acts: List<BattleAction>,
    onTap: (hero: Int, type: BattleActionType) -> Unit,
    onClear: () -> Unit,
    onDelete: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("第 ${turn + 1} 回合", fontSize = 15.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onClear) { Text("清空") }
                TextButton(onClick = onDelete) {
                    Text("删除回合", color = MaterialTheme.colorScheme.error)
                }
            }
            // 角色列号
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("", modifier = Modifier.width(34.dp))
                for (h in 1..5) {
                    Text(
                        "$h",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
            listOf(
                BattleActionType.ULTIMATE,
                BattleActionType.ATTACK,
                BattleActionType.DEFEND
            ).forEach { type ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(type.label(), fontSize = 13.sp, modifier = Modifier.width(34.dp))
                    for (h in 1..5) {
                        val idx = acts.indexOfFirst { it.hero == h && it.type == type }
                        val number = if (idx >= 0) idx + 1 else 0
                        val bg = when (type) {
                            BattleActionType.ULTIMATE -> Color(0xFFFF9800)
                            BattleActionType.ATTACK -> Color(0xFF3F51B5)
                            BattleActionType.DEFEND -> Color(0xFF4CAF50)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(2.dp)
                                .height(30.dp)
                                .background(
                                    if (number > 0) bg else Color(0x11000000),
                                    androidx.compose.foundation.shape.RoundedCornerShape(4.dp)
                                )
                                .clickable { onTap(h, type) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (number > 0) "$number" else "",
                                fontSize = 14.sp,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}
