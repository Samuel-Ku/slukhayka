package com.slukhayka.audiobooks.data.identity

import kotlin.random.Random

/**
 * Spec-40 #275 (t1) — the degraded identity used when Firebase is not
 * configured at all (no google-services.json keys) or is unreachable during
 * the very first launch: a purely local profile (`local-…` uid) persisted
 * through the same store. It keeps ⚙️ Профіль functional offline; a later
 * successful [ensure] on [FirebaseListenerIdentity] upgrades the record to
 * a real account while carrying the chosen nickname over.
 */
class LocalOnlyIdentity(
    private val local: LocalCredentialStore,
    private val random: Random = Random.Default
) : ListenerIdentity {

    private val offlineUid by lazy { LOCAL_UID_PREFIX + randomHex() }
    private val offlineNickname by lazy { Nicknames.generate(random) }

    override suspend fun ensure(): ListenerProfile {
        val stored = local.load()
        if (stored != null && !stored.uid.startsWith(LOCAL_UID_PREFIX)) {
            // The account may become usable on the next launch. Do not overwrite
            // its credentials with the temporary offline profile.
            return ListenerProfile(offlineUid, stored.nickname ?: offlineNickname)
        }
        val record = stored ?: StoredCredentials(
            uid = offlineUid, email = null, password = null, nickname = null
        )
        val nickname = record.nickname ?: Nicknames.generate(random).also {
            local.save(record.copy(nickname = it))
        }
        return ListenerProfile(record.uid, nickname)
    }

    override suspend fun current(): ListenerProfile? {
        val stored = local.load() ?: return null
        if (!stored.uid.startsWith(LOCAL_UID_PREFIX)) return ListenerProfile(offlineUid, stored.nickname ?: offlineNickname)
        return ListenerProfile(stored.uid, stored.nickname ?: return null)
    }

    override suspend fun setNickname(nickname: String) {
        val clean = nickname.trim().take(NICKNAME_MAX_LENGTH)
        if (clean.isEmpty()) return
        val stored = local.load() ?: ensure().let { local.load() } ?: return
        local.save(stored.copy(nickname = clean))
    }

    /** Firebase must verify the pair and its uid before the code is exposed. */
    override suspend fun recoveryCode(): String? = null

    override suspend fun recoveryCodeAvailability(): RecoveryCodeAvailability =
        RecoveryCodeAvailability.FirebaseNotConfigured

    /** A local-only build cannot verify or adopt the server uid in a code. */
    override suspend fun restoreFromCode(code: String): ListenerProfile? = null

    private fun randomHex(): String = buildString {
        repeat(LOCAL_UID_HEX_LENGTH) { append(HEX[random.nextInt(HEX.length)]) }
    }

    companion object {
        /** Marks records minted without a server account — replaced on upgrade. */
        const val LOCAL_UID_PREFIX = "local-"

        const val NICKNAME_MAX_LENGTH = 40

        private const val LOCAL_UID_HEX_LENGTH = 16
        private const val HEX = "0123456789abcdef"
    }
}
