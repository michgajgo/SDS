package com.supremeduelist.ai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
            Text("실시간 AI 자율 연습실 (V1.0 베타)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("화면 공유로 두 스틱맨과 무기를 실시간 인식하고, 개인 연습 모드에서 내 조이스틱과 공격을 조작해요.", color = Color(0xFFB8C2D2))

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
                LiveWeaponChoice("내 무기", myW?.nameKo ?: (live.myDetectedWeapon ?: "자동 인식"), weapons) {
                    LiveArenaState.setWeapons(it?.id, live.enemyWeaponId)
                }
                LiveWeaponChoice("상대 무기", enW?.nameKo ?: (live.enemyDetectedWeapon ?: "자동 인식"), weapons) {
                    LiveArenaState.setWeapons(live.myWeaponId, it?.id)
                }
            }

            Text("상태: ${live.statusNote}", color = Color(0xFF9CBFFF), fontSize = 13.sp)
            if (live.myDetectedWeapon != null || live.enemyDetectedWeapon != null) {
                Text(
                    "실시간 추정 무기 · 내: ${live.myDetectedWeapon ?: "미확인"} / 상대: ${live.enemyDetectedWeapon ?: "미확인"}",
                    color = Color(0xFF9EE6A0),
                    fontSize = 12.sp
                )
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
                OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                    Text("터치 접근성 권한 열기")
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
                "조이스틱 중심: x ${(live.joyCenterX * 100).roundToInt()}%, y ${(live.joyCenterY * 100).roundToInt()}% · 즉시 중지로 언제든 멈춰요.",
                color = Color(0xFF8792A3),
                fontSize = 11.sp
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
