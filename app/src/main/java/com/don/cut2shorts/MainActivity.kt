package com.don.cut2shorts

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.don.cut2shorts.engine.MediaValidator
import com.don.cut2shorts.engine.TtsHelper
import com.don.cut2shorts.engine.ValidationResult
import com.don.cut2shorts.engine.VideoExporter
import com.don.cut2shorts.model.*
import com.don.cut2shorts.monetization.MonetizationManager
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import kotlinx.coroutines.launch

private val BgDeep = Color(0xFF080D1A)
private val CardSurface = Color(0xFF11192E)
private val CardBorder = Color(0xFF263554)
private val AccentCyan = Color(0xFF38BDF8)

class MainActivity : ComponentActivity() {
    private lateinit var monetization: MonetizationManager
    private lateinit var ttsHelper: TtsHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 크래시 로그를 파일(crash_log.txt)에 자동 저장
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = android.util.Log.getStackTraceString(throwable)
                openFileOutput("crash_log.txt", MODE_PRIVATE).use {
                    it.write(trace.toByteArray())
                }
            } catch (_: Throwable) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }

        // 직전 실행에서 튕긴 로그가 있으면 팝업으로 표시 + 클립보드 복사
        val crashFile = java.io.File(filesDir, "crash_log.txt")
        if (crashFile.exists()) {
            val savedLog = crashFile.readText()
            crashFile.delete()
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("crash_log", savedLog))
            Toast.makeText(this, "직전 오류 로그가 클립보드에 복사되었습니다.", Toast.LENGTH_LONG).show()
            android.app.AlertDialog.Builder(this)
                .setTitle("직전 오류 로그 (복사됨)")
                .setMessage(savedLog.take(1500))
                .setPositiveButton("확인", null)
                .show()
        }

        monetization = MonetizationManager(this).also { it.initialize() }
        ttsHelper = TtsHelper(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = BgDeep,
                    surface = CardSurface,
                    primary = AccentCyan
                )
            ) {
                Cut2ShortsApp(monetization = monetization, ttsHelper = ttsHelper, activity = this)
            }
        }
    }

    override fun onDestroy() {
        ttsHelper.release()
        super.onDestroy()
    }
}

@Composable
fun Cut2ShortsApp(
    monetization: MonetizationManager,
    ttsHelper: TtsHelper,
    activity: ComponentActivity
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val isPro by monetization.isProUser.collectAsState()

    var currentStep by remember { mutableIntStateOf(1) }
    var cuts by remember { mutableStateOf(DefaultPilotData.emptyProject()) }
    var bgMode by remember { mutableStateOf(BgMode.BLUR) }
    var voiceMode by remember { mutableStateOf(VoiceMode.LOCAL_TTS) }
    var resolution by remember { mutableStateOf(ResolutionMode.FHD_1080) }
    var useTransition by remember { mutableStateOf(true) }
    var isExporting by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf("") }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris ->
        if (uris.isNotEmpty()) {
            val validItems = mutableListOf<CutItem>()
            var rejectedCount = 0
            var lastError = ""
            val startId = (cuts.maxOfOrNull { it.id } ?: 0) + 1

            uris.forEachIndexed { idx, uri ->
                when (val check = MediaValidator.validateImage(context, uri)) {
                    is ValidationResult.Ok -> {
                        validItems.add(
                            CutItem(
                                id = startId + idx,
                                title = "${cuts.size + validItems.size + 1}컷",
                                script = "",
                                durationSec = 5.0f,
                                imageUri = uri,
                                selected = true
                            )
                        )
                    }
                    is ValidationResult.Error -> {
                        rejectedCount++
                        lastError = check.reason
                    }
                }
            }

            if (validItems.isNotEmpty()) {
                cuts = cuts + validItems
            }
            if (rejectedCount > 0) {
                Toast.makeText(
                    context,
                    "${rejectedCount}개 파일 제외됨: $lastError",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    val totalSec = VideoExporter.calcFinalDurationSec(cuts, useTransition)
    val hasValidImages = cuts.any { it.selected && it.imageUri != null }

    Scaffold(
        containerColor = BgDeep,
        bottomBar = {
            Column {
                if (!isPro) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        factory = { ctx ->
                            AdView(ctx).apply {
                                setAdSize(AdSize.BANNER)
                                adUnitId = MonetizationManager.BANNER_AD_UNIT
                                loadAd(AdRequest.Builder().build())
                            }
                        }
                    )
                }
                Surface(color = CardSurface, tonalElevation = 8.dp) {
                    Button(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            if (currentStep < 2) {
                                if (cuts.isEmpty()) {
                                    Toast.makeText(context, "먼저 컷(이미지)을 1장 이상 추가해 주세요.", Toast.LENGTH_SHORT).show()
                                } else {
                                    currentStep = 2
                                }
                            } else {
                                if (!hasValidImages) {
                                    Toast.makeText(context, "렌더링할 이미지가 포함된 컷이 없습니다.", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                isExporting = true
                                currentStep = 3
                                scope.launch {
                                    val result = VideoExporter.exportToGallery(
                                        context = context,
                                        cuts = cuts,
                                        bgMode = bgMode,
                                        resolution = resolution,
                                        useTransition = useTransition,
                                        onLog = { exportStatus = it }
                                    )
                                    isExporting = false
                                    result.onSuccess {
                                        exportStatus = "저장 완료: $it"
                                        monetization.showInterstitialIfEligible(activity)
                                    }.onFailure {
                                        exportStatus = it.message ?: "오류가 발생했습니다."
                                        Toast.makeText(context, exportStatus, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = BgDeep),
                        enabled = !isExporting
                    ) {
                        Text(
                            text = if (currentStep == 1) "다음: 오디오·출력 설정 (${cuts.size}컷 · ${"%.1f".format(totalSec)}초)"
                            else "${"%.1f".format(totalSec)}초 MP4 만들기 (H.264)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("컷투쇼츠 Cut2Shorts", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                AssistChip(
                    onClick = { monetization.restorePurchases() },
                    label = { Text(if (isPro) "PRO 활성" else "PRO", color = AccentCyan) }
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("1. 컷/리듬", "2. 오디오·출력", "3. 완성").forEachIndexed { idx, label ->
                    val step = idx + 1
                    val active = currentStep == step
                    Surface(
                        modifier = Modifier.weight(1f).clickable { currentStep = step },
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) AccentCyan.copy(alpha = 0.2f) else CardSurface,
                        border = BorderStroke(1.dp, if (active) AccentCyan else CardBorder)
                    ) {
                        Text(
                            label,
                            color = if (active) AccentCyan else Color.LightGray,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (currentStep == 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        modifier = Modifier.weight(1.4f),
                        border = BorderStroke(1.dp, AccentCyan)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("이미지 추가 (최대 10장)", color = AccentCyan, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            cuts = DefaultPilotData.sampleCuts()
                            Toast.makeText(context, "예시 6컷을 불러왔습니다.", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, CardBorder)
                    ) {
                        Text("예시 6컷 불러오기", color = Color.LightGray, fontSize = 12.sp)
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (cuts.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CardSurface,
                        border = BorderStroke(1.dp, CardBorder),
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(12.dp))
                            Text("아직 등록된 컷이 없습니다.", color = Color.White, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "상단 '이미지 추가'로 원하는 사진(JPG/PNG/WebP)을\n자유롭게 등록해 나만의 쇼츠를 만들어 보세요.",
                                color = Color.LightGray,
                                fontSize = 12.sp
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(cuts, key = { _, item -> item.id }) { index, item ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = CardSurface,
                                border = BorderStroke(1.dp, if (item.selected) AccentCyan else CardBorder)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "${index + 1}컷" + if (item.imageUri == null) " (예시)" else "",
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("${item.durationSec}초", color = AccentCyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            IconButton(
                                                onClick = { cuts = cuts.filterNot { it.id == item.id } },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = "컷 삭제", tint = Color(0xFFF87171), modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(6.dp))

                                    OutlinedTextField(
                                        value = item.script,
                                        onValueChange = { newText ->
                                            cuts = cuts.toMutableList().also {
                                                it[index] = item.copy(script = newText)
                                            }
                                        },
                                        label = { Text("대사 / 자막 입력", fontSize = 11.sp) },
                                        modifier = Modifier.fillMaxWidth(),
                                        maxLines = 2,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = AccentCyan,
                                            unfocusedBorderColor = CardBorder,
                                            focusedTextColor = Color.White,
                                            unfocusedTextColor = Color.White
                                        )
                                    )

                                    Spacer(Modifier.height(6.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            TextButton(onClick = {
                                                val next = (item.durationSec - 0.5f).coerceAtLeast(1.0f)
                                                cuts = cuts.toMutableList().also { it[index] = item.copy(durationSec = next) }
                                            }) { Text("-0.5s") }
                                            TextButton(onClick = {
                                                val next = (item.durationSec + 0.5f).coerceAtMost(15.0f)
                                                cuts = cuts.toMutableList().also { it[index] = item.copy(durationSec = next) }
                                            }) { Text("+0.5s") }
                                        }
                                        IconButton(onClick = { ttsHelper.speak(item.script) }) {
                                            Icon(Icons.Default.VolumeUp, contentDescription = "대사 미리듣기", tint = AccentCyan)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (currentStep == 2) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CardSurface,
                        border = BorderStroke(1.dp, CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("배경 비율 처리", color = Color.White, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                BgMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = bgMode == mode,
                                        onClick = { bgMode = mode },
                                        label = { Text(mode.label, fontSize = 11.sp) }
                                    )
                                }
                            }
                            Text("음성 모드", color = Color.White, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                VoiceMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = voiceMode == mode,
                                        onClick = { voiceMode = mode },
                                        label = { Text(mode.label, fontSize = 11.sp) }
                                    )
                                }
                            }
                            Text("출력 해상도 (H.264 · yuv420p 고정)", color = Color.White, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ResolutionMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = resolution == mode,
                                        onClick = { resolution = mode },
                                        label = { Text(mode.label) }
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("크로스페이드 전환(0.5초) 보정", color = Color.LightGray, fontSize = 13.sp)
                                Switch(checked = useTransition, onCheckedChange = { useTransition = it })
                            }
                        }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CardSurface,
                    border = BorderStroke(1.dp, CardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(color = AccentCyan)
                            Spacer(Modifier.height(12.dp))
                        } else {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(8.dp))
                        }
                        Text(
                            if (exportStatus.isBlank()) "준비 완료" else exportStatus,
                            color = Color.White,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }
    }
}
