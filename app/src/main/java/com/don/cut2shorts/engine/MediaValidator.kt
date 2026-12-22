package com.don.cut2shorts.engine

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns

sealed class ValidationResult {
    object Ok : ValidationResult()
    data class Error(val reason: String) : ValidationResult()
}

object MediaValidator {
    private val ALLOWED_IMAGE_MIME = setOf("image/jpeg", "image/png", "image/webp")
    private const val MAX_IMAGE_BYTES = 20L * 1024 * 1024 // 20MB
    private const val MIN_DIMENSION_PX = 200

    fun validateImage(context: Context, uri: Uri): ValidationResult {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)?.lowercase() ?: ""
        if (mime !in ALLOWED_IMAGE_MIME) {
            return ValidationResult.Error("지원하지 않는 이미지 형식입니다. (JPG, PNG, WebP만 가능)")
        }

        val size = queryFileSize(context, uri)
        if (size != null && size > MAX_IMAGE_BYTES) {
            return ValidationResult.Error("파일 용량이 20MB를 초과합니다.")
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return try {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                ValidationResult.Error("손상되었거나 읽을 수 없는 이미지 파일입니다.")
            } else if (bounds.outWidth < MIN_DIMENSION_PX || bounds.outHeight < MIN_DIMENSION_PX) {
                ValidationResult.Error("해상도가 너무 낮습니다. (최소 ${MIN_DIMENSION_PX}x${MIN_DIMENSION_PX} 이상)")
            } else {
                ValidationResult.Ok
            }
        } catch (e: Exception) {
            ValidationResult.Error("이미지를 여는 중 오류가 발생했습니다.")
        }
    }

    private fun queryFileSize(context: Context, uri: Uri): Long? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else null
            } else null
        }
    }
}
