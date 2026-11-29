package com.slukhayka.audiobooks.ui.components

import com.slukhayka.audiobooks.data.facets.GenreIdentity

/** A compact view of source-owned memberships, never a principal-genre claim. */
fun compactGenreLabel(sourceText: String): String {
    val genres = sourceGenreLabels(sourceText)
    val visible = genres.take(2).joinToString(" · ") { it.label }
    return if (genres.size > 2) "$visible +${genres.size - 2}" else visible
}

/** Keep a source's actual wording while retaining the shared facet identity. */
fun sourceGenreLabels(sourceText: String): List<com.slukhayka.audiobooks.data.facets.NormalizedGenre> =
    sourceText.split(Regex("[·,/;|]+"))
        .mapNotNull { raw -> GenreIdentity.fromSourceText(raw).singleOrNull()?.copy(label = raw.trim()) }
        .distinctBy { it.id }
