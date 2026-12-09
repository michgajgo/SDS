package com.supremeduelist.ai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MotionLabApp() }
    }
}

private data class VideoInfo(val name: String, val duration: String, val resolution: String, val preview: Bitmap?)

@Composable
private fun MotionLabApp() {
    var catalogOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val weapons = remember(context) { WeaponRepository.load(context) }

    var video by remember { mutableStateOf<VideoInfo?>(null) }
    var uriState by remember { mutableStateOf<Uri?>(null) }
    var result by remember { mutableStateOf<AnalysisResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    var fps by remember { mutableIntStateOf(5) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val live by LiveArenaState.status.collectAsState()
    val touchConnected by TouchBridge.connected.collectAsState()

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val intent = Intent(context, LiveCaptureService::class.java).apply {
                putExtra(LiveCaptureService.EXTRA_CODE, res.resultCode)
                putExtra(LiveCaptureService.EXTRA_DATA, res.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    fun requestLiveCapture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mgr.createScreenCaptureIntent())
        }
    }

    fun analyze(startMs: Long = 0L, rate: Int = fps) {
        val selected = uriState ?: return
        loading = true; error = null; result = null
        scope.launch {
            try {
                result = analyzeRecordedVideo(context, selected, rate, startMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "분석 실패: " + (e.message ?: "알 수 없는 오류")
            } finally {
                loading = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loading = true; error = null; result = null; uriState = uri
            scope.launch {
                try {
                    video = withContext(Dispatchers.IO) { loadVideoInfo(context, uri) }
                } catch (e: Exception) {
                    error = "영상을 읽지 못했습니다. 다른 파일로 다시 시도해 주세요."
                } finally {
                    loading = false
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF9CBFFF),
            background = Color(0xFF10131A),
            surface = Color(0xFF1A202B)
        )
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF10131A))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("SUPREME DUELIST AI", color = Color(0xFF9CBFFF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { catalogOpen = true }) { Text("무기 도감 66종") }
            }
            if (catalogOpen) WeaponCatalog { catalogOpen = false }

            Text("Motion Lab & Arena AI", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("스틱맨 윤곽·색상 인식 개선 + 전술 AI + 실시간 연습실 베타", color = Color(0xFFB8C2D2), fontSize = 13.sp)

            // Live Arena Panel (V0.9 - V1.0 Foundation)
            Panel("실시간 AI 연습실 (베타)", "개인 연습 환경에서 화면을 실시간으로 읽고, 허용된 경우 조이스틱만 조작해요.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !live.mySideRight,
                        onClick = { LiveArenaState.setSideAndJoy(false, 0.16f, 0.78f) },
                        label = { Text("내 위치: 왼쪽") }
                    )
                    FilterChip(
                        selected = live.mySideRight,
                        onClick = { LiveArenaState.setSideAndJoy(true, 0.85f, 0.78f) },
                        label = { Text("내 위치: 오른쪽") }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val myW = weapons.find { it.id == live.myWeaponId }
                    val enW = weapons.find { it.id == live.enemyWeaponId }
                    LiveWeaponPicker("내 무기", myW?.nameKo ?: "선택", weapons) {
                        LiveArenaState.setWeapons(it?.id, live.enemyWeaponId)
                    }
                    LiveWeaponPicker("상대 무기", enW?.nameKo ?: "선택", weapons) {
                        LiveArenaState.setWeapons(live.myWeaponId, it?.id)
                    }
                }

                Text("상태: ${live.statusNote}", color = Color(0xFF9CBFFF), fontSize = 13.sp)
                live.decision?.let { d ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF232B3A))) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("AI 판단: ${d.moveLabel} · ${d.jumpLabel}", color = Color.White, fontWeight = FontWeight.Bold)
                            Text("공격/스킬: ${d.attackLabel}", color = Color(0xFF9CBFFF), fontSize = 12.sp)
                            Text(d.reason, color = Color(0xFFB8C2D2), fontSize = 12.sp)
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!live.running) {
                        Button(onClick = { requestLiveCapture() }, modifier = Modifier.weight(1f)) {
                            Text("실시간 화면 인식 시작")
                        }
                    } else {
                        Button(
                            onClick = {
                                val stop = Intent(context, LiveCaptureService::class.java).apply {
                                    action = LiveCaptureService.ACTION_STOP
                                }
                                context.startService(stop)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD9534F)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("즉시 중지", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!touchConnected) {
                        OutlinedButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }) {
                            Text("터치 접근성 권한 열기")
                        }
                    } else {
                        FilterChip(
                            selected = live.autoTouchEnabled,
                            onClick = { LiveArenaState.setAutoTouch(!live.autoTouchEnabled) },
                            enabled = live.running,
                            label = {
                                Text(if (live.autoTouchEnabled) "자동 조이스틱 ON" else "자동 조이스틱 OFF (연습용)")
                            }
                        )
                    }
                }
                Text(
                    "조이스틱 중심: x ${(live.joyCenterX * 100).roundToInt()}%, y ${(live.joyCenterY * 100).roundToInt()}% · 화면 공유를 끄거나 즉시 중지를 누르면 바로 멈춰요.",
                    color = Color(0xFF8792A3),
                    fontSize = 11.sp
                )
            }

            Panel("01  녹화 영상 불러오기", "게임이 끝난 뒤 저장한 녹화 영상을 선택하세요.") {
                Button(onClick = { picker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth(), enabled = !loading) {
                    Text("기기에서 영상 선택")
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Color(0xFFFFB4AB)) }
            }

            video?.let { info ->
                Panel("02  선택한 영상", info.name) {
                    Text("길이: ${info.duration}   해상도: ${info.resolution}", color = Color(0xFFB8C2D2))
                    info.preview?.let { Image(it.asImageBitmap(), "영상 첫 프레임", Modifier.fillMaxWidth().heightIn(max = 210.dp)) }
                    Text("초당 분석 프레임 수")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 5, 10).forEach { rate ->
                            FilterChip(fps == rate, { fps = rate }, { Text("${rate}장") }, enabled = !loading)
                        }
                    }
                    Button(onClick = { analyze() }, modifier = Modifier.fillMaxWidth(), enabled = !loading) {
                        Text(if (loading) "스틱맨 인식 중..." else "스틱맨 추적 및 AI 분석 시작")
                    }
                }
            }

            result?.let { data ->
                val selected = uriState
                if (selected != null) key(selected, data) {
                    Panel(
                        "03  프레임 검토 & 전술 분석",
                        "초당 ${1000 / data.intervalMs}장 · 처리 ${"%.1f".format(data.elapsedMs / 1000.0)}초${if (data.truncated) " · 처음 60초만 분석했어요." else ""}"
                    ) {
                        MotionReview(data.frames, selected, data.intervalMs) {
                            analyze(it, (1000 / data.intervalMs).toInt())
                        }
                    }
                }
            }

            Text(
                "온라인 대전 자동 조작이나 메모리 변조는 포함하지 않으며, 개인 연습 및 리플레이 분석용으로 설계되었습니다.",
                color = Color(0xFF8792A3),
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun LiveWeaponPicker(label: String, current: String, weapons: List<WeaponEntry>, onChoice: (WeaponEntry?) -> Unit) {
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

@Composable
private fun Panel(title: String, description: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A202B)), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(description, color = Color(0xFFB8C2D2))
            content()
        }
    }
}

private fun loadVideoInfo(context: Context, uri: Uri): VideoInfo {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "선택한 영상"
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        val seconds = durationMs / 1000
        VideoInfo(name, "%d:%02d".format(seconds / 60, seconds % 60), if (width > 0 && height > 0) "${width}×${height}" else "정보 없음", frame)
    } finally {
        retriever.release()
    }
}
