package com.don.cut2shorts.engine

import android.content.Context
import android.net.Uri
import com.don.cut2shorts.model.BgMode
import com.don.cut2shorts.model.CutItem
import com.don.cut2shorts.model.ResolutionMode
import com.don.cut2shorts.model.VoiceMode
import org.json.JSONArray
import org.json.JSONObject

data class SavedProjectState(
    val cuts: List<CutItem>,
    val bgMode: BgMode,
    val voiceMode: VoiceMode,
    val resolution: ResolutionMode,
    val useTransition: Boolean,
    val bgmUri: Uri?,
    val bgmVolume: Float = 0.25f,
    val skippedImages: Int = 0
)

object ProjectStorage {
    private const val PREF_NAME = "cut2shorts_project_pref"
    private const val KEY_LAST_PROJECT = "last_project_json"

    fun save(
        context: Context,
        cuts: List<CutItem>,
        bgMode: BgMode,
        voiceMode: VoiceMode,
        resolution: ResolutionMode,
        useTransition: Boolean,
        bgmUri: Uri?,
        bgmVolume: Float = 0.25f
    ) {
        val cutsArray = JSONArray()
        cuts.forEach { cut ->
            cutsArray.put(
                JSONObject().apply {
                    put("id", cut.id)
                    put("title", cut.title)
                    put("script", cut.script)
                    put("subtitle", cut.subtitle)
                    put("durationSec", cut.durationSec.toDouble())
                    put("imageUri", cut.imageUri?.toString() ?: "")
                    put("selected", cut.selected)
                }
            )
        }
        val root = JSONObject().apply {
            put("cuts", cutsArray)
            put("bgMode", bgMode.name)
            put("voiceMode", voiceMode.name)
            put("resolution", resolution.name)
            put("useTransition", useTransition)
            put("bgmUri", bgmUri?.toString() ?: "")
            put("bgmVolume", bgmVolume.toDouble())
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_PROJECT, root.toString())
            .apply()
    }

    fun hasSaved(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .contains(KEY_LAST_PROJECT)
    }

    private fun isUriReadable(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { true } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun load(context: Context): SavedProjectState? {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_PROJECT, null) ?: return null
        return try {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("cuts") ?: JSONArray()
            val cuts = mutableListOf<CutItem>()
            var skippedImages = 0
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val uriStr = obj.optString("imageUri", "")
                val parsedUri = if (uriStr.isNotBlank()) Uri.parse(uriStr) else null
                val validUri = if (parsedUri != null && isUriReadable(context, parsedUri)) {
                    parsedUri
                } else {
                    if (parsedUri != null) skippedImages++
                    null
                }
                cuts.add(
                    CutItem(
                        id = obj.optInt("id", i + 1),
                        title = obj.optString("title", "${i + 1}컷"),
                        script = obj.optString("script", ""),
                        subtitle = obj.optString("subtitle", ""),
                        durationSec = obj.optDouble("durationSec", 5.0).toFloat(),
                        imageUri = validUri,
                        selected = obj.optBoolean("selected", true)
                    )
                )
            }
            val bgmStr = root.optString("bgmUri", "")
            val parsedBgm = if (bgmStr.isNotBlank()) Uri.parse(bgmStr) else null
            val validBgm = if (parsedBgm != null && isUriReadable(context, parsedBgm)) parsedBgm else null

            SavedProjectState(
                cuts = cuts,
                bgMode = runCatching { BgMode.valueOf(root.optString("bgMode")) }.getOrDefault(BgMode.BLUR),
                voiceMode = runCatching { VoiceMode.valueOf(root.optString("voiceMode")) }.getOrDefault(VoiceMode.LOCAL_TTS),
                resolution = runCatching { ResolutionMode.valueOf(root.optString("resolution")) }.getOrDefault(ResolutionMode.FHD_1080),
                useTransition = root.optBoolean("useTransition", true),
                bgmUri = validBgm,
                bgmVolume = root.optDouble("bgmVolume", 0.25).toFloat().coerceIn(0f, 1f),
                skippedImages = skippedImages
            )
        } catch (_: Throwable) {
            null
        }
    }
}
