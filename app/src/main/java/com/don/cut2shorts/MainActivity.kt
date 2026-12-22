package com.don.cut2shorts

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.don.cut2shorts.engine.MediaValidator
import com.don.cut2shorts.engine.ProjectStorage
import com.don.cut2shorts.engine.TtsHelper
import com.don.cut2shorts.engine.ValidationResult
import com.don.cut2shorts.engine.VideoExporter
import com.don.cut2shorts.model.*
import com.don.cut2shorts.monetization.MonetizationManager
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val BgDeep = Color(0xFF080D1A)
private val CardSurface = Color(0xFF11192E)
private val CardBorder = Color(0xFF263554)
private val AccentCyan = Color(0xFF38BDF8)

private fun getDisplayName(context: android.content.Context, uri: Uri): String {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: uri.lastPathSegment ?: "선택된 음악"
    } catch (_: Throwable) {
        "선택된 음악"
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var monetization: MonetizationManager
    private lateinit var ttsHelper: TtsHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = Log.getStackTraceString(throwable)
                openFileOutput("crash_log.txt", MODE_PRIVATE).use {
                    it.write(trace.toByteArray())
                }
            } catch (_: Throwable) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }

        val crashFile = File(filesDir, "crash_log.txt")
        if (crashFile.exists()) {
            val savedLog = crashFile.readText()
            crashFile.delete()
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("crash_log", savedLog))
            Toast.makeText(this, "직전 오류 로그가 클립보드에 복사되었습니다.", Toast.LENGTH_LONG).show()
            AlertDialog.Builder(this)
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
    var bgmUri by remember { mutableStateOf<Uri?>(null) }
    var bgmVolume by remember { mutableFloatStateOf(0.25f) }

    var isExporting by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf("") }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exportedVideoUri by remember { mutableStateOf<Uri?>(null) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var previewCutId by remember { mutableStateOf<Int?>(null) }
    var replaceTargetCutId by remember { mutableStateOf<Int?>(null) }

    val singleImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val targetId = replaceTargetCutId
        replaceTargetCutId = null
        if (uri != null && targetId != null) {
            when (val check = MediaValidator.validateImage(context, uri)) {
                is ValidationResult.Ok -> {
                    cuts = cuts.map { cut ->
                        if (cut.id == targetId) cut.copy(imageUri = uri) else cut
                    }
                    Toast.makeText(context, "이미지가 변경되었습니다.", Toast.LENGTH_SHORT).show()
                }
                is ValidationResult.Error -> {
                    Toast.makeText(context, "변경 실패: ${check.reason}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // 인코딩 중 화면 꺼짐 방지
    DisposableEffect(isExporting) {
        if (isExporting) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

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
                                selected = true,
                                subtitle = ""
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

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Throwable) {}
            bgmUri = uri
            Toast.makeText(context, "배경음악이 선택되었습니다.", Toast.LENGTH_SHORT).show()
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
                                ProjectStorage.save(
                                    context = context,
                                    cuts = cuts,
                                    bgMode = bgMode,
                                    voiceMode = voiceMode,
                                    resolution = resolution,
                                    useTransition = useTransition,
                                    bgmUri = bgmUri,
                                    bgmVolume = bgmVolume
                                )
                                isExporting = true
                                exportProgress = 0f
                                exportedVideoUri = null
                                currentStep = 3
                                exportJob = scope.launch {
                                    try {
                                        val result = VideoExporter.exportToGallery(
                                            context = context,
                                            cuts = cuts,
                                            bgMode = bgMode,
                                            resolution = resolution,
                                            useTransition = useTransition,
                                            voiceMode = voiceMode,
                                            ttsHelper = ttsHelper,
                                            bgmUri = bgmUri,
                                            bgmVolume = bgmVolume,
                                            onProgress = { progress, message ->
                                                exportProgress = progress
                                                exportStatus = message
                                            },
                                            onLog = { exportStatus = it }
                                        )
                                        result.onSuccess { res ->
                                            exportedVideoUri = res.videoUri
                                            exportStatus = "저장 완료: ${res.displayName}"
                                            monetization.showInterstitialIfEligible(activity)
                                        }.onFailure {
                                            exportStatus = it.message ?: "오류가 발생했습니다."
                                            Toast.makeText(context, exportStatus, Toast.LENGTH_LONG).show()
                                        }
                                    } catch (_: CancellationException) {
                                        exportStatus = "인코딩이 취소되었습니다."
                                        exportProgress = 0f
                                    } finally {
                                        isExporting = false
                                        exportJob = null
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.mipmap.ic_launcher),
                        contentDescription = "컷투쇼츠 아이콘",
                        modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp))
                    )
                    Column {
                        Text("컷투쇼츠", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("Cut2Shorts", color = Color.LightGray, fontSize = 11.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(
                            Icons.Default.HelpOutline,
                            contentDescription = "입력방법 도움말",
                            tint = AccentCyan
                        )
                    }
                    AssistChip(
                        onClick = {
                            if (BuildConfig.DEBUG) {
                                monetization.toggleDebugPro()
                                val nextState = !isPro
                                Toast.makeText(
                                    context,
                                    if (nextState) "[DEBUG] PRO 활성화됨 (광고 숨김)" else "[DEBUG] PRO 비활성화됨 (광고 표시)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                monetization.restorePurchases()
                            }
                        },
                        label = {
                            Text(
                                text = when {
                                    BuildConfig.DEBUG && isPro -> "PRO 활성 (테스트)"
                                    BuildConfig.DEBUG && !isPro -> "PRO 비활성 (테스트)"
                                    isPro -> "PRO 활성"
                                    else -> "PRO"
                                },
                                color = if (isPro) AccentCyan else Color.LightGray,
                                fontSize = 11.sp
                            )
                        }
                    )
                }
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
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        modifier = Modifier.weight(1.3f),
                        border = BorderStroke(1.dp, AccentCyan),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("이미지 추가", color = AccentCyan, fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            val saved = ProjectStorage.load(context)
                            if (saved != null && saved.cuts.isNotEmpty()) {
                                cuts = saved.cuts
                                bgMode = saved.bgMode
                                voiceMode = saved.voiceMode
                                resolution = saved.resolution
                                useTransition = saved.useTransition
                                bgmUri = saved.bgmUri
                                bgmVolume = saved.bgmVolume
                                val msg = if (saved.skippedImages > 0) {
                                    "이전 작업을 불러왔습니다. (삭제/만료된 이미지 ${saved.skippedImages}장 제외)"
                                } else {
                                    "이전 작업을 불러왔습니다. (${saved.cuts.size}컷)"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            } else {
                                Toast.makeText(context, "저장된 이전 작업이 없습니다.", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(0.95f),
                        border = BorderStroke(1.dp, CardBorder),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("이전 작업", color = AccentCyan, fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            cuts = DefaultPilotData.sampleCuts()
                            Toast.makeText(context, "예시 6컷을 불러왔습니다.", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1.05f),
                        border = BorderStroke(1.dp, CardBorder),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("예시 6컷", color = Color.LightGray, fontSize = 11.sp)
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
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            CutThumbnail(
                                                uri = item.imageUri,
                                                modifier = Modifier
                                                    .width(60.dp)
                                                    .height(80.dp)
                                                    .clickable { previewCutId = item.id }
                                            )
                                            Text(
                                                text = if (item.imageUri == null) "등록" else "변경",
                                                color = AccentCyan,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier
                                                    .clickable {
                                                        replaceTargetCutId = item.id
                                                        singleImagePicker.launch(
                                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                        )
                                                    }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }

                                        Column(modifier = Modifier.weight(1f)) {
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
                                                    IconButton(
                                                        onClick = {
                                                            if (index > 0) {
                                                                cuts = cuts.toMutableList().also { list ->
                                                                    val tmp = list[index - 1]
                                                                    list[index - 1] = list[index]
                                                                    list[index] = tmp
                                                                }
                                                            }
                                                        },
                                                        enabled = index > 0,
                                                        modifier = Modifier.size(28.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.ArrowUpward,
                                                            contentDescription = "위로 이동",
                                                            tint = if (index > 0) AccentCyan else Color.DarkGray,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = {
                                                            if (index < cuts.lastIndex) {
                                                                cuts = cuts.toMutableList().also { list ->
                                                                    val tmp = list[index + 1]
                                                                    list[index + 1] = list[index]
                                                                    list[index] = tmp
                                                                }
                                                            }
                                                        },
                                                        enabled = index < cuts.lastIndex,
                                                        modifier = Modifier.size(28.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.ArrowDownward,
                                                            contentDescription = "아래로 이동",
                                                            tint = if (index < cuts.lastIndex) AccentCyan else Color.DarkGray,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                    Text("${item.durationSec}초", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                    IconButton(
                                                        onClick = { cuts = cuts.filterNot { it.id == item.id } },
                                                        modifier = Modifier.size(28.dp)
                                                    ) {
                                                        Icon(Icons.Default.Delete, contentDescription = "컷 삭제", tint = Color(0xFFF87171), modifier = Modifier.size(18.dp))
                                                    }
                                                }
                                            }

                                            OutlinedTextField(
                                                value = item.script,
                                                onValueChange = { newText ->
                                                    cuts = cuts.toMutableList().also {
                                                        it[index] = item.copy(script = newText)
                                                    }
                                                },
                                                label = { Text("대사 (TTS 음성용)", fontSize = 11.sp) },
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

                                            OutlinedTextField(
                                                value = item.subtitle,
                                                onValueChange = { newSub ->
                                                    cuts = cuts.toMutableList().also {
                                                        it[index] = item.copy(subtitle = newSub)
                                                    }
                                                },
                                                label = { Text("자막 (화면 표시용 · 비우면 대사 사용)", fontSize = 11.sp) },
                                                modifier = Modifier.fillMaxWidth(),
                                                maxLines = 2,
                                                trailingIcon = {
                                                    if (item.script.isNotBlank() && item.subtitle != item.script) {
                                                        TextButton(
                                                            onClick = {
                                                                cuts = cuts.toMutableList().also {
                                                                    it[index] = item.copy(subtitle = item.script)
                                                                }
                                                            },
                                                            contentPadding = PaddingValues(horizontal = 6.dp)
                                                        ) {
                                                            Text("대사복사", fontSize = 10.sp, color = AccentCyan)
                                                        }
                                                    }
                                                },
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = AccentCyan,
                                                    unfocusedBorderColor = CardBorder,
                                                    focusedTextColor = Color.White,
                                                    unfocusedTextColor = Color.White
                                                )
                                            )
                                        }
                                    }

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
                            Text("배경음악 (BGM · MP3/M4A/WAV)", color = Color.White, fontWeight = FontWeight.Bold)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = { audioPicker.launch(arrayOf("audio/*")) },
                                    border = BorderStroke(1.dp, AccentCyan)
                                ) {
                                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (bgmUri == null) "음악 선택" else "음악 변경", color = AccentCyan, fontSize = 12.sp)
                                }
                                if (bgmUri != null) {
                                    TextButton(onClick = { bgmUri = null }) {
                                        Text("해제", color = Color(0xFFF87171), fontSize = 12.sp)
                                    }
                                    Text(
                                        getDisplayName(context, bgmUri!!),
                                        color = Color.LightGray,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            if (bgmUri != null) {
                                Column {
                                    Text(
                                        "배경음악 볼륨: ${(bgmVolume * 100).toInt()}%",
                                        color = Color.LightGray,
                                        fontSize = 12.sp
                                    )
                                    Slider(
                                        value = bgmVolume,
                                        onValueChange = { bgmVolume = it },
                                        valueRange = 0f..1f,
                                        colors = SliderDefaults.colors(
                                            thumbColor = AccentCyan,
                                            activeTrackColor = AccentCyan
                                        )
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
                            LinearProgressIndicator(
                                progress = { exportProgress },
                                color = AccentCyan,
                                trackColor = CardBorder,
                                modifier = Modifier.fillMaxWidth().height(8.dp)
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "${(exportProgress * 100).toInt()}%",
                                color = AccentCyan,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    exportJob?.cancel()
                                },
                                border = BorderStroke(1.dp, Color(0xFFF87171))
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "취소",
                                    tint = Color(0xFFF87171),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("인코딩 취소", color = Color(0xFFF87171), fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.height(6.dp))
                        } else {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(8.dp))
                        }
                        Text(
                            if (exportStatus.isBlank()) "준비 완료" else exportStatus,
                            color = Color.White,
                            fontSize = 14.sp
                        )

                        if (!isExporting && exportedVideoUri != null) {
                            Spacer(Modifier.height(16.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val playIntent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(exportedVideoUri, "video/mp4")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        runCatching {
                                            context.startActivity(playIntent)
                                        }.onFailure {
                                            Toast.makeText(context, "영상을 재생할 앱을 찾을 수 없습니다.", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, AccentCyan)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "재생", tint = AccentCyan, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("영상 재생", color = AccentCyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }

                                Button(
                                    onClick = {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "video/mp4"
                                            putExtra(Intent.EXTRA_STREAM, exportedVideoUri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(
                                            Intent.createChooser(shareIntent, "쇼츠 영상 공유하기")
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AccentCyan,
                                        contentColor = BgDeep
                                    )
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = "공유", modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("공유하기", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            containerColor = CardSurface,
            title = {
                Text("입력방법 & 샘플 가이드", color = Color.White, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("1. 이미지 등록", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(
                        "• JPG, PNG, WebP 형식 (최대 10장, 20MB 이하)\n• 최소 해상도 200x200px 이상 권장",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )
                    Text("2. 대사(TTS) vs 자막(화면 표시) 구분", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(
                        "• 대사: 자연스럽게 읽히는 구어체로 작성\n• 자막: 한눈에 들어오도록 핵심만 짧게 작성\n• 자막을 비워 두면 대사 내용이 대신 쓰입니다.",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = BgDeep,
                        border = BorderStroke(1.dp, CardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("작성 샘플 (예시)", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text("대사(TTS): \"창구 가서 바로 떼면 사백 원 그냥 나가거든요.\"", color = Color.White, fontSize = 11.sp)
                            Text("자막(화면): \"창구 발급 = 400원\"", color = Color(0xFFFDE047), fontSize = 11.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("대사(TTS): \"파일로 제출할 거면 정부24에서 무료로 발급받으세요!\"", color = Color.White, fontSize = 11.sp)
                            Text("자막(화면): \"정부24 파일 = 0원 (무료)\"", color = Color(0xFFFDE047), fontSize = 11.sp)
                        }
                    }
                    Text("3. 컷 시간 조절 팁", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(
                        "• 훅(첫 컷): 3~4초로 짧고 강하게\n• 본문 컷: 4~5초, 요약/CTA: 4초 내외 권장",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("닫기", color = AccentCyan, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        cuts = DefaultPilotData.sampleCuts()
                        showHelpDialog = false
                        currentStep = 1
                        Toast.makeText(context, "예시 6컷을 불러왔습니다.", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text("예시 6컷 바로 적용", color = Color.LightGray)
                }
            }
        )
    }

    val previewCut = previewCutId?.let { id -> cuts.find { it.id == id } }
    if (previewCut != null) {
        val previewIndex = cuts.indexOfFirst { it.id == previewCut.id }
        val previewBitmap by produceState<Bitmap?>(initialValue = null, key1 = previewCut.imageUri) {
            value = if (previewCut.imageUri == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    try {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        context.contentResolver.openInputStream(previewCut.imageUri)?.use {
                            BitmapFactory.decodeStream(it, null, opts)
                        }
                        val targetPx = 1280
                        var sample = 1
                        while (opts.outWidth / sample > targetPx || opts.outHeight / sample > targetPx) {
                            sample *= 2
                        }
                        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                        context.contentResolver.openInputStream(previewCut.imageUri)?.use {
                            BitmapFactory.decodeStream(it, null, decodeOpts)
                        }
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
        }

        AlertDialog(
            onDismissRequest = { previewCutId = null },
            containerColor = CardSurface,
            title = {
                Text(
                    "${previewIndex + 1}컷 이미지 미리보기",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp, max = 420.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (previewBitmap != null) {
                        Image(
                            bitmap = previewBitmap!!.asImageBitmap(),
                            contentDescription = "확대 이미지",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                        )
                    } else {
                        Text(
                            if (previewCut.imageUri == null) "등록된 이미지가 없습니다.\n아래 버튼으로 이미지를 추가하세요."
                            else "이미지를 불러오는 중...",
                            color = Color.LightGray,
                            fontSize = 13.sp
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        replaceTargetCutId = previewCut.id
                        singleImagePicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentCyan,
                        contentColor = BgDeep
                    )
                ) {
                    Text(if (previewCut.imageUri == null) "이미지 등록" else "이미지 변경", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { previewCutId = null }) {
                    Text("닫기", color = Color.LightGray)
                }
            }
        )
    }
}

@Composable
fun CutThumbnail(
    uri: Uri?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = uri) {
        value = if (uri == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                try {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, opts)
                    }
                    val targetPx = 160
                    var sample = 1
                    while (opts.outWidth / sample > targetPx || opts.outHeight / sample > targetPx) {
                        sample *= 2
                    }
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, decodeOpts)
                    }
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF1E293B),
        border = BorderStroke(1.dp, CardBorder)
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = "컷 썸네일",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    Icons.Default.Image,
                    contentDescription = null,
                    tint = Color.Gray,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
