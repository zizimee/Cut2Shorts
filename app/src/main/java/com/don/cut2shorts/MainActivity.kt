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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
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
import com.don.cut2shorts.engine.TtsHelper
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
    var cuts by remember { mutableStateOf(DefaultPilotData.sampleCuts()) }
    var bgMode by remember { mutableStateOf(BgMode.BLUR) }
    var voiceMode by remember { mutableStateOf(VoiceMode.LOCAL_TTS) }
    var resolution by remember { mutableStateOf(ResolutionMode.FHD_1080) }
    var useTransition by remember { mutableStateOf(true) }
    var isExporting by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf("") }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
    ) { uris ->
        if (uris.isNotEmpty()) {
            cuts = cuts.mapIndexed { idx, item ->
                if (idx < uris.size) item.copy(imageUri = uris[idx], selected = true) else item
            }
        }
    }

    val totalSec = VideoExporter.calcFinalDurationSec(cuts, useTransition)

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
                                currentStep = 2
                            } else {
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
                            text = if (currentStep == 1) "다음: 오디오·출력 설정"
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
                .verticalScroll(rememberScrollState())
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
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (currentStep == 1) {
                OutlinedButton(
                    onClick = {
                        imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, AccentCyan)
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = AccentCyan)
                    Spacer(Modifier.width(8.dp))
                    Text("갤러리에서 웹툰 이미지(최대 6장) 불러오기", color = AccentCyan)
                }
                Spacer(Modifier.height(12.dp))

                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.height(420.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(cuts) { index, item ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = CardSurface,
                            border = BorderStroke(1.dp, if (item.selected) AccentCyan else CardBorder)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(item.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("${item.durationSec}초", color = AccentCyan, fontSize = 12.sp)
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(item.script, color = Color.LightGray, fontSize = 11.sp, maxLines = 2)
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = {
                                        val next = (item.durationSec - 0.5f).coerceAtLeast(1.0f)
                                        cuts = cuts.toMutableList().also { it[index] = item.copy(durationSec = next) }
                                    }) { Text("-0.5s") }
                                    TextButton(onClick = {
                                        val next = (item.durationSec + 0.5f).coerceAtMost(15.0f)
                                        cuts = cuts.toMutableList().also { it[index] = item.copy(durationSec = next) }
                                    }) { Text("+0.5s") }
                                    IconButton(onClick = { ttsHelper.speak(item.script) }) {
                                        Icon(Icons.Default.VolumeUp, contentDescription = "미리듣기", tint = AccentCyan)
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (currentStep == 2) {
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
