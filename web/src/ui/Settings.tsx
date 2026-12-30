/**
 * #583 W1.1 (R-W7) — the Налаштування tab: one home for the settings
 * directions, mirroring Android's `SettingsScreen` (one headline model —
 * the canonical TabHeader — plus a row list; preferences stay in their
 * modules). «Профіль» stops being a tab: the recovery code, the Progress
 * Sync switch and the binding status live in the profile direction's
 * sub-screen, like Android's ProfileScreen under the ⚙️ Налаштування.
 *
 * More directions join with their tickets (W5.2: Сховище, Мережа,
 * Рекомендації; Мови контенту already exists as chips on Огляд).
 *
 * Focus-return contract (Android `returnDestination`): closing a
 * direction returns focus to the row that opened it.
 */
import { useEffect, useRef, useState } from "react";
import { ProgressSyncSettings } from "../sync/settings";
import type { ListenerProfile } from "../identity/listenerIdentity";
import type { DomainStore } from "../local/domain";
import {
  RecommendationPrefsStore,
  type RecommendationKind,
  type RecommendationPreferenceRow,
} from "../local/recommendationPrefs";
import type { HybridListeningStateStorage } from "../local/hybridListeningState";
import type { ListenerDatabase } from "../local/listeningState";
import { EmptyState, SectionHeader, TabHeader } from "./components";
import { useTranslate } from "../i18n/locale";
import type { StringKey } from "../i18n/strings";
import { NetworkDirection, StorageDirection } from "./settingsDirections";
import type { ManagementCacheStorage } from "../local/storageManagement";
import { RecommendationParticipation } from "../recommend/participation";

export type SettingsDestination =
  "profile" | "storage" | "network" | "recommendations";

/** Android's order verbatim (Profile, Storage, Приватність, Рекомендації). */
export const SETTINGS_DESTINATIONS: readonly SettingsDestination[] = [
  "profile",
  "storage",
  "network",
  "recommendations",
];

/** One label per destination — never a lookup keyed to the only existing row. */
const SETTINGS_DESTINATION_LABELS: Record<SettingsDestination, StringKey> = {
  profile: "profileTitle",
  storage: "storageTitle",
  network: "networkTitle",
  recommendations: "recommendationsTitle",
};

/** The profile sub-screen: binding status, the recovery-code entry and the sync switch. */
export function ProfileDirection({
  profile: initialProfile,
  onProfileChange,
  evicted = false,
  onLinked,
  onBack,
}: {
  profile: ListenerProfile | null;
  onProfileChange?: (p: ListenerProfile) => void;
  evicted?: boolean;
  /** #581 W0.3 — fired after a Recovery-Code restore: the linking moment. */
  onLinked?: (uid: string) => void;
  onBack: () => void;
}) {
  const t = useTranslate();
  const [profile, setProfile] = useState(initialProfile);
  const [code, setCode] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [restoring, setRestoring] = useState(false);
  const [syncSettings] = useState(() => new ProgressSyncSettings({
    getItem: (key) => window.localStorage.getItem(key),
    setItem: (key, value) => window.localStorage.setItem(key, value),
  }));
  const [syncEnabled, setSyncEnabled] = useState(() => syncSettings.isEnabled());
  const [syncSaveFailed, setSyncSaveFailed] = useState(false);

  useEffect(() => setProfile(initialProfile), [initialProfile]);
  // Keep parent in sync when local profile changes (after restore)
  useEffect(() => {
    if (profile && initialProfile && profile.uid !== initialProfile.uid) {
      onProfileChange?.(profile);
    }
  }, [profile, initialProfile, onProfileChange]);

  const isBound = syncSettings.linkedUid(profile?.uid) !== null;

  const handleRestore = async (): Promise<void> => {
    setError(null);
    setRestoring(true);
    try {
      const { createAuthGateway } = await import("../firebase/bootstrap");
      const { BrowserCredentialStore } =
        await import("../identity/credentialStore");
      const { restoreFromCode } = await import("../identity/listenerIdentity");
      const gateway = await createAuthGateway(import.meta.env);
      if (!gateway) {
        setError(t("firebaseNotConfigured"));
        return;
      }
      const store = new BrowserCredentialStore(window.localStorage);
      const restored = await restoreFromCode(gateway, code, (pair) =>
        store.save(pair)
      );
      if (!restored) setError(t("restoreFailed"));
      else {
        const linked = syncSettings.recordLink(restored.uid);
        setProfile(restored);
        // Also persist as current parent profile
        onProfileChange?.(restored);
        // #581 W0.3 — the linking moment: pre-link local rows union-merge
        // with the account's rows (favorites upload beside them, a phone's
        // deliberate hide wins every tie). Best-effort — a failure leaves
        // the binding done; the next pull catches up.
        if (linked) onLinked?.(restored.uid);
        else setError(t("syncSaveError"));
      }
    } finally {
      setRestoring(false);
    }
  };

  const handleSyncToggle = (next: boolean): void => {
    syncSettings.setEnabled(next);
    const persisted = syncSettings.isEnabled();
    setSyncEnabled(persisted);
    setSyncSaveFailed(persisted !== next);
  };

  const evictionNotice = evicted ? (
    <div
      role="alert"
      className="profile-card"
      style={{ borderColor: "var(--bad)" }}
    >
      <span className="label">{t("storageEvictedTitle")}</span>
      <span className="value">{t("storageEvictedHint")}</span>
    </div>
  ) : null;

  if (profile === null)
    return (
      <div>
        <div className="dest-header">
          <button type="button" className="back" onClick={onBack}>
            {t("back")}
          </button>
        </div>
        <TabHeader title={t("profileTitle")} />
        {evictionNotice}
        <EmptyState
          icon="👤"
          message={t("stubInProgress", { title: t("profileTitle") })}
          hint={t("profileStubWhat")}
        />
      </div>
    );

  return (
    <div>
      <div className="dest-header">
        <button type="button" className="back" onClick={onBack}>
          {t("back")}
        </button>
      </div>
      <TabHeader title={t("profileTitle")} />
      <div className="profile-card">
        <span className="label">{t("nickLabel")}</span>
        <span className="value">{profile.nickname}</span>
        <span className="label">{t("profileLabel")}</span>
        <span className="value">{profile.uid}</span>
      </div>
      <div
        style={{
          marginTop: 16,
          display: "flex",
          flexDirection: "column",
          gap: 8,
        }}
      >
        <label
          htmlFor="profile-recovery-code"
          style={{ fontSize: 14, fontWeight: 600 }}
        >
          {t("restoreCodeLabel")}
        </label>
        <input
          id="profile-recovery-code"
          value={code}
          onChange={(e) => setCode(e.target.value)}
          placeholder="SLK1.…"
          style={{
            padding: "8px",
            borderRadius: 8,
            border: "1px solid var(--line)",
            background: "var(--surface)",
            color: "var(--fg)",
          }}
        />
        <button
          type="button"
          onClick={() => void handleRestore()}
          disabled={code.trim().length < 10 || restoring}
          style={{
            padding: "8px 12px",
            borderRadius: 8,
            border: "none",
            background: "var(--accent)",
            color: "var(--accent-contrast)",
            opacity: code.trim().length < 10 ? 0.5 : 1,
          }}
        >
          {restoring ? t("restoring") : t("restoreProfile")}
        </button>
        {error && (
          <span style={{ color: "var(--bad)", fontSize: 13 }}>{error}</span>
        )}
        {!error && profile.uid.startsWith("local-") && (
          <span style={{ color: "var(--fg-dim)", fontSize: 13 }}>
            {t("enterCodeHint")}
          </span>
        )}
        {!error && isBound && (
          <span style={{ color: "var(--fg-dim)", fontSize: 13 }}>
            {t("boundHint")}
          </span>
        )}
      </div>
      {isBound && (
        <div
          style={{
            marginTop: 20,
            padding: 12,
            border: "1px solid var(--line)",
            borderRadius: 8,
            background: "var(--surface)",
          }}
        >
          <label
            style={{
              display: "flex",
              alignItems: "center",
              gap: 8,
              cursor: "pointer",
            }}
          >
            <input
              type="checkbox"
              checked={syncEnabled}
              onChange={(e) => handleSyncToggle(e.target.checked)}
            />
            <span style={{ fontSize: 14, fontWeight: 600 }}>
              {t("syncTitle")}
            </span>
          </label>
          <p
            style={{ margin: "8px 0 0", fontSize: 13, color: "var(--fg-dim)" }}
          >
            {t("syncDescription")}
          </p>
          {syncSaveFailed && <p role="alert">{t("syncSaveError")}</p>}
        </div>
      )}
      {!isBound && (
        <p style={{ marginTop: 16, fontSize: 13, color: "var(--fg-dim)" }}>
          {t("unboundHint")}
        </p>
      )}
    </div>
  );
}

/** One kind label per Recommendation Preference — Android's dictionary verbatim. */
const RECOMMENDATION_KIND_LABELS: Record<RecommendationKind, StringKey> = {
  HIDE_WORK: "feedbackHideWork",
  REDUCE_SIMILAR: "feedbackReduceSimilar",
  HIDE_AUTHOR: "feedbackHideAuthor",
};

/**
 * #586 W2.2 — the «Рекомендації» direction: the «Приховане вами» list
 * (Android's RecommendationSettingsScreen), the ONE undo surface for
 * «Не цікаво» — a local preference is never synced, so this list is the
 * only way it leaves discovery. #592 W6.1 adds the participation switch
 * (Android's recommendations_shared_switch): local consent, off by
 * default, revocable — the server layer joins later (ADR-0030).
 */
export function RecommendationsDirection({
  recommendationPrefs,
  domainStore,
  participation,
  onBack,
}: {
  recommendationPrefs: RecommendationPrefsStore;
  domainStore: DomainStore;
  /** #592 W6.1 — the participation consent (Android's shared switch). */
  participation: RecommendationParticipation;
  onBack: () => void;
}) {
  const t = useTranslate();
  const [preferences, setPreferences] = useState<
    RecommendationPreferenceRow[] | null
  >(null);
  // #592 W6.1 — the participation switch: local consent, off by default;
  // revoking stops contributions and leaves local recommendations.
  const [participating, setParticipating] = useState(() =>
    participation.isEnabled()
  );

  useEffect(() => {
    let alive = true;
    void recommendationPrefs.all().then((rows) => {
      if (alive) setPreferences(rows);
    });
    return () => {
      alive = false;
    };
  }, [recommendationPrefs]);

  const restore = (preference: RecommendationPreferenceRow): void => {
    void recommendationPrefs
      .remove(preference.kind, preference.targetKey)
      .then(() => {
        setPreferences((current) =>
          (current ?? []).filter((p) => p.id !== preference.id)
        );
      });
  };

  /** The target's real title (or author for HIDE_AUTHOR) from the local domain. */
  const targetName = async (
    preference: RecommendationPreferenceRow
  ): Promise<string> => {
    if (preference.kind === "HIDE_AUTHOR") return preference.targetKey;
    const relationship = await domainStore.relationshipOf(preference.targetKey);
    return relationship?.title?.trim() !== "" && relationship?.title
      ? relationship.title
      : preference.targetKey;
  };

  const [names, setNames] = useState<Record<string, string>>({});
  useEffect(() => {
    let alive = true;
    if (preferences === null) return;
    void Promise.all(
      preferences.map(async (p) => ({ id: p.id, name: await targetName(p) }))
    ).then((resolved) => {
      if (!alive) return;
      setNames(Object.fromEntries(resolved.map((r) => [r.id, r.name])));
    });
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [preferences, domainStore]);

  return (
    <div>
      <div className="dest-header">
        <button type="button" className="back" onClick={onBack}>
          {t("back")}
        </button>
      </div>
      <TabHeader title={t("recommendationsTitle")} />
      <div className="profile-card">
        <label
          style={{
            display: "flex",
            alignItems: "center",
            gap: 8,
            cursor: "pointer",
          }}
        >
          <input
            type="checkbox"
            checked={participating}
            onChange={(event) => {
              const next = event.target.checked;
              participation.setEnabled(next);
              setParticipating(next);
            }}
          />
          <span style={{ fontSize: 14, fontWeight: 600 }}>
            {t("recommendationParticipationTitle")}
          </span>
        </label>
        <p style={{ margin: "8px 0 0", fontSize: 13, color: "var(--fg-dim)" }}>
          {t("recommendationParticipationDescription")}
        </p>
        <span className="label" style={{ marginTop: 8 }}>
          {t(
            participating
              ? "recommendationParticipationOn"
              : "recommendationParticipationOff"
          )}
        </span>
      </div>
      {preferences === null ? (
        <p className="empty-state-row" role="status">
          {t("loading")}
        </p>
      ) : preferences.length === 0 ? (
        <EmptyState
          icon="🤫"
          message={t("recommendationsEmptyTitle")}
          hint={t("recommendationsEmptyHint")}
        />
      ) : (
        <>
          <SectionHeader
            level="section"
            title={t("recommendationsHiddenHeading")}
          />
          <ul className="settings-list">
            {preferences.map((preference) => (
              <li key={preference.id}>
                <div className="settings-row settings-row-static">
                  <span className="settings-row-main">
                    <span>
                      {t(RECOMMENDATION_KIND_LABELS[preference.kind])}
                    </span>
                    <span className="settings-row-sub">
                      {names[preference.id] ?? preference.targetKey}
                    </span>
                  </span>
                  <button
                    type="button"
                    className="settings-restore"
                    onClick={() => restore(preference)}
                    aria-label={t("recommendationsRestoreDescription", {
                      title: names[preference.id] ?? preference.targetKey,
                    })}
                  >
                    {t("actionRestore")}
                  </button>
                </div>
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
}

/** The Налаштування tab: the one home for settings directions. */
export function Settings({
  profile,
  onProfileChange,
  evicted = false,
  onLinked,
  recommendationPrefs,
  domainStore,
  participation,
  hybrid,
  idbStore,
  storage,
  cacheStorage,
}: {
  profile: ListenerProfile | null;
  onProfileChange?: (p: ListenerProfile) => void;
  evicted?: boolean;
  onLinked?: (uid: string) => void;
  /** #586 W2.2 — the local Recommendation Preference store («Не цікаво» undo). */
  recommendationPrefs: RecommendationPrefsStore;
  domainStore: DomainStore;
  /** #592 W6.1 — the participation consent (Settings → Рекомендації). */
  participation: RecommendationParticipation;
  /** #591 W5.2 — the storage direction's seams (the honest clear paths). */
  hybrid: HybridListeningStateStorage;
  idbStore: ListenerDatabase;
  storage: {
    getItem(key: string): string | null;
    removeItem(key: string): void;
    length?: number;
    key?(index: number): string | null;
  };
  cacheStorage?: ManagementCacheStorage | null;
}) {
  const t = useTranslate();
  const [destination, setDestination] = useState<SettingsDestination | null>(
    null
  );
  const rowRefs = useRef(
    new Map<SettingsDestination, HTMLButtonElement | null>()
  );
  // The direction to hand focus back to when the list re-appears.
  const openedFrom = useRef<SettingsDestination | null>(null);

  // The focus-return contract: closing a direction returns focus to the
  // row that opened it (Android's returnDestination → rowFocus).
  useEffect(() => {
    if (destination !== null) {
      openedFrom.current = destination;
      return;
    }
    const origin = openedFrom.current;
    openedFrom.current = null;
    if (origin !== null) rowRefs.current.get(origin)?.focus();
  }, [destination]);

  if (destination === "profile") {
    return (
      <ProfileDirection
        profile={profile}
        onProfileChange={onProfileChange}
        evicted={evicted}
        onLinked={onLinked}
        onBack={() => setDestination(null)}
      />
    );
  }
  if (destination === "storage") {
    return (
      <StorageDirection
        hybrid={hybrid}
        idbStore={idbStore}
        storage={storage}
        cacheStorage={cacheStorage}
        onBack={() => setDestination(null)}
      />
    );
  }
  if (destination === "network") {
    return <NetworkDirection onBack={() => setDestination(null)} />;
  }
  if (destination === "recommendations") {
    return (
      <RecommendationsDirection
        recommendationPrefs={recommendationPrefs}
        domainStore={domainStore}
        participation={participation}
        onBack={() => setDestination(null)}
      />
    );
  }

  return (
    <div>
      <TabHeader title={t("tabSettings")} />
      <ul className="settings-list">
        {SETTINGS_DESTINATIONS.map((dest) => (
          <li key={dest}>
            <button
              type="button"
              className="settings-row"
              ref={(node) => {
                rowRefs.current.set(dest, node);
              }}
              onClick={() => setDestination(dest)}
            >
              <span>{t(SETTINGS_DESTINATION_LABELS[dest])}</span>
              <span className="settings-row-chevron" aria-hidden="true">
                ›
              </span>
            </button>
          </li>
        ))}
      </ul>
    </div>
  );
}
