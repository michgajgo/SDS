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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { MotionLabApp() } }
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
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loading = true; error = null; result = null; uriState = uri
            scope.launch {
                try { video = withContext(Dispatchers.IO) { loadVideoInfo(context, uri) } }
                catch (e: Exception) { error = "영상을 읽지 못했습니다. 다른 파일로 다시 시도해 주세요." }
                finally { loading = false }
            }
        }
    }
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF9CBFFF), background = Color(0xFF10131A), surface = Color(0xFF1A202B))) {
        Column(Modifier.fillMaxSize().background(Color(0xFF10131A)).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("SUPREME DUELIST AI", color = Color(0xFF9CBFFF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { catalogOpen = true }) { Text("무기 도감 열기") }
            if (catalogOpen) WeaponCatalog { catalogOpen = false }
            Text("Motion Lab", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text("V0.3 · 조작 UI 제외 및 위치 연속성 개선", color = Color(0xFFB8C2D2))
            Panel("01  영상 불러오기", "게임이 끝난 뒤 저장한 녹화 영상을 선택하세요.") {
                Button(onClick = { picker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth(), enabled = !loading) { Text("기기에서 영상 선택") }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Color(0xFFFFB4AB)) }
            }
            video?.let { info ->
                Panel("02  선택한 영상", info.name) {
                    Text("길이: " + info.duration + "   해상도: " + info.resolution, color = Color(0xFFB8C2D2))
                    info.preview?.let { Image(it.asImageBitmap(), "영상 첫 프레임", Modifier.fillMaxWidth().heightIn(max = 210.dp)) }
                    Button(onClick = {
                        val selected = uriState ?: return@Button
                        loading = true; error = null
                        scope.launch {
                            try { result = analyzeRecordedVideo(context, selected) }
                            catch (e: Exception) { error = "분석 실패: " + (e.message ?: "알 수 없는 오류") }
                            finally { loading = false }
                        }
                    }, modifier = Modifier.fillMaxWidth(), enabled = !loading) {
                        Text(if (loading) "프레임 분석 중..." else "프레임 추출 및 캐릭터 탐지 시작")
                    }
                }
            }
            result?.let { data ->
                val cyanHits = data.frames.count { it.cyan != null }
                val yellowHits = data.frames.count { it.yellow != null }
                Panel("03  분석 결과", data.frames.size.toString() + "개 프레임 추출 · 약 1초 간격") {
                    Text("청록색 탐지: " + cyanHits + " / " + data.frames.size + "    노란색 탐지: " + yellowHits + " / " + data.frames.size, color = Color.White)
                    Text("V0.3은 오른쪽 아래 가상 조이스틱 영역을 제외하고, 직전 프레임의 위치를 참고해 후보를 선택합니다. 색상 기반 추정이므로 오인식이 남을 수 있습니다.", color = Color(0xFFB8C2D2), fontSize = 12.sp)
                    data.frames.take(12).forEach { frame ->
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text((frame.timeMs / 1000).toString() + "초", color = Color(0xFF9CBFFF), fontWeight = FontWeight.Bold)
                            Image(frame.bitmap.asImageBitmap(), "추출 프레임", Modifier.fillMaxWidth().heightIn(max = 190.dp))
                            Text(
                                "청록: " + (frame.cyan?.let { "x " + (it.x * 100).toInt() + "%, y " + (it.y * 100).toInt() + "%" } ?: "미탐지") +
                                "   노랑: " + (frame.yellow?.let { "x " + (it.x * 100).toInt() + "%, y " + (it.y * 100).toInt() + "%" } ?: "미탐지"),
                                color = Color(0xFFB8C2D2), fontSize = 11.sp
                            )
                        }
                    }
                }
            }
            Panel("04  다음 개발 단계", "다음에는 캐릭터 윤곽과 실제 이동 궤적을 함께 분석하고, 사용자가 탐지 위치를 보정할 수 있는 기능을 추가합니다.") {}
            Text("현재 버전은 녹화 영상의 사후 분석 전용입니다. 자동 입력 기능은 포함하지 않습니다.", color = Color(0xFF8792A3), fontSize = 11.sp)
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
        VideoInfo(name, "%d:%02d".format(seconds / 60, seconds % 60), if (width > 0 && height > 0) width.toString() + "×" + height else "정보 없음", frame)
    } finally { retriever.release() }
}
