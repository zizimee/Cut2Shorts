이 폴더(app/libs/)에 FFmpegKit Android AAR 파일을 넣어 주세요.
예시 파일명:
  ffmpeg-kit-full-gpl-6.0-2.LTS.aar

빌드 시 app/build.gradle.kts의 아래 설정이 이 폴더의 모든 *.aar, *.jar 파일을 자동으로 포함합니다.
  implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))
