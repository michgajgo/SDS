package com.supremeduelist.ai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
internal fun LivePracticeSection() {
    val context = LocalContext.current
    val weapons = remember(context) { WeaponRepository.load(context) }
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

    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A202B)), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("실시간 AI 자율 연습실 (V1.1)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "경기 시작 전 왼쪽·오른쪽 캐릭터 색깔을 읽어 잠그고, 전투 중 위치가 뒤바뀌어도 색깔로 나와 상대를 구분해요.",
                color = Color(0xFFB8C2D2),
                fontSize = 13.sp
            )

            // 1. Pre-match initial side selection (used ONLY to lock initial colors)
            Text("경기 시작 전 내 시작 위치 (색깔 잠금 기준)", color = Color(0xFF9CBFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !live.startSideRight,
                    onClick = { LiveArenaState.setStartSideAndJoy(false, 0.16f, 0.78f) },
                    label = { Text("시작: 왼쪽") }
                )
                FilterChip(
                    selected = live.startSideRight,
                    onClick = { LiveArenaState.setStartSideAndJoy(true, 0.85f, 0.78f) },
                    label = { Text("시작: 오른쪽") }
                )
            }

            // Locked color swatches & instant swap / re-lock
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF232B3A)), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        ColorBadge("내 색", live.myLockedColor)
                        ColorBadge("상대 색", live.enemyLockedColor)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { LiveArenaState.swapLockedColors() },
                            enabled = live.myLockedColor != null && live.enemyLockedColor != null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("내 색 ↔ 상대 색 바꾸기", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { LiveArenaState.resetLockedColors() },
                            enabled = live.running,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("색 다시 잠그기", fontSize = 12.sp)
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val myW = weapons.find { it.id == live.myWeaponId }
                val enW = weapons.find { it.id == live.enemyWeaponId }
                LiveWeaponChoice("내 무기", myW?.nameKo ?: (live.myDetectedWeapon ?: "자동 인식"), weapons) {
                    LiveArenaState.setWeapons(it?.id, live.enemyWeaponId)
                }
                LiveWeaponChoice("상대 무기", enW?.nameKo ?: (live.enemyDetectedWeapon ?: "자동 인식"), weapons) {
                    LiveArenaState.setWeapons(live.myWeaponId, it?.id)
                }
            }

            Text("상태: ${live.statusNote}", color = Color(0xFF9CBFFF), fontSize = 13.sp)
            if (live.myDetectedWeapon != null || live.enemyDetectedWeapon != null) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1F2A24)), shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "내 무기 추정: ${live.myDetectedWeapon ?: "탐색 중"} ${live.myWeaponClass?.let { "[$it]" } ?: ""}",
                            color = Color(0xFF9EE6A0),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        live.myWeaponTop3?.let {
                            Text("후보: $it", color = Color(0xFFB8D9BA), fontSize = 11.sp)
                        }
                        Text(
                            "상대 무기 추정: ${live.enemyDetectedWeapon ?: "탐색 중"} ${live.enemyWeaponClass?.let { "[$it]" } ?: ""}",
                            color = Color(0xFFFFCF86),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        live.enemyWeaponTop3?.let {
                            Text("후보: $it", color = Color(0xFFE6D2B5), fontSize = 11.sp)
                        }
                    }
                }
            }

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
                            context.startService(Intent(context, LiveCaptureService::class.java).apply {
                                action = LiveCaptureService.ACTION_STOP
                            })
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD9534F)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("즉시 중지", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (!touchConnected) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF2B2222)), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("갤럭시 접근성 '액세스가 거부됨' 해결 순서", color = Color(0xFFFFB4AB), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "1. 먼저 [접근성 설정 열기]에서 Supreme Duelist AI를 한 번 눌러 '거부됨' 창을 띄운 뒤 닫으세요.\n" +
                                "2. [앱 정보 열기]로 들어가 화면을 맨 위로 올린 뒤, 오른쪽 위 점 3개(⋮) → '제한된 설정 허용'을 누르세요.\n" +
                                "3. 만약 점 3개(⋮)가 안 보이면 갤럭시 설정 > 보안 및 개인정보 보호 > '보안 위험 자동 차단'이 켜져 있는지 확인해 주세요.",
                            color = Color(0xFFE6C8C5),
                            fontSize = 12.sp
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                    }
                                    context.startActivity(intent)
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("1. 앱 정보 열기", fontSize = 12.sp)
                            }
                            Button(
                                onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("2. 접근성 설정 열기", fontSize = 12.sp)
                            }
                        }
                    }
                }
            } else {
                FilterChip(
                    selected = live.autoTouchEnabled,
                    onClick = { LiveArenaState.setAutoTouch(!live.autoTouchEnabled) },
                    enabled = live.running,
                    label = { Text(if (live.autoTouchEnabled) "AI 조이스틱·공격 ON" else "AI 조이스틱·공격 OFF") }
                )
            }

            Text(
                "조이스틱 중심 보정 (가로 화면 기준): X ${(live.joyCenterX * 100).roundToInt()}% · Y ${(live.joyCenterY * 100).roundToInt()}%",
                color = Color(0xFF9CBFFF),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { LiveArenaState.setJoyCenter(0.15f, 0.76f) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) { Text("왼쪽 하단", fontSize = 11.sp) }
                OutlinedButton(
                    onClick = { LiveArenaState.setJoyCenter(0.85f, 0.76f) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) { Text("오른쪽 하단", fontSize = 11.sp) }
                if (touchConnected) {
                    OutlinedButton(
                        onClick = { TouchBridge.instance?.runCalibrationTest(live.joyCenterX, live.joyCenterY) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("터치 테스트", fontSize = 11.sp) }
                }
            }
            Slider(
                value = live.joyCenterX,
                onValueChange = { LiveArenaState.setJoyCenter(it, live.joyCenterY) },
                valueRange = 0.08f..0.92f
            )
            Slider(
                value = live.joyCenterY,
                onValueChange = { LiveArenaState.setJoyCenter(live.joyCenterX, it) },
                valueRange = 0.45f..0.90f
            )
            Text(
                "연속 홀드 조이스틱 + 점프 자동 제어 · 상단 알림의 [즉시 중지]로 언제든 멈춰요.",
                color = Color(0xFF8792A3),
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun ColorBadge(label: String, rgb: Int?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (rgb != null) Color(0xFF000000 or rgb.toLong()) else Color(0xFF3E4656))
                .border(1.5.dp, Color.White.copy(alpha = 0.7f), CircleShape)
        )
        Column {
            Text(label, color = Color(0xFFB8C2D2), fontSize = 11.sp)
            Text(
                if (rgb != null) String.format("#%06X", rgb and 0xFFFFFF) else "대기 중",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun LiveWeaponChoice(label: String, current: String, weapons: List<WeaponEntry>, onChoice: (WeaponEntry?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label: $current") }
        DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            DropdownMenuItem(text = { Text("자동 인식") }, onClick = { onChoice(null); open = false })
            weapons.forEach { w ->
                DropdownMenuItem(text = { Text("${w.nameKo} (${w.type})") }, onClick = { onChoice(w); open = false })
            }
        }
    }
}
