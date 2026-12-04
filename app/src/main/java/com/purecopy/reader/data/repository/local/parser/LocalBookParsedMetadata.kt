package com.purecopy.reader.data.repository.local.parser

import com.purecopy.reader.data.repository.local.LocalBookFileName

/**
 * Parser metadata fills the filename-derived defaults, but never overwrites a user's explicit
 * title or author edits made while the background parser was running.
 */
internal fun mergeLocalBookParsedMetadata(
    currentTitle: String,
    currentAuthor: String,
    originalFileName: String,
    parsedTitle: String,
    parsedAuthor: String,
): Pair<String, String> {
    val suggestedTitle = LocalBookFileName.suggestedTitle(originalFileName)
    val finalTitle = if (currentTitle != suggestedTitle) {
        currentTitle
    } else {
        parsedTitle.trim().ifBlank { currentTitle }
    }
    val finalAuthor = currentAuthor.trim().ifBlank { parsedAuthor.trim() }
    return finalTitle to finalAuthor
}
