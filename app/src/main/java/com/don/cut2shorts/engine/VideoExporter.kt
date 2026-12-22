package com.don.cut2shorts.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.don.cut2shorts.model.BgMode
import com.don.cut2shorts.model.CutItem
import com.don.cut2shorts.model.ResolutionMode
import com.don.cut2shorts.model.VoiceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

data class ExportResult(
    val displayName: String,
    val videoUri: Uri
)

object VideoExporter {

    private const val XFADE_SEC = 0.5f

    fun calcFinalDurationSec(cuts: List<CutItem>, useTransition: Boolean): Float {
        val active = cuts.filter { it.selected }
        if (active.isEmpty()) return 0f
        val sum = active.sumOf { it.durationSec.toDouble() }.toFloat()
        return if (useTransition && active.size > 1) {
            (sum - (active.size - 1) * XFADE_SEC).coerceAtLeast(1f)
        } else {
            sum
        }
    }

    private fun readAudioDurationSec(file: File): Float {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            ms / 1000f
        } catch (_: Throwable) {
            0f
        } finally {
            runCatching { mmr.release() }
        }
    }

    suspend fun exportToGallery(
        context: Context,
        cuts: List<CutItem>,
        bgMode: BgMode,
        resolution: ResolutionMode,
        useTransition: Boolean,
        voiceMode: VoiceMode = VoiceMode.LOCAL_TTS,
        ttsHelper: TtsHelper? = null,
        bgmUri: Uri? = null,
        bgmVolume: Float = 0.25f,
        onProgress: (Float, String) -> Unit = { _, _ -> },
        onLog: (String) -> Unit
    ): Result<ExportResult> = withContext(Dispatchers.IO) {
        val workDir = File(context.cacheDir, "render_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val active = cuts.filter { it.selected && it.imageUri != null }
            if (active.isEmpty()) {
                workDir.deleteRecursively()
                return@withContext Result.failure(IllegalArgumentException("선택된 이미지 컷이 없습니다."))
            }

            // 1) TTS WAV 생성 및 컷 길이 자동 동기화 (TTS가 컷보다 길면 자동 연장)
            val effectiveDurations = active.map { it.durationSec }.toMutableList()
            val ttsFiles = arrayOfNulls<File>(active.size)

            if (voiceMode == VoiceMode.LOCAL_TTS && ttsHelper != null) {
                onLog("대사(TTS) 음성 파일 생성 및 길이 분석 중...")
                active.forEachIndexed { idx, cut ->
                    if (cut.script.isNotBlank()) {
                        val wavFile = File(workDir, "tts_$idx.wav")
                        val ok = ttsHelper.synthesizeToFile(cut.script, wavFile)
                        if (ok && wavFile.exists() && wavFile.length() > 0L) {
                            ttsFiles[idx] = wavFile
                            val audioSec = readAudioDurationSec(wavFile)
                            if (audioSec + 0.35f > effectiveDurations[idx]) {
                                effectiveDurations[idx] = audioSec + 0.35f
                            }
                        }
                    }
                }
            }

            // 2) 이미지 및 자막 PNG 준비
            val w = resolution.width
            val h = resolution.height
            val inputFiles = active.mapIndexed { idx, cut ->
                val out = File(workDir, "cut_$idx.jpg")
                context.contentResolver.openInputStream(cut.imageUri!!)?.use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
                val subText = cut.subtitle.ifBlank { cut.script }.trim()
                val subFile = if (subText.isNotBlank()) {
                    val f = File(workDir, "sub_$idx.png")
                    if (SubtitleRenderer.renderSubtitlePng(subText, w, h, f)) f else null
                } else null
                Triple(out, effectiveDurations[idx], subFile)
            }

            val args = mutableListOf<String>()
            val filterParts = mutableListOf<String>()
            var nextInputIdx = 0

            // 비디오 입력 추가
            val cutVideoTags = mutableListOf<String>()
            inputFiles.forEachIndexed { idx, (file, dur, subFile) ->
                val paddedDur = if (useTransition && idx < inputFiles.lastIndex) dur + XFADE_SEC else dur
                val paddedDurStr = String.format(Locale.US, "%.2f", paddedDur)
                val imgIdx = nextInputIdx++
                args.addAll(listOf("-loop", "1", "-t", paddedDurStr, "-i", file.absolutePath))

                val baseTag = "[bv$idx]"
                val scaleFilter = when (bgMode) {
                    BgMode.BLUR ->
                        "[$imgIdx:v]split=2[bg$idx][fg$idx];" +
                        "[bg$idx]scale=$w:$h:force_original_aspect_ratio=increase,crop=$w:$h,boxblur=20:10[b$idx];" +
                        "[fg$idx]scale=$w:$h:force_original_aspect_ratio=decrease[f$idx];" +
                        "[b$idx][f$idx]overlay=(W-w)/2:(H-h)/2,setsar=1,format=yuv420p$baseTag"
                    BgMode.SOLID ->
                        "[$imgIdx:v]scale=$w:$h:force_original_aspect_ratio=decrease," +
                        "pad=$w:$h:(ow-iw)/2:(oh-ih)/2:#080D1A,setsar=1,format=yuv420p$baseTag"
                    BgMode.CROP ->
                        "[$imgIdx:v]scale=$w:$h:force_original_aspect_ratio=increase," +
                        "crop=$w:$h,setsar=1,format=yuv420p$baseTag"
                }
                filterParts.add(scaleFilter)

                if (subFile != null) {
                    val subIdx = nextInputIdx++
                    args.addAll(listOf("-loop", "1", "-t", paddedDurStr, "-i", subFile.absolutePath))
                    val outTag = "[v$idx]"
                    filterParts.add("${baseTag}[$subIdx:v]overlay=0:0:shortest=1$outTag")
                    cutVideoTags.add(outTag)
                } else {
                    cutVideoTags.add(baseTag)
                }
            }

            // 컷 전환(xfade) 또는 이어붙이기(concat)
            val lastStream = if (cutVideoTags.size == 1) {
                cutVideoTags[0]
            } else if (useTransition) {
                var prev = cutVideoTags[0]
                var offset = effectiveDurations[0] - XFADE_SEC
                for (i in 1 until cutVideoTags.size) {
                    val outTag = "[xf$i]"
                    val offsetStr = String.format(Locale.US, "%.2f", offset.coerceAtLeast(0f))
                    filterParts.add("${prev}${cutVideoTags[i]}xfade=transition=fade:duration=$XFADE_SEC:offset=$offsetStr$outTag")
                    prev = outTag
                    offset += effectiveDurations[i] - XFADE_SEC
                }
                prev
            } else {
                val concatInputs = cutVideoTags.joinToString("")
                filterParts.add("${concatInputs}concat=n=${cutVideoTags.size}:v=1:a=0[vout]")
                "[vout]"
            }

            // 3) 오디오 입력 (TTS WAV + BGM) 및 믹싱
            val ttsAudioItems = mutableListOf<Pair<File, Long>>()
            var curStartMs = 0L
            effectiveDurations.forEachIndexed { idx, dur ->
                val wav = ttsFiles[idx]
                if (wav != null) {
                    ttsAudioItems.add(wav to curStartMs)
                }
                val stepSec = if (useTransition && idx < effectiveDurations.lastIndex) {
                    (dur - XFADE_SEC).coerceAtLeast(0.5f)
                } else {
                    dur
                }
                curStartMs += (stepSec * 1000f).toLong()
            }

            val bgmFile = if (bgmUri != null) {
                try {
                    val out = File(workDir, "bgm_input.mp3")
                    context.contentResolver.openInputStream(bgmUri)?.use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (out.exists() && out.length() > 0L) out else null
                } catch (_: Throwable) {
                    null
                }
            } else null

            val audioStreamTags = mutableListOf<String>()
            val audioFilterParts = mutableListOf<String>()

            ttsAudioItems.forEachIndexed { i, (wav, delayMs) ->
                val idx = nextInputIdx++
                args.addAll(listOf("-i", wav.absolutePath))
                val tag = "[tts$i]"
                audioFilterParts.add("[$idx:a]adelay=${delayMs}|${delayMs},volume=1.5$tag")
                audioStreamTags.add(tag)
            }

            if (bgmFile != null) {
                val idx = nextInputIdx++
                args.addAll(listOf("-stream_loop", "-1", "-i", bgmFile.absolutePath))
                val tag = "[bgm]"
                val volStr = String.format(Locale.US, "%.2f", bgmVolume.coerceIn(0f, 1f))
                audioFilterParts.add("[$idx:a]volume=$volStr$tag")
                audioStreamTags.add(tag)
            }

            val filterComplex = filterParts.joinToString(";")
            val finalFilterComplex = if (audioFilterParts.isNotEmpty()) {
                val mixTag = "[aout]"
                val mixInputs = audioStreamTags.joinToString("")
                val mixFilter = if (audioStreamTags.size == 1) {
                    "${audioFilterParts[0].substringBeforeLast("[")}$mixTag"
                } else {
                    "${audioFilterParts.joinToString(";")};${mixInputs}amix=inputs=${audioStreamTags.size}:duration=longest:normalize=0$mixTag"
                }
                "$filterComplex;$mixFilter"
            } else {
                filterComplex
            }

            val outFile = File(workDir, "cut2shorts_${System.currentTimeMillis()}.mp4")
            args.addAll(listOf("-filter_complex", finalFilterComplex, "-map", lastStream))
            if (audioFilterParts.isNotEmpty()) {
                args.addAll(
                    listOf(
                        "-map", "[aout]",
                        "-c:a", "aac",
                        "-b:a", "128k",
                        "-shortest"
                    )
                )
            }
            args.addAll(
                listOf(
                    "-c:v", "libx264",
                    "-pix_fmt", "yuv420p",
                    "-r", "30",
                    "-movflags", "+faststart",
                    "-y",
                    outFile.absolutePath
                )
            )

            val totalSum = effectiveDurations.sum()
            val totalFinalSec = if (useTransition && effectiveDurations.size > 1) {
                (totalSum - (effectiveDurations.size - 1) * XFADE_SEC).coerceAtLeast(1f)
            } else {
                totalSum.coerceAtLeast(1f)
            }
            val totalDurationMs = (totalFinalSec * 1000f).toLong().coerceAtLeast(1000L)
            val startTimeMs = System.currentTimeMillis()
            onLog("FFmpeg 로컬 인코딩 시작 (자막·오디오 포함, 예상 시간 계산 중...)")
            onProgress(0f, "인코딩 준비 중...")

            val session = suspendCancellableCoroutine { cont ->
                val runningSession = FFmpegKit.executeWithArgumentsAsync(
                    args.toTypedArray(),
                    { completedSession ->
                        if (cont.isActive) cont.resume(completedSession)
                    },
                    { },
                    { stats ->
                        val processedMs = stats.time.toLong().coerceAtLeast(0L)
                        if (processedMs > 0L) {
                            val progress = (processedMs.toFloat() / totalDurationMs).coerceIn(0f, 0.99f)
                            val elapsedMs = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)
                            val totalEstimatedMs = (elapsedMs / progress).toLong()
                            val remainSec = ((totalEstimatedMs - elapsedMs) / 1000L).coerceAtLeast(0L)

                            val etaText = if (remainSec >= 60) {
                                "약 ${remainSec / 60}분 ${remainSec % 60}초 남음"
                            } else {
                                "약 ${remainSec}초 남음"
                            }
                            val pct = (progress * 100).toInt()
                            onProgress(progress, "인코딩 중... $pct% ($etaText)")
                            onLog("인코딩 진행률: $pct% · $etaText")
                        }
                    }
                )
                cont.invokeOnCancellation {
                    FFmpegKit.cancel(runningSession.sessionId)
                }
            }

            if (ReturnCode.isCancel(session.returnCode)) {
                workDir.deleteRecursively()
                return@withContext Result.failure(CancellationException("인코딩이 취소되었습니다."))
            }
            if (!ReturnCode.isSuccess(session.returnCode)) {
                workDir.deleteRecursively()
                return@withContext Result.failure(RuntimeException("인코딩 실패: ${session.failStackTrace}"))
            }

            onProgress(1f, "갤러리에 저장 중...")
            val displayName = "Cut2Shorts_${System.currentTimeMillis()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Cut2Shorts")
                }
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: run {
                    workDir.deleteRecursively()
                    return@withContext Result.failure(RuntimeException("갤러리(MediaStore)에 파일을 생성하지 못했습니다."))
                }

            context.contentResolver.openOutputStream(uri)?.use { out ->
                outFile.inputStream().use { inp -> inp.copyTo(out) }
            }
            workDir.deleteRecursively()
            onLog("갤러리 저장 완료: Movies/Cut2Shorts/$displayName")
            Result.success(ExportResult(displayName, uri))
        } catch (ce: CancellationException) {
            workDir.deleteRecursively()
            onLog("인코딩이 취소되었습니다.")
            throw ce
        } catch (t: Throwable) {
            workDir.deleteRecursively()
            onLog("오류: ${t.javaClass.simpleName} - ${t.message}")
            Result.failure(t)
        }
    }
}
