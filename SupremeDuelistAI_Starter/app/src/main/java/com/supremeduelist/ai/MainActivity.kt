package com.supremeduelist.ai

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appContextResolver = contentResolver
        setContent { MotionLabApp() }
    }
}

private data class VideoInfo(
    val name: String,
    val duration: String,
    val resolution: String,
    val preview: android.graphics.Bitmap?
)

@Composable
private fun MotionLabApp() {
    val context = LocalContext.current
    var video by remember { mutableStateOf<VideoInfo?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            loading = true
            error = null
            scope.launch {
                try {
                    video = withContext(Dispatchers.IO) { loadVideoInfo(context.contentResolver, uri) }
                } catch (e: Exception) {
                    error = "영상을 읽지 못했습니다. 다른 영상 파일로 다시 시도해 주세요."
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
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF10131A))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("SUPREME DUELIST AI", color = Color(0xFF9CBFFF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("Motion Lab", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text("V0.1 · 경기 영상 분석 시작", color = Color(0xFFB8C2D2), fontSize = 14.sp)

            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A202B)), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("01  영상 불러오기", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("게임이 끝난 뒤 저장한 영상을 선택하면 파일 정보와 첫 장면을 확인합니다.", color = Color(0xFFB8C2D2))
                    Button(
                        onClick = { picker.launch(arrayOf("video/*")) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !loading
                    ) {
                        Text(if (loading) "영상 확인 중..." else "기기에서 영상 선택")
                    }
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = Color(0xFFFFB4AB)) }
                }
            }

            video?.let { info ->
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A202B)), shape = RoundedCornerShape(22.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("02  선택한 영상", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(info.name, color = Color(0xFF9CBFFF))
                        Text("길이  ${info.duration}     해상도  ${info.resolution}", color = Color(0xFFB8C2D2))
                        info.preview?.let { bitmap ->
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "영상 첫 프레임 미리보기",
                                modifier = Modifier.fillMaxWidth().heightIn(max = 230.dp)
                            )
                        }
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF241F30)), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("03  다음 개발 단계", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("다음 버전에서는 원하는 시점의 프레임 추출, 캐릭터 위치 표시, 이동 궤적과 간단한 통계를 추가할 예정입니다.", color = Color(0xFFD4C9E8))
                }
            }
            Text(
                "분석은 사용자가 선택한 녹화 영상으로 경기 후 진행합니다. 실시간 게임 조작이나 자동 입력 기능은 포함하지 않습니다.",
                color = Color(0xFF8792A3),
                fontSize = 11.sp
            )
        }
    }
}

private fun loadVideoInfo(resolver: android.content.ContentResolver, uri: Uri): VideoInfo {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(resolver, uri)
        val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: "선택한 영상"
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
