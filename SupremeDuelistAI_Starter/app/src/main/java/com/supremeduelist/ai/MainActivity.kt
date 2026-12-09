package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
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

    var video by remember { mutableStateOf<VideoInfo?>(null) }
    var uriState by remember { mutableStateOf<Uri?>(null) }
    var result by remember { mutableStateOf<AnalysisResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    var fps by remember { mutableIntStateOf(5) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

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

            Text("Motion Lab & Tactical AI", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("스틱맨 윤곽·색상 인식 + 무기 66종 이미지 매칭 + 전술 AI", color = Color(0xFFB8C2D2), fontSize = 13.sp)

            LivePracticeSection()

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
                "기기 보호를 위해 민감한 접근성·화면 공유 권한 없이 녹화 영상 분석과 전술 AI 판단만 우선 포함했습니다.",
                color = Color(0xFF8792A3),
                fontSize = 11.sp
            )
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
