package com.supremeduelist.ai

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.roundToInt

private val firstMarker = Color(0xFFACCBFF)
private val secondMarker = Color(0xFFFFAECA)
private data class Mark(val point: CharacterPoint?, val label: String, val estimated: Boolean = false)

@Composable
internal fun MotionReview(frames: List<AnalyzedFrame>, uri: Uri, intervalMs: Long, restartFrom: (Long) -> Unit) {
    if (frames.isEmpty()) { Text("읽을 수 있는 프레임이 없어요. 다른 영상을 선택해 주세요."); return }
    val prefs = LocalContext.current.getSharedPreferences("motion-review-v2", Context.MODE_PRIVATE)
    val prefix = "$uri|$intervalMs|${frames.first().timeMs}|"
    val edits = remember(uri) { mutableStateMapOf<String, String>().apply {
        prefs.all.forEach { (k, v) -> if (k.startsWith(prefix) && v is String) put(k.removePrefix(prefix), v) }
    } }
    fun save(key: String, value: String?) {
        if (value == null) edits.remove(key) else edits[key] = value
        prefs.edit().putString(prefix + key, value).apply()
    }
    var index by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }
    val frame = frames[index]
    fun clock(ms: Long) = if (ms % 1000 == 0L) "${ms / 1000}초" else "%.1f초".format(ms / 1000.0)
    val sec = clock(frame.timeMs)
    val role = edits["role"]
    fun label(first: Boolean) = when (role) {
        "A" -> if (first) "내 캐릭터" else "상대"
        "B" -> if (first) "상대" else "내 캐릭터"
        else -> if (first) "후보 A" else "후보 B"
    }
    fun scene(f: AnalyzedFrame) = edits["scene:${f.timeMs}"] ?: "미분류"
    fun mark(i: Int, cyan: Boolean): Mark {
        val f = frames[i]
        if (scene(f) == "메뉴·로딩") return Mark(null, "경기 제외")
        val correction = edits["${if (cyan) "A" else "B"}:${f.timeMs}"]
        if (correction == "missing") return Mark(null, "수동 미탐지")
        val coordinates = correction?.split(',')?.mapNotNull { it.toFloatOrNull() }
        if (coordinates?.size == 2) return Mark(CharacterPoint(coordinates[0], coordinates[1]), "수동 보정")
        val direct = if (cyan) f.first else f.second
        if (direct != null) return Mark(direct, "화면 후보")
        val estimate = if (cyan) f.firstEstimate else f.secondEstimate
        val isolated = frames.getOrNull(i - 1)?.let { scene(it) == "메뉴·로딩" } == true ||
            frames.getOrNull(i + 1)?.let { scene(it) == "메뉴·로딩" } == true
        return if (estimate != null && !isolated) Mark(estimate, "앞뒤 추정", true) else Mark(null, "미탐지")
    }
    val cyan = mark(index, true)
    val yellow = mark(index, false)
    val match = frames.filter { scene(it) == "경기" }
    val directCyan = match.count { it.first != null }
    val directYellow = match.count { it.second != null }
    val checked = match.flatMap { f -> listOf("A" to f.first, "B" to f.second).mapNotNull { (label, automatic) ->
        val manual = edits["$label:${f.timeMs}"] ?: return@mapNotNull null
        val xy = manual.split(',').mapNotNull { it.toFloatOrNull() }
        if (manual == "missing") Triple(false, automatic != null, null)
        else if (xy.size == 2) Triple(true, automatic != null, automatic?.let {
            hypot((it.x - xy[0]) * f.bitmap.width, (it.y - xy[1]) * f.bitmap.height) / f.bitmap.width
        }) else null
    } }
    Text("${frames.size}개 프레임 · 경기 ${match.size}개 · 미분류 ${frames.count { scene(it) == "미분류" }}개")
    Text(if (match.isEmpty()) "경기 구간을 지정하면 메뉴를 뺀 탐지 수를 볼 수 있어요." else
        "경기 화면 후보: ${label(true)} $directCyan/${match.size} · ${label(false)} $directYellow/${match.size}")
    if (checked.isNotEmpty()) {
        Text("보정한 지점 ${checked.size}개 기준 · 누락 ${checked.count { it.first && !it.second }}개 · 오탐지 ${checked.count { !it.first && it.second }}개")
        val errors = checked.mapNotNull { it.third }
        if (errors.isNotEmpty()) Text("위치 오차 평균: 화면 너비의 ${"%.1f".format(errors.average() * 100)}%")
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { index--; editing = null }, enabled = index > 0) { Text("이전") }
        Text("$sec · ${index + 1}/${frames.size}", modifier = Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
        TextButton(onClick = { index++; editing = null }, enabled = index < frames.lastIndex) { Text("다음") }
    }
    if (frames.size > 1) Slider(value = index.toFloat(), valueRange = 0f..frames.lastIndex.toFloat(),
        onValueChange = { index = it.roundToInt(); editing = null })
    val bitmap = frame.bitmap
    Box(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
        Image(bitmap.asImageBitmap(), "$sec 영상 프레임", Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.matchParentSize().pointerInput(editing, frame.timeMs) {
            val target = editing ?: return@pointerInput
            detectTapGestures { tap ->
                save("$target:${frame.timeMs}", "${(tap.x / size.width).coerceIn(0f, 1f)},${(tap.y / size.height).coerceIn(0f, 1f)}")
                editing = null
            }
        }) {
            listOf(cyan to firstMarker, yellow to secondMarker).forEach { (mark, color) ->
                mark.point?.let { point ->
                    val center = Offset(point.x * size.width, point.y * size.height)
                    drawCircle(Color.Black, 7.dp.toPx(), center, style = Stroke(4.dp.toPx()))
                    drawCircle(color, 7.dp.toPx(), center, style = Stroke(2.dp.toPx(),
                        pathEffect = if (mark.estimated) PathEffect.dashPathEffect(floatArrayOf(4f, 4f)) else null))
                }
            }
        }
    }
    fun describe(mark: Mark) = mark.label + (mark.point?.let { " · x ${(it.x * 100).roundToInt()}%, y ${(it.y * 100).roundToInt()}%" } ?: "")
    listOf(Triple(true, cyan, frame.firstColor), Triple(false, yellow, frame.secondColor)).forEach { (isFirst, mark, rgb) ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${label(isFirst)}: ${describe(mark)}", color = if (isFirst) firstMarker else secondMarker)
            if (rgb != null && mark.label == "화면 후보") {
                val hex = "#%06X".format(rgb)
                Box(Modifier.size(16.dp).background(Color(rgb or 0xFF000000.toInt())))
                Text(hex, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    if (role == null) Text("역할 미확인 · 두 후보가 보이는 프레임에서 내 캐릭터를 지정할 수 있어요.")
    if ((cyan.point != null && yellow.point != null) || role != null) {
        val roles = if (cyan.point != null && yellow.point != null) listOf("미확인", "후보 A", "후보 B") else listOf("미확인")
        ReviewChoice("내 캐릭터", role?.let { "후보 $it" } ?: "미확인", roles) {
            save("role", it.removePrefix("후보 ").takeIf { value -> value == "A" || value == "B" })
        }
    }
    if (scene(frame) != "메뉴·로딩") {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { editing = "A" }) { Text("${label(true)} 보정") }
            TextButton(onClick = { editing = "B" }) { Text("${label(false)} 보정") }
        }
        editing?.let { target ->
            Text("프레임에서 ${label(target == "A")} 위치를 눌러 주세요.")
            Row {
                TextButton(onClick = { save("$target:${frame.timeMs}", "missing"); editing = null }) { Text("보이지 않음") }
                TextButton(onClick = { save("$target:${frame.timeMs}", null); editing = null }) { Text("자동으로 복원") }
            }
        }
    }
    ReviewChoice("장면", scene(frame), listOf("미분류", "메뉴·로딩", "경기")) {
        editing = null
        save("scene:${frame.timeMs}", it.takeUnless { it == "미분류" })
    }
    if (index > 0) TextButton(onClick = { restartFrom(frame.timeMs) }) { Text("이 프레임부터 다시 탐지") }
    var confirming by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { confirming = true }) { Text("여기부터 경기로 지정") }
    if (confirming) AlertDialog(onDismissRequest = { confirming = false }, title = { Text("경기 시작: $sec") },
        text = { Text("아직 분류하지 않은 앞 장면은 메뉴·로딩으로, 이 장면부터는 경기로 표시해요. 이미 분류한 장면은 유지해요.") },
        confirmButton = { TextButton(onClick = {
            frames.forEach { f -> if (scene(f) == "미분류") save("scene:${f.timeMs}", if (f.timeMs < frame.timeMs) "메뉴·로딩" else "경기") }
            confirming = false
        }) { Text("구간 지정") } }, dismissButton = { TextButton(onClick = { confirming = false }) { Text("취소") } })

    Text("경기 이동 궤적", style = MaterialTheme.typography.titleMedium)
    Text("실선: 직접 탐지·보정 · 점선: 앞뒤 추정 · 간격이 크면 연결하지 않아요.")
    val tracks = frames.indices.map { i -> if (scene(frames[i]) == "경기") listOf(mark(i, true), mark(i, false)) else listOf(Mark(null, ""), Mark(null, "")) }
    Canvas(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height).background(Color(0xFF10131A))) {
        tracks.zipWithNext().forEachIndexed { i, (from, to) ->
            if (frames[i + 1].timeMs - frames[i].timeMs == intervalMs) from.zip(to).forEachIndexed { channel, (a, b) ->
                val p = a.point; val q = b.point
                if (p != null && q != null && hypot(q.x - p.x, q.y - p.y) <= 0.35f) {
                    drawLine(if (channel == 0) firstMarker else secondMarker, Offset(p.x * size.width, p.y * size.height),
                        Offset(q.x * size.width, q.y * size.height), 2.dp.toPx(),
                        pathEffect = if (a.estimated || b.estimated) PathEffect.dashPathEffect(floatArrayOf(5f, 5f)) else null)
                }
            }
        }
    }
    if (scene(frame) == "경기") {
        Text("경기 관찰 기록", style = MaterialTheme.typography.titleMedium)
        Text("영상에서 확인한 내용을 직접 남겨요. 자동 판정이나 실제 무기 사거리가 아니에요.")
        val eventKey = "event:${frame.timeMs}"
        if (index in 1 until frames.lastIndex && scene(frames[index - 1]) == "경기" && scene(frames[index + 1]) == "경기" &&
            frames[index + 1].timeMs - frames[index - 1].timeMs == 2 * intervalMs) {
            val hints = listOf(true, false).mapNotNull { isCyan ->
                val points = (index - 1..index + 1).map { mark(it, isCyan) }
                val left = points[0].point; val middle = points[1].point; val right = points[2].point
                if (points.none { it.estimated } && left != null && middle != null && right != null &&
                    left.y - middle.y > 0.055f && right.y - middle.y > 0.055f &&
                    hypot(left.x - middle.x, left.y - middle.y) < 0.28f && hypot(right.x - middle.x, right.y - middle.y) < 0.28f)
                    label(isCyan) else null
            }
            if (hints.isNotEmpty()) Text("검토 후보: ${hints.joinToString("·")} 위치가 앞뒤보다 높아요. 점프인지는 영상을 확인해 주세요.")
        }
        ReviewChoice("관찰", edits[eventKey] ?: "기록 없음", listOf("기록 없음", "방향 전환", "점프", "공격", "스킬", "게이지 변화", "미확인")) {
            save(eventKey, it.takeUnless { it == "기록 없음" })
        }
        OutlinedTextField(value = edits["note:${frame.timeMs}"].orEmpty(), onValueChange = { save("note:${frame.timeMs}", it.take(240)) },
            label = { Text("무기 이름·관찰 메모") }, modifier = Modifier.fillMaxWidth())
        val a = cyan.point; val b = yellow.point
        if (a != null && b != null && !cyan.estimated && !yellow.estimated) {
            val distance = hypot((a.x - b.x) * bitmap.width, (a.y - b.y) * bitmap.height) / bitmap.width
            Text("두 위치 사이 화면 거리: 화면 너비의 ${(distance * 100).roundToInt()}%")
        }
        val previous = frames.getOrNull(index - 1)
        if (previous != null && scene(previous) == "경기" && frame.timeMs - previous.timeMs == intervalMs) {
            listOf(true, false).forEach { isFirst ->
                val from = mark(index - 1, isFirst); val to = mark(index, isFirst)
                val p = from.point; val q = to.point
                if (p != null && q != null && !from.estimated && !to.estimated) {
                    val speed = hypot(q.x - p.x, (q.y - p.y) * bitmap.height / bitmap.width) * 100_000f / intervalMs
                    Text("${label(isFirst)} 화면상 이동: ${"%.1f".format(speed)}% 너비/초")
                }
            }
        }
    }
    val events = frames.filter { scene(it) == "경기" && edits["event:${it.timeMs}"] != null }
    if (events.isNotEmpty()) {
        Text("관찰 타임라인", style = MaterialTheme.typography.titleMedium)
        events.forEach { item ->
            TextButton(onClick = { index = frames.indexOf(item); editing = null }) {
                Text("${clock(item.timeMs)} · ${edits["event:${item.timeMs}"]}")
            }
        }
    }
}

@Composable
private fun ReviewChoice(label: String, current: String, options: List<String>, onChoice: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label: $current") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { onChoice(option); open = false }) }
        }
    }
}
