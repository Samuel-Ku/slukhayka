---
status: accepted
---

> Номер змінено з `0023` на `0051`: `0023` належить
> [ADR-0023](0023-narration-rating-is-a-second-concept-beside-listener-review.md)
> (оцінка начитки) — саме її означає решта посилань за номером. Цей ADR
> додано наступного дня, і всі 42 його посилання (переважно `spec-43 T6`)
> перенесено на `0051`.

# Web mirrors Listening State only, after deliberate linking (spec-43)

The Web Client (ADR-0024's surface) made cross-device progress possible — an
iPhone listener starts a book in Safari and continues on Android. But until
now NOTHING personal ever left a device: the README promises «історія
прослуховування зберігається на телефоні», and the shared base holds only
anonymous crowd facts plus reviews. Uploading progress by default would break
that promise silently. We decided the narrowest honest version of "one
profile everywhere": **Progress Sync** carries ONLY the Listening State row
(position, chapter index, completion, preferredSpeed per Edition), it begins
only when the listener deliberately links a device by entering their Recovery
Code, it never carries Library Entries, Metadata Overrides or Tombstones, and
a visible switch turns it off.

## Decision

1. **Consent is the act of linking.** An unlinked Web Client uploads nothing
   about its listener — same silent-anonymous posture as Android. Entering a
   Recovery Code IS the opt-in; no second toggle stands between the listener
   and sync except the off-switch afterwards.
   **Scope of this clause:** it governs LINKED CLIENTS — surfaces that joined
   an existing profile through a deliberate act. The Android device where the
   silent identity was first created (ADR-0021) is the profile's ORIGIN, not
   a client joining it: its uploads are the listener acting through their own
   already-existing account, so Android ships with sync ON and the visible
   ⚙️ Профіль switch is the consent surface there (spec-43 T6). A fresh
   Android install without restore mints a NEW local uid and pushes only to
   that empty account of its own — strangers' rows never meet.
2. **One document per listener-Edition pair** (`listening_state/{uid}_{editionId}`)
   holding the Listening State mirror plus a SERVER timestamp. Conflicts
   resolve last-write-wins by that server time — device clocks never
   arbitrate. Smart Rewind stays a local playback rule (ADR-0003) and never
   enters the sync payload's semantics.
3. **Both platforms ride it.** Android gains the upload/download path around
   its existing Room Listening State; the web client writes through the same
   collection under the same App Check enforcement (web reCAPTCHA provider).
4. **Honest copy.** The README/privacy text changes from «зберігається на
   телефоні» to the precise truth: progress mirrors between YOUR linked
   devices only, nothing else personal leaves a device.

## Consequences

- The felt need («почав на телефоні — продовж у браузері») works without
  opening the #290 recommendation-upload gates or any library-wide sync.
- Library Entries stay device-local on web for now; «обране» differs across
  platforms until a later spec extends Progress Sync deliberately.
- New Firestore collection + rules join the App Check envelope; anonymous
  unlinked browsers remain write-nothing readers of public crowd data.

## Considered options

- **Sync-on-by-default for every anonymous profile.** Rejected: maximum
  convenience against the project's core privacy stance; uploads would start
  before any deliberate listener act.
- **Furthest-position-wins conflict rule.** Rejected: hides real state,
  resurrects completed books, surprises the listener who deliberately
  rewound.
- **Ask-the-user conflict dialog.** Rejected: interrupts the resume moment;
  LWW matches how listeners actually think («де я зупинявся останнім»).

## Android Q24 amendment (#2064)

Q24 supersedes the Android origin-device default in decision 1. When no
`progress_sync_enabled` choice is recorded, Android keeps Progress Sync off.
The profile switch records consent. Existing stored `true` and `false` choices
remain unchanged. Turning sync off preserves local Listening State and blocks
new sync operations. A transport write already dispatched to Firestore may
still finish or be delivered from its offline queue; the switch cannot retract
it. Web linking behavior is unchanged.

## Android Q24 conditional progress updates (#2064)

Android orders accepted checkpoints by server time. It sends a change in an
online Firestore transaction only when the server still holds the revision
the device acknowledged before reading the local position. The local ledger
keeps seconds, nanoseconds and a fingerprint of the acknowledged payload.
These fields stay on the device. Identical payloads can recover a lost
acknowledgement without a write. A listener can deliberately seek backwards.

When offline, the checkpoint stays in Room. This client no longer queues
unconditional progress writes. A later save may retry. A conflicting remote
revision remains available for the next pull. A local save during a pull
prevents the older response from overwriting that new checkpoint. The
session and consent checks run again before applying the response.

A legacy millisecond mark cannot identify two updates in the same
millisecond. For a tie, a matching payload establishes an exact revision.
If the payloads differ, preserve both copies until the payloads match or a
newer remote revision arrives. This can delay convergence indefinitely.
Older apps, queued writes from previous versions and web clients still use
their original policies.

Before releasing this client, verify the rule that permits an authenticated,
App Check validated transaction to read an absent key for its first write.
Existing documents require the stored owner. Without the rule, first writes
fail closed and local listening remains available.
