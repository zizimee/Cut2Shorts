package com.don.cut2shorts.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.don.cut2shorts.model.BgMode
import com.don.cut2shorts.model.CutItem
import com.don.cut2shorts.model.ResolutionMode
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

    suspend fun exportToGallery(
        context: Context,
        cuts: List<CutItem>,
        bgMode: BgMode,
        resolution: ResolutionMode,
        useTransition: Boolean,
        bgmUri: Uri? = null,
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

            val inputFiles = active.mapIndexed { idx, cut ->
                val out = File(workDir, "cut_$idx.jpg")
                context.contentResolver.openInputStream(cut.imageUri!!)?.use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
                out to cut.durationSec
            }

            val w = resolution.width
            val h = resolution.height
            val args = mutableListOf<String>()
            val filterParts = mutableListOf<String>()

            inputFiles.forEachIndexed { idx, (file, dur) ->
                val paddedDur = if (useTransition && idx < inputFiles.lastIndex) dur + XFADE_SEC else dur
                val paddedDurStr = String.format(Locale.US, "%.2f", paddedDur)
                args.addAll(listOf("-loop", "1", "-t", paddedDurStr, "-i", file.absolutePath))

                val scaleFilter = when (bgMode) {
                    BgMode.BLUR ->
                        "[$idx:v]split=2[bg$idx][fg$idx];" +
                        "[bg$idx]scale=$w:$h:force_original_aspect_ratio=increase,crop=$w:$h,boxblur=20:10[b$idx];" +
                        "[fg$idx]scale=$w:$h:force_original_aspect_ratio=decrease[f$idx];" +
                        "[b$idx][f$idx]overlay=(W-w)/2:(H-h)/2,setsar=1,format=yuv420p[v$idx]"
                    BgMode.SOLID ->
                        "[$idx:v]scale=$w:$h:force_original_aspect_ratio=decrease," +
                        "pad=$w:$h:(ow-iw)/2:(oh-ih)/2:#080D1A,setsar=1,format=yuv420p[v$idx]"
                    BgMode.CROP ->
                        "[$idx:v]scale=$w:$h:force_original_aspect_ratio=increase," +
                        "crop=$w:$h,setsar=1,format=yuv420p[v$idx]"
                }
                filterParts.add(scaleFilter)
            }

            val lastStream = if (inputFiles.size == 1) {
                "[v0]"
            } else if (useTransition) {
                var prev = "[v0]"
                var offset = inputFiles[0].second - XFADE_SEC
                for (i in 1 until inputFiles.size) {
                    val outTag = "[xf$i]"
                    val offsetStr = String.format(Locale.US, "%.2f", offset)
                    filterParts.add("${prev}[v$i]xfade=transition=fade:duration=$XFADE_SEC:offset=$offsetStr$outTag")
                    prev = outTag
                    offset += inputFiles[i].second - XFADE_SEC
                }
                prev
            } else {
                val concatInputs = (inputFiles.indices).joinToString("") { "[v$it]" }
                filterParts.add("${concatInputs}concat=n=${inputFiles.size}:v=1:a=0[vout]")
                "[vout]"
            }

            val outFile = File(workDir, "cut2shorts_${System.currentTimeMillis()}.mp4")
            val filterComplex = filterParts.joinToString(";")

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

            val bgmInputIdx = inputFiles.size
            if (bgmFile != null) {
                args.addAll(listOf("-stream_loop", "-1", "-i", bgmFile.absolutePath))
            }

            args.addAll(listOf("-filter_complex", filterComplex, "-map", lastStream))
            if (bgmFile != null) {
                args.addAll(
                    listOf(
                        "-map", "$bgmInputIdx:a:0",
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

            val totalDurationMs = (calcFinalDurationSec(active, useTransition) * 1000f).toLong().coerceAtLeast(1000L)
            val startTimeMs = System.currentTimeMillis()
            onLog("FFmpeg 로컬 인코딩 시작 (예상 시간 계산 중...)")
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
