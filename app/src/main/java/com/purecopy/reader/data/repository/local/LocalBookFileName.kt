package com.purecopy.reader.data.repository.local

/** Sanitizes provider metadata for display only; storage paths never use this value. */
object LocalBookFileName {
    private const val MAX_DISPLAY_NAME_LENGTH = 240

    fun safeDisplayName(rawName: String?): String {
        val cleaned = rawName.orEmpty()
            .replace('\\', '/')
            .substringAfterLast('/')
            .filterNot { it.isISOControl() }
            .trim()
            .take(MAX_DISPLAY_NAME_LENGTH)

        return cleaned.ifBlank { "Imported book" }
    }

    fun suggestedTitle(displayName: String): String {
        val safeName = safeDisplayName(displayName)
        val lastDot = safeName.lastIndexOf('.')
        val withoutExtension = when {
            lastDot > 0 -> safeName.substring(0, lastDot)
            lastDot == 0 -> ""
            else -> safeName
        }
        return withoutExtension.trim().ifBlank { "Imported book" }
    }
}
