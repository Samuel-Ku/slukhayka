package com.slukhayka.audiobooks.player

/**
 * ADR-0043 §5 / #1185 T6 — what the receiver can play. The cast proxy fetches
 * its upstreams over HTTP ([PlaybackProxy]); a LOCAL address is a copied file
 * or a SAF document URI on this phone, so there is nothing for the receiver to
 * fetch. A local chapter must therefore refuse the takeover with an
 * explanation instead of starting a session that can never play — and a mixed
 * book is refused WHOLE, because silently skipping its local chapters would
 * lie about what is being cast.
 *
 * A YouTube watch URL is HTTP too and is deliberately NOT refused here:
 * fetching the identity itself would return HTML, so the proxy resolves it
 * through the same per-use resolver the local engine uses (#1751).
 */
object CastAvailability {

    /** The honest refusal: the book plays from the phone until it has a stream. */
    const val LOCAL_BOOK_EXPLANATION =
        "Кастинг не підтримує локальні файли — ця книга грає з телефона."

    /** Receiver indices must stay aligned with the complete logical chapter list. */
    fun refusal(chapterUrls: List<String?>): String? = when {
        chapterUrls.isEmpty() || chapterUrls.any { it.isNullOrBlank() } ->
            CastPlaybackController.NO_STREAM_EXPLANATION
        chapterUrls.any { it != null && !it.startsWith("http", ignoreCase = true) } ->
            LOCAL_BOOK_EXPLANATION
        else -> null
    }

    /**
     * AC-6 — what the DISABLED cast affordance tells the listener. A local
     * book never reaches [CastPlaybackController]'s takeover refusal on the
     * player screen: there is no address the receiver could fetch, so the
     * button is drawn disabled and the explanation is shown on the tap. It
     * must be the same honest refusal, not the "no network track" one.
     */
    fun unavailableExplanation(currentUrl: String?): String =
        if (currentUrl.isNullOrBlank() || currentUrl.startsWith("http", ignoreCase = true)) {
            CastPlaybackController.NO_STREAM_EXPLANATION
        } else {
            LOCAL_BOOK_EXPLANATION
        }
}
