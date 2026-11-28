package com.slukhayka.audiobooks.data.db

data class CatalogGenreMembership(val workId: String, val mergeKey: String, val label: String)

data class CatalogEditionMetadata(val workId: String, val mergeKey: String, val editionId: String, val language: String?, val durationSeconds: Long?, val narrator: String? = null)

data class CatalogLanguageOption(val code: String, val workCount: Int)

data class CatalogWorkLookup(val workId: String, val mergeKey: String, val sourceUrl: String?, val libraryEntryId: String? = null)
