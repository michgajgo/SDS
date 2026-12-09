package com.supremeduelist.ai

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.json.JSONObject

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
    var query by remember { mutableStateOf("") }
    var rank by remember { mutableStateOf<String?>(null) }
    var type by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    val entries = weapons.orEmpty()
    val results = entries.filter { item ->
        (item.field("nameKo").contains(query.trim(), true) || item.field("name").contains(query.trim(), true)) &&
            (rank == null || item.field("rank") == rank) && (type == null || type in item.types())
    }
    Dialog(onDismissRequest = { if (selected != null) selected = null else close() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.86f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (selected == null) "무기 도감 66종" else selected!!.field("nameKo"), style = MaterialTheme.typography.headlineSmall)
                Text("무기 이미지는 Supreme Duelist 커뮤니티 위키, 설명은 제공 PDF 기반이에요.", style = MaterialTheme.typography.bodySmall)
                val detail = selected
                if (detail != null) {
                    val icon = remember(detail.optInt("id")) { WeaponRecognizer.loadIcon(context, detail.optInt("id")) }
                    if (icon != null) {
                        Image(icon.asImageBitmap(), detail.field("nameKo"), Modifier.size(72.dp).align(Alignment.CenterHorizontally))
                    }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(listOf("영문 이름" to "name", "등급" to "rank", "유형" to "type", "충전" to "charge", "스킬" to "skills", "참고" to "notes")) { (label, key) ->
                            Text(label, color = MaterialTheme.colorScheme.primary)
                            Text(detail.field(key))
                        }
                    }
                } else {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("한글·영문 이름 검색") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CatalogFilter("등급", rank, entries.map { it.field("rank") }.distinct().sorted()) { rank = it }
                        CatalogFilter("유형", type, entries.flatMap { it.types() }.distinct().sorted()) { type = it }
                    }
                    Text(if (weapons == null) "무기 자료를 읽지 못했어요." else if (results.isEmpty()) "검색어나 필터를 바꿔 보세요." else "${results.size} / ${entries.size}종")
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(results, key = { it.getInt("id") }) { item ->
                            val wid = item.getInt("id")
                            val icon = remember(wid) { WeaponRecognizer.loadIcon(context, wid) }
                            Card(onClick = { selected = item }, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (icon != null) {
                                        Image(icon.asImageBitmap(), item.field("nameKo"), Modifier.size(40.dp))
                                    }
                                    Column {
                                        Text(item.field("nameKo"), style = MaterialTheme.typography.titleMedium)
                                        Text("${item.field("name")} · ${item.field("rank")} · ${item.field("type")}", style = MaterialTheme.typography.bodySmall)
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
