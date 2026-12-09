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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlin.math.roundToInt

private val firstMarker = Color(0xFFACCBFF)
private val secondMarker = Color(0xFFFFAECA)

private data class Mark(val point: CharacterPoint?, val label: String, val estimated: Boolean = false)

@Composable
internal fun MotionReview(
    initialFrames: List<AnalyzedFrame>,
    uri: Uri,
    intervalMs: Long,
    restartFrom: (Long) -> Unit
) {
    if (initialFrames.isEmpty()) {
        Text("읽을 수 있는 프레임이 없어요. 다른 영상을 선택해 주세요.")
        return
    }
    val context = LocalContext.current
    val weapons = remember(context) { WeaponRepository.load(context) }
    var frames by remember(initialFrames) { mutableStateOf(initialFrames) }
    val prefs = context.getSharedPreferences("motion-review-v3", Context.MODE_PRIVATE)
    val prefix = "$uri|$intervalMs|${frames.first().timeMs}|"
    val edits = remember(prefix) {
        mutableStateMapOf<String, String>().apply {
            prefs.all.forEach { (k, v) ->
                if (k.startsWith(prefix) && v is String) put(k.removePrefix(prefix), v)
            }
        }
    }
    fun save(key: String, value: String?) {
        if (value == null) edits.remove(key) else edits[key] = value
        prefs.edit().putString(prefix + key, value).apply()
    }

    var index by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }
    var sampledColorA by remember(prefix) { mutableStateOf(edits["colorA"]?.toIntOrNull()) }
    var sampledColorB by remember(prefix) { mutableStateOf(edits["colorB"]?.toIntOrNull()) }

    val frame = frames[index.coerceIn(0, frames.lastIndex)]
    fun clock(ms: Long) = if (ms % 1000L == 0L) "${ms / 1000L}초" else "%.1f초".format(ms / 1000.0)
    val sec = clock(frame.timeMs)
    val role = edits["role"]

    fun label(first: Boolean) = when (role) {
        "A" -> if (first) "내 캐릭터" else "상대"
        "B" -> if (first) "상대" else "내 캐릭터"
        else -> if (first) "후보 A" else "후보 B"
    }

    fun scene(f: AnalyzedFrame) = edits["scene:${f.timeMs}"] ?: "미분류"

    fun mark(i: Int, first: Boolean): Mark {
        val f = frames[i]
        if (scene(f) == "메뉴·로딩") return Mark(null, "경기 제외")
        val correction = edits["${if (first) "A" else "B"}:${f.timeMs}"]
        if (correction == "missing") return Mark(null, "수동 미탐지")
        val coordinates = correction?.split(',')?.mapNotNull { it.toFloatOrNull() }
        if (coordinates?.size == 2) return Mark(CharacterPoint(coordinates[0], coordinates[1]), "수동 보정")
        val direct = if (first) f.first else f.second
        if (direct != null) return Mark(direct, "스틱맨 탐지")
        val estimate = if (first) f.firstEstimate else f.secondEstimate
        val isolated = frames.getOrNull(i - 1)?.let { scene(it) == "메뉴·로딩" } == true ||
            frames.getOrNull(i + 1)?.let { scene(it) == "메뉴·로딩" } == true
        return if (estimate != null && !isolated) Mark(estimate, "앞뒤 추정", true) else Mark(null, "미탐지")
    }

    val firstMark = mark(index, true)
    val secondMark = mark(index, false)
    val match = frames.filter { scene(it) == "경기" }
    val directA = match.count { it.first != null }
    val directB = match.count { it.second != null }

    Text("${frames.size}개 프레임 · 경기 ${match.size}개 · 미분류 ${frames.count { scene(it) == "미분류" }}개")
    Text(
        if (match.isEmpty()) "경기 구간을 지정하면 메뉴를 뺀 탐지 수를 볼 수 있어요."
        else "경기 직접 탐지: ${label(true)} $directA/${match.size} · ${label(false)} $directB/${match.size}"
    )

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { index--; editing = null }, enabled = index > 0) { Text("이전") }
        Text("$sec · ${index + 1}/${frames.size}", modifier = Modifier.align(Alignment.CenterVertically))
        TextButton(onClick = { index++; editing = null }, enabled = index < frames.lastIndex) { Text("다음") }
    }
    if (frames.size > 1) {
        Slider(
            value = index.toFloat(),
            valueRange = 0f..frames.lastIndex.toFloat(),
            onValueChange = { index = it.roundToInt(); editing = null }
        )
    }

    val bitmap = frame.bitmap
    Box(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
        Image(bitmap.asImageBitmap(), "$sec 영상 프레임", Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.matchParentSize().pointerInput(editing, frame.timeMs) {
            val target = editing ?: return@pointerInput
            detectTapGestures { tap ->
                val nx = (tap.x / size.width).coerceIn(0f, 1f)
                val ny = (tap.y / size.height).coerceIn(0f, 1f)
                save("$target:${frame.timeMs}", "$nx,$ny")
                sampleColorAt(bitmap, nx, ny)?.let { sampled ->
                    if (target == "A") {
                        sampledColorA = sampled
                        save("colorA", sampled.toString())
                    } else {
                        sampledColorB = sampled
                        save("colorB", sampled.toString())
                    }
                }
                editing = null
            }
        }) {
            listOf(firstMark to firstMarker, secondMark to secondMarker).forEach { (m, color) ->
                m.point?.let { point ->
                    val center = Offset(point.x * size.width, point.y * size.height)
                    drawCircle(Color.Black, 8.dp.toPx(), center, style = Stroke(4.dp.toPx()))
                    drawCircle(
                        color,
                        8.dp.toPx(),
                        center,
                        style = Stroke(
                            2.dp.toPx(),
                            pathEffect = if (m.estimated) PathEffect.dashPathEffect(floatArrayOf(4f, 4f)) else null
                        )
                    )
                }
            }
        }
    }

    fun describe(m: Mark) = m.label + (m.point?.let { " · x ${(it.x * 100).roundToInt()}%, y ${(it.y * 100).roundToInt()}%" } ?: "")
    listOf(
        Triple(true, firstMark, sampledColorA ?: frame.firstColor),
        Triple(false, secondMark, sampledColorB ?: frame.secondColor)
    ).forEach { (isFirst, m, rgb) ->
        val hp = if (isFirst) frame.firstHpRatio else frame.secondHpRatio
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${label(isFirst)}: ${describe(m)}", color = if (isFirst) firstMarker else secondMarker, fontSize = 13.sp)
            if (rgb != null) {
                Box(Modifier.size(14.dp).background(Color(rgb or 0xFF000000.toInt())))
            }
            if (hp != null) {
                Text("HP ~${(hp * 100).roundToInt()}%", color = Color(0xFF9EE6A0), fontSize = 12.sp)
            }
        }
    }

    if (sampledColorA != null && sampledColorB != null) {
        OutlinedButton(onClick = {
            val cA = sampledColorA ?: return@OutlinedButton
            val cB = sampledColorB ?: return@OutlinedButton
            frames = retrackLoadedFrames(frames, intervalMs, cA, cB)
        }) {
            Text("보정한 두 색으로 전체 프레임 재추적")
        }
    }

    if (role == null) Text("역할 미확인 · 두 캐릭터가 보이는 프레임에서 내 캐릭터를 지정할 수 있어요.", fontSize = 12.sp, color = Color(0xFFB8C2D2))
    if ((firstMark.point != null && secondMark.point != null) || role != null) {
        val roles = if (firstMark.point != null && secondMark.point != null) listOf("미확인", "후보 A", "후보 B") else listOf("미확인")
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
            Text("프레임에서 ${label(target == "A")} 몸통/머리 위치를 직접 눌러 주세요. 색도 함께 읽어요.", color = Color(0xFF9CBFFF), fontSize = 12.sp)
            Row {
                TextButton(onClick = { save("$target:${frame.timeMs}", "missing"); editing = null }) { Text("보이지 않음") }
                TextButton(onClick = { save("$target:${frame.timeMs}", null); editing = null }) { Text("자동으로 복원") }
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReviewChoice("장면", scene(frame), listOf("미분류", "메뉴·로딩", "경기")) {
            editing = null
            save("scene:${frame.timeMs}", it.takeUnless { it == "미분류" })
        }
        if (index > 0) TextButton(onClick = { restartFrom(frame.timeMs) }) { Text("이 프레임부터 다시 탐지") }
    }

    var confirming by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { confirming = true }) { Text("여기부터 경기로 지정") }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("경기 시작: $sec") },
            text = { Text("아직 분류하지 않은 앞 장면은 메뉴·로딩으로, 이 장면부터는 경기로 표시해요. 이미 분류한 장면은 유지해요.") },
            confirmButton = {
                TextButton(onClick = {
                    frames.forEach { f ->
                        if (scene(f) == "미분류") save("scene:${f.timeMs}", if (f.timeMs < frame.timeMs) "메뉴·로딩" else "경기")
                    }
                    confirming = false
                }) { Text("구간 지정") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("취소") } }
        )
    }

    Text("경기 이동 궤적", style = MaterialTheme.typography.titleMedium)
    Text("실선: 스틱맨 탐지·보정 · 점선: 앞뒤 추정 · 간격이 크면 연결하지 않아요.", fontSize = 12.sp, color = Color(0xFFB8C2D2))
    val tracks = frames.indices.map { i ->
        if (scene(frames[i]) == "경기") listOf(mark(i, true), mark(i, false)) else listOf(Mark(null, ""), Mark(null, ""))
    }
    Canvas(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height).background(Color(0xFF10131A))) {
        tracks.zipWithNext().forEachIndexed { i, (from, to) ->
            if (frames[i + 1].timeMs - frames[i].timeMs == intervalMs) {
                from.zip(to).forEachIndexed { channel, (a, b) ->
                    val p = a.point; val q = b.point
                    if (p != null && q != null && hypot(q.x - p.x, q.y - p.y) <= 0.38f) {
                        drawLine(
                            if (channel == 0) firstMarker else secondMarker,
                            Offset(p.x * size.width, p.y * size.height),
                            Offset(q.x * size.width, q.y * size.height),
                            2.dp.toPx(),
                            pathEffect = if (a.estimated || b.estimated) PathEffect.dashPathEffect(floatArrayOf(5f, 5f)) else null
                        )
                    }
                }
            }
        }
    }

    if (scene(frame) == "경기") {
        val myWeaponId = edits["myWeapon"]?.toIntOrNull()
        val enemyWeaponId = edits["enemyWeapon"]?.toIntOrNull()
        val meIsFirst = role != "B"
        val myPoint = if (meIsFirst) firstMark.point else secondMark.point
        val enemyPoint = if (meIsFirst) secondMark.point else firstMark.point
        val myBodyColor = if (meIsFirst) (sampledColorA ?: frame.firstColor) else (sampledColorB ?: frame.secondColor)
        val enemyBodyColor = if (meIsFirst) (sampledColorB ?: frame.secondColor) else (sampledColorA ?: frame.firstColor)

        val sightings=remember(bitmap,myPoint,myBodyColor,enemyPoint,enemyBodyColor){WeaponRecognizer.inspect(context,bitmap,
            myPoint?.let {Actor(it,myBodyColor)},enemyPoint?.let {Actor(it,enemyBodyColor)})}
        val autoMyWeapon=sightings.firstOrNull {it.grip==Grip.FIRST}?.match
        val autoEnemyWeapon=sightings.firstOrNull {it.grip==Grip.SECOND}?.match

        val myWeapon = weapons.find { it.id == myWeaponId } ?: autoMyWeapon?.weapon
        val enemyWeapon = weapons.find { it.id == enemyWeaponId } ?: autoEnemyWeapon?.weapon

        Text("무기 자동 추정 · AI 전술 판단", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        val loose=sightings.filter {it.grip==Grip.SHARED || it.grip==Grip.LOOSE}
        if(loose.isNotEmpty())Text("소유자 미확인: "+loose.joinToString(" · ") {it.match.weapon.nameKo+if(it.grip==Grip.LOOSE) " (손 밖)" else " (손이 겹침)"},fontSize=12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(
                Triple("내 추정 무기", autoMyWeapon, myWeapon),
                Triple("상대 추정 무기", autoEnemyWeapon, enemyWeapon)
            ).forEach { (title, match, effective) ->
                val icon = effective?.let { remember(it.id) { WeaponRecognizer.loadIcon(context, it.id) } }
                Card(Modifier.weight(1f), colors = CardDefaults.cardColors(containerColor = Color(0xFF1F2633))) {
                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (icon != null) Image(icon.asImageBitmap(), effective.nameKo, Modifier.size(28.dp))
                        Column {
                            Text(title, fontSize = 10.sp, color = Color(0xFF9CBFFF))
                            Text(
                                when {
                                    effective != null && (if(title=="내 추정 무기")myWeaponId else enemyWeaponId)!=null -> "${effective.nameKo} (수동)"
                                    match != null -> match.weapon.nameKo
                                    else -> "미확인"
                                },
                                fontSize = 12.sp,
                                color = Color.White,
                                fontWeight = FontWeight.Medium
                            )
                            if (match != null && match.shapeClass.isNotEmpty()) {
                                val topText = match.topCandidates.drop(1).joinToString(", ") { it.first.nameKo }
                                Text(
                                    if (topText.isNotEmpty()) "${match.shapeClass} · 후보: $topText" else match.shapeClass,
                                    fontSize = 10.sp,
                                    color = Color(0xFFA0AEC0)
                                )
                            }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WeaponChoice("내 무기", myWeapon?.nameKo ?: "자동/미지정", weapons) { save("myWeapon", it?.id?.toString()) }
            WeaponChoice("상대 무기", enemyWeapon?.nameKo ?: "자동/미지정", weapons) { save("enemyWeapon", it?.id?.toString()) }
        }
        val prevFrame = frames.getOrNull(index - 1)
        var myVx = 0f; var myVy = 0f; var enemyVx = 0f; var enemyVy = 0f
        if (prevFrame != null && scene(prevFrame) == "경기" && frame.timeMs - prevFrame.timeMs == intervalMs) {
            val dtSec = intervalMs / 1000f
            val prevMe = mark(index - 1, meIsFirst).point
            val prevEn = mark(index - 1, !meIsFirst).point
            if (prevMe != null && myPoint != null) {
                myVx = (myPoint.x - prevMe.x) / dtSec
                myVy = (myPoint.y - prevMe.y) / dtSec
            }
            if (prevEn != null && enemyPoint != null) {
                enemyVx = (enemyPoint.x - prevEn.x) / dtSec
                enemyVy = (enemyPoint.y - prevEn.y) / dtSec
            }
        }

        val decision = AiDecisionEngine.decide(
            CombatSnapshot(
                myPos = myPoint,
                enemyPos = enemyPoint,
                myVelocityX = myVx,
                myVelocityY = myVy,
                enemyVelocityX = enemyVx,
                enemyVelocityY = enemyVy,
                myHpRatio = if (meIsFirst) frame.firstHpRatio else frame.secondHpRatio,
                enemyHpRatio = if (meIsFirst) frame.secondHpRatio else frame.firstHpRatio,
                myWeapon = myWeapon,
                enemyWeapon = enemyWeapon
            )
        )
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF232B3A))) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("이동: ${decision.moveLabel} · 점프: ${decision.jumpLabel}", color = Color(0xFF9CBFFF), fontWeight = FontWeight.Bold)
                Text("공격/스킬: ${decision.attackLabel}", color = Color.White, fontSize = 13.sp)
                Text(decision.reason, color = Color(0xFFB8C2D2), fontSize = 12.sp)
            }
        }

        Text("경기 관찰 기록", style = MaterialTheme.typography.titleMedium)
        val eventKey = "event:${frame.timeMs}"
        ReviewChoice("관찰", edits[eventKey] ?: "기록 없음", listOf("기록 없음", "방향 전환", "점프", "공격", "스킬", "게이지 변화", "미확인")) {
            save(eventKey, it.takeUnless { it == "기록 없음" })
        }
        OutlinedTextField(
            value = edits["note:${frame.timeMs}"].orEmpty(),
            onValueChange = { save("note:${frame.timeMs}", it.take(240)) },
            label = { Text("무기 이름·관찰 메모") },
            modifier = Modifier.fillMaxWidth()
        )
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

@Composable
private fun WeaponChoice(label: String, current: String, weapons: List<WeaponEntry>, onChoice: (WeaponEntry?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label: $current") }
        DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            DropdownMenuItem(text = { Text("미지정") }, onClick = { onChoice(null); open = false })
            weapons.forEach { w ->
                DropdownMenuItem(text = { Text("${w.nameKo} (${w.type})") }, onClick = { onChoice(w); open = false })
            }
        }
    }
}
