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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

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
        onLog: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val active = cuts.filter { it.selected && it.imageUri != null }
            if (active.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("선택된 이미지 컷이 없습니다."))
            }

            val workDir = File(context.cacheDir, "render_${System.currentTimeMillis()}").apply { mkdirs() }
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
            args.addAll(
                listOf(
                    "-filter_complex", filterComplex,
                    "-map", lastStream,
                    "-c:v", "libx264",
                    "-pix_fmt", "yuv420p",
                    "-r", "30",
                    "-movflags", "+faststart",
                    "-y",
                    outFile.absolutePath
                )
            )

            onLog("FFmpeg 로컬 인코딩 시작 (H.264 · yuv420p)...")
            val session = FFmpegKit.executeWithArguments(args.toTypedArray())

            if (!ReturnCode.isSuccess(session.returnCode)) {
                return@withContext Result.failure(RuntimeException("인코딩 실패: ${session.failStackTrace}"))
            }

            val displayName = "Cut2Shorts_${System.currentTimeMillis()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Cut2Shorts")
                }
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    outFile.inputStream().use { inp -> inp.copyTo(out) }
                }
            }
            workDir.deleteRecursively()
            onLog("갤러리 저장 완료: Movies/Cut2Shorts/$displayName")
            Result.success(displayName)
        } catch (t: Throwable) {
            onLog("오류: ${t.javaClass.simpleName} - ${t.message}")
            Result.failure(t)
        }
    }
}
