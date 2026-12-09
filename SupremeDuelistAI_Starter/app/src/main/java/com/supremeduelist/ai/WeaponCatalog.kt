package com.supremeduelist.ai

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.json.JSONObject

private val SHAPE_ORDER = listOf("장검·창형", "중형·원거리형", "구체·방패형", "특수·곡선형")

@Composable
internal fun WeaponCatalog(close: () -> Unit) {
    val context = LocalContext.current
    val weapons = remember(context) {
        runCatching {
            val array = context.assets.open("weapons_ko.json").bufferedReader().use {
                JSONObject(it.readText()).getJSONArray("weapons")
            }
            List(array.length()) { array.getJSONObject(it) }
        }.getOrNull()
    }
    val shapeMap = remember(context) { WeaponRecognizer.getAllShapeClasses(context) }

    var query by remember { mutableStateOf("") }
    var shapeFilter by remember { mutableStateOf<String?>(null) }
    var rank by remember { mutableStateOf<String?>(null) }
    var type by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<JSONObject?>(null) }

    val entries = weapons.orEmpty()
    val results = entries.filter { item ->
        val wid = item.optInt("id")
        val shape = shapeMap[wid] ?: "미분류"
        (item.field("nameKo").contains(query.trim(), true) || item.field("name").contains(query.trim(), true)) &&
            (shapeFilter == null || shape == shapeFilter) &&
            (rank == null || item.field("rank") == rank) &&
            (type == null || type in item.types())
    }

    val grouped = remember(results, shapeMap) {
        val byShape = results.groupBy { shapeMap[it.optInt("id")] ?: "미분류" }
        val orderedKeys = SHAPE_ORDER.filter { byShape.containsKey(it) } +
            byShape.keys.filter { it !in SHAPE_ORDER }
        orderedKeys.map { key -> key to byShape[key].orEmpty() }
    }

    Dialog(onDismissRequest = { if (selected != null) selected = null else close() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (selected == null) "무기 도감 66종 (이미지 형태 분류)" else selected!!.field("nameKo"), style = MaterialTheme.typography.headlineSmall)
                Text("무기 실제 이미지의 길이·형태·색상을 분석해 4가지로 분류했어요.", style = MaterialTheme.typography.bodySmall)
                val detail = selected
                if (detail != null) {
                    val wid = detail.optInt("id")
                    val icon = remember(wid) { WeaponRecognizer.loadIcon(context, wid) }
                    val shapeLabel = shapeMap[wid] ?: "미분류"
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (icon != null) {
                            Image(icon.asImageBitmap(), detail.field("nameKo"), Modifier.size(72.dp))
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(8.dp)) {
                                Text("이미지 분류: $shapeLabel", Modifier.padding(horizontal = 8.dp, vertical = 3.dp), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text("${detail.field("name")} · ${detail.field("rank")} · ${detail.field("type")}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(listOf("영문 이름" to "name", "등급" to "rank", "유형" to "type", "충전" to "charge", "스킬" to "skills", "참고" to "notes")) { (label, key) ->
                            Text(label, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            Text(detail.field(key))
                        }
                    }
                } else {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("한글·영문 이름 검색") }, singleLine = true)

                    // Visual shape category chips
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = shapeFilter == null,
                            onClick = { shapeFilter = null },
                            label = { Text("전체 (${entries.size})", fontSize = 12.sp) }
                        )
                        SHAPE_ORDER.forEach { cat ->
                            val count = entries.count { (shapeMap[it.optInt("id")] ?: "미분류") == cat }
                            FilterChip(
                                selected = shapeFilter == cat,
                                onClick = { shapeFilter = if (shapeFilter == cat) null else cat },
                                label = { Text("$cat ($count)", fontSize = 12.sp) }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CatalogFilter("등급", rank, entries.map { it.field("rank") }.distinct().sorted()) { rank = it }
                        CatalogFilter("유형", type, entries.flatMap { it.types() }.distinct().sorted()) { type = it }
                    }
                    Text(if (weapons == null) "무기 자료를 읽지 못했어요." else if (results.isEmpty()) "검색어나 필터를 바꿔 보세요." else "${results.size} / ${entries.size}종")

                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        grouped.forEach { (category, list) ->
                            item(key = "header_$category") {
                                Text(
                                    "$category (${list.size}종)",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                                )
                            }
                            items(list, key = { it.getInt("id") }) { item ->
                                val wid = item.getInt("id")
                                val icon = remember(wid) { WeaponRecognizer.loadIcon(context, wid) }
                                Card(onClick = { selected = item }, modifier = Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        if (icon != null) {
                                            Image(icon.asImageBitmap(), item.field("nameKo"), Modifier.size(44.dp))
                                        }
                                        Column(Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(item.field("nameKo"), style = MaterialTheme.typography.titleMedium)
                                                Surface(color = Color(0xFF283447), shape = RoundedCornerShape(6.dp)) {
                                                    Text(category, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), color = Color(0xFF9CBFFF), fontSize = 10.sp)
                                                }
                                            }
                                            Text("${item.field("name")} · ${item.field("rank")} · ${item.field("type")}", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = { if (detail != null) selected = null else close() }) {
                    Text(if (detail != null) "목록으로" else "닫기")
                }
            }
        }
    }
}

private fun JSONObject.field(key: String) = if (isNull(key)) "미확인" else optString(key).trim().ifEmpty { "미확인" }
private fun JSONObject.types() = field("type").split('·').map { it.trim() }

@Composable
private fun CatalogFilter(label: String, selected: String?, values: List<String>, choose: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("$label: ${selected ?: "전체"}") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("전체") }, onClick = { choose(null); expanded = false })
            values.forEach { value ->
                DropdownMenuItem(text = { Text(value) }, onClick = { choose(value); expanded = false })
            }
        }
    }
}
