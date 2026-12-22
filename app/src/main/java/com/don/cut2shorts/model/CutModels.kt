package com.don.cut2shorts.model

import android.net.Uri

data class CutItem(
    val id: Int,
    val title: String,
    val script: String,
    val durationSec: Float,
    val imageUri: Uri? = null,
    val selected: Boolean = true
)

enum class BgMode(val label: String) {
    BLUR("스마트 블러 배경"),
    SOLID("단색 배경"),
    CROP("화면에 꽉 채우기")
}

enum class VoiceMode(val label: String) {
    NONE("없음"),
    LOCAL_TTS("내장 TTS"),
    RECORD("직접 녹음/파일")
}

enum class ResolutionMode(val label: String, val width: Int, val height: Int) {
    HD_720("720p (빠름)", 720, 1280),
    FHD_1080("1080p (고화질)", 1080, 1920)
}

object DefaultPilotData {
    fun emptyProject(): List<CutItem> = emptyList()

    fun sampleCuts(): List<CutItem> = listOf(
        CutItem(1, "1컷 (훅)", "잠깐! 등본 뗄 때 아직도 창구부터 가세요?", 4.0f),
        CutItem(2, "2컷 (창구)", "창구 가서 바로 떼면 400원 그냥 나가거든요.", 5.0f),
        CutItem(3, "3컷 (무인기)", "종이가 꼭 필요하다면 무인발급기 쓰세요! 딱 반값, 200원이에요.", 5.0f),
        CutItem(4, "4컷 (정부24)", "파일로 제출할 거면 정부24에서 떼면 무료! 0원입니다.", 5.0f),
        CutItem(5, "5컷 (요약)", "정리하면 종이는 무인기, 파일은 정부24! 지역에 따라 다를 수 있어요.", 5.0f),
        CutItem(6, "6컷 (CTA)", "더 자세한 발급 방법과 주의사항은 설명란 블로그 링크에 정리해 뒀어요!", 4.0f)
    )
}
