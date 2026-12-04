package com.purecopy.reader.data.repository.local

/** Formats accepted by the local-library import pipeline. Parsing support is versioned separately. */
enum class LocalBookFormat(
    val canonicalExtension: String,
    private val acceptedExtensions: Set<String>,
    private val acceptedMimeTypes: Set<String>,
) {
    TXT(
        canonicalExtension = "txt",
        acceptedExtensions = setOf("txt"),
        acceptedMimeTypes = setOf("text/plain"),
    ),
    MARKDOWN(
        canonicalExtension = "md",
        acceptedExtensions = setOf("md", "markdown"),
        acceptedMimeTypes = setOf("text/markdown", "text/x-markdown"),
    ),
    EPUB(
        canonicalExtension = "epub",
        acceptedExtensions = setOf("epub"),
        acceptedMimeTypes = setOf("application/epub+zip"),
    ),
    DOCX(
        canonicalExtension = "docx",
        acceptedExtensions = setOf("docx"),
        acceptedMimeTypes = setOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        ),
    ),
    CBZ(
        canonicalExtension = "cbz",
        acceptedExtensions = setOf("cbz"),
        acceptedMimeTypes = setOf("application/vnd.comicbook+zip"),
    ),
    PDF(
        canonicalExtension = "pdf",
        acceptedExtensions = setOf("pdf"),
        acceptedMimeTypes = setOf("application/pdf"),
    ),
    MOBI(
        canonicalExtension = "mobi",
        acceptedExtensions = setOf("mobi", "prc", "azw", "azw3"),
        acceptedMimeTypes = setOf(
            "application/x-mobipocket-ebook",
            "application/vnd.amazon.ebook",
        ),
    );

    companion object {
        /**
         * Detects a supported format from a provider-supplied display name and MIME type.
         * A recognized extension takes precedence because document providers often return
         * the generic application/octet-stream MIME type. MIME is used only as a fallback.
         */
        fun detect(displayName: String, mimeType: String? = null): LocalBookFormat? {
            val extension = displayName
                .substringAfterLast('.', missingDelimiterValue = "")
                .trim()
                .lowercase()

            entries.firstOrNull { extension in it.acceptedExtensions }?.let { return it }

            val normalizedMime = mimeType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?: return null

            return entries.firstOrNull { normalizedMime in it.acceptedMimeTypes }
        }

        fun fromCanonicalExtension(extension: String): LocalBookFormat? {
            val normalized = extension.trim().removePrefix(".").lowercase()
            return entries.firstOrNull { normalized == it.canonicalExtension || normalized in it.acceptedExtensions }
        }
    }
}
