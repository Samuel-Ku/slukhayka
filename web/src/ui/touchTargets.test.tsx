// @vitest-environment jsdom
/**
 * #1791 / slk-20261129-38fa62 — the touch-target floor of the three everyday
 * web controls: «Назад» on every surface that renders it, the four transport
 * buttons of the full player, and the interactive rating star on both star
 * surfaces (a book review and a collection's «Ваша оцінка»).
 *
 * jsdom has no layout engine, so the component render proves WHICH shared
 * class the control carries, and the floor itself is read from the real
 * stylesheet. That is the precedent `appLayoutPanes.test.tsx` set for the
 * mini-player: dropping only `min-width` from the rule must turn the test red.
 */
import "fake-indexeddb/auto";
import { IDBFactory } from "fake-indexeddb";
import { cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { readFileSync } from "node:fs";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { App } from "../App";
import { api } from "../api/client";
import { setUiLocale } from "../i18n/locale";
import { HybridListeningStateStorage } from "../local/hybridListeningState";
import { IdbListeningStateStore } from "../local/listeningState";
import { DomainStore } from "../local/domain";
import { RecommendationPrefsStore } from "../local/recommendationPrefs";
import { RecommendationParticipation } from "../recommend/participation";
import type { ListenerProfile } from "../identity/listenerIdentity";
import type { BookDetail, UnifiedWorkPage } from "../worker/types";
import { AudioEngine } from "../player/audioEngine";
import {
  LocalListeningStateStore,
  type StorageLike,
} from "../player/localState";
import { InMemoryReviewsStore } from "../reviews/store";
import { decodePublishedCollection } from "../collections/collectionModel";
import { InMemoryCollectionsStore } from "../collections/store";
import { IndexChrome } from "./catalogIndexes";
import { NarrationRatingRow } from "./bookReviews";
import { CollectionDetailSheet } from "./collectionReading";
import { PlayerSheet } from "./PlayerSheet";
import { Settings } from "./Settings";

const profile: ListenerProfile = { uid: "local-abc123", nickname: "Слухач-1" };

const page: UnifiedWorkPage = {
  works: [
    {
      id: "w-1",
      mergeKey: "старий і море|ернест гемінґвей",
      title: "Старий і море",
      author: "Ернест Гемінґвей",
      editions: [
        {
          id: "e-1",
          narrator: "Диктор",
          language: "uk",
          durationSeconds: 3600,
          sources: [{ sourceId: "sound-books", url: "https://s/old-man" }],
        },
      ],
    },
  ],
};

const detail: BookDetail = {
  url: "https://s/old-man",
  title: "Старий і море",
  author: "Ернест Гемінґвей",
  narrator: "Диктор",
  language: "uk",
  genres: [],
  chapters: [
    {
      title: "Розділ 1",
      streamUrl: "https://s/old-man/1.mp3",
      durationSeconds: 3600,
    },
  ],
  otherNarrations: [],
  relatedBooks: [],
};

/** The exact declarations of one stylesheet rule, read from the real file. */
function ruleFor(selector: string): string {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const rule = readFileSync("src/theme.css", "utf8").match(
    new RegExp(`${escaped}\\s*\\{([^}]*)\\}`)
  );
  expect(rule, `no stylesheet rule for ${selector}`).not.toBeNull();
  return rule![1];
}

class MapStorage implements StorageLike {
  private map = new Map<string, string>();
  getItem(key: string): string | null {
    return this.map.get(key) ?? null;
  }
  setItem(key: string, value: string): void {
    this.map.set(key, value);
  }
  removeItem(key: string): void {
    this.map.delete(key);
  }
}

const CHAPTERS = [
  {
    title: "Глава 1",
    streamUrl: "https://4read.org/uploads/audio/1.mp3",
    durationSeconds: 600,
  },
  {
    title: "Глава 2",
    streamUrl: "https://4read.org/uploads/audio/2.mp3",
    durationSeconds: 300,
  },
];

function freshEngine(): AudioEngine {
  return new AudioEngine({
    relayBase: "/api",
    store: new LocalListeningStateStore(new MapStorage()),
  });
}

beforeEach(() => {
  globalThis.indexedDB = new IDBFactory();
  setUiLocale("uk");
  window.localStorage.clear();
  window.localStorage.setItem(
    "slukhayka.first_language_choice.answered",
    "true"
  );
  window.history.replaceState(null, "", window.location.href);
  vi.spyOn(api, "workFeed").mockResolvedValue(page);
  vi.spyOn(api, "workSearch").mockResolvedValue(page);
  vi.spyOn(api, "catalog").mockResolvedValue({ sections: [] });
  vi.spyOn(api, "book").mockResolvedValue(detail);
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("the touch-target floor of the everyday web controls (#1791)", () => {
  it("keeps one shared class of at least 48 × 48 px for every «Назад»", async () => {
    const user = userEvent.setup();
    const backButtons: HTMLElement[] = [];

    // The app header owns «Назад» on the book page and on the settings root.
    // The generous timeout keeps the full-app render honest under a loaded
    // parallel vitest run (the default 1 s is a load race, not a behaviour).
    render(<App profile={profile} />);
    const row = (
      await screen.findAllByRole(
        "button",
        { name: "Відкрити книгу: Старий і море" },
        { timeout: 5000 }
      )
    )[0]!;
    await user.click(row);
    await screen.findByRole(
      "heading",
      { level: 1, name: "Старий і море" },
      { timeout: 5000 }
    );
    backButtons.push(screen.getByRole("button", { name: "← Назад" }));

    await user.click(screen.getByRole("button", { name: "← Назад" }));
    await user.click(screen.getByRole("button", { name: "Налаштування" }));
    await screen.findByRole(
      "heading",
      { level: 1, name: "Налаштування" },
      { timeout: 5000 }
    );
    backButtons.push(screen.getByRole("button", { name: "← Назад" }));
    cleanup();

    // Each settings direction renders its own back row.
    render(
      <Settings
        profile={profile}
        recommendationPrefs={new RecommendationPrefsStore()}
        domainStore={new DomainStore()}
        participation={new RecommendationParticipation(window.localStorage)}
        hybrid={
          new HybridListeningStateStorage(
            new IdbListeningStateStore(),
            window.localStorage
          )
        }
        idbStore={new IdbListeningStateStore()}
        storage={window.localStorage}
      />
    );
    for (const name of [
      /Профіль/,
      /Сховище/,
      /Приватність/,
      /Персональні рекомендації/,
    ]) {
      await user.click(screen.getByRole("button", { name }));
      backButtons.push(screen.getByRole("button", { name: "← Назад" }));
      await user.click(screen.getByRole("button", { name: "← Назад" }));
    }
    cleanup();

    // The catalog index chassis renders the same back control.
    render(
      <IndexChrome title="Серії" onBack={vi.fn()}>
        <p>Порожньо</p>
      </IndexChrome>
    );
    backButtons.push(screen.getByRole("button", { name: "← Назад" }));
    cleanup();

    expect(backButtons).toHaveLength(7);
    for (const button of backButtons) {
      expect(button.className.split(/\s+/)).toContain("back");
    }
    // BOTH dimensions and the centred content: dropping only one must be red.
    const rule = ruleFor(".back");
    expect(rule).toMatch(/min-width:\s*48px/);
    expect(rule).toMatch(/min-height:\s*48px/);
    expect(rule).toMatch(/justify-content:\s*center/);
  });

  it("keeps the full player's four transport buttons at 48 × 48 through one shared class, order and glyphs unchanged", async () => {
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true, startPositionSeconds: 0 }
    );
    engine.pause();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={new InMemoryReviewsStore()}
        bookmarksStore={null}
      />
    );

    // The four transport controls, in the order the player shows them.
    const transport = [
      screen.getByRole("button", { name: "⏪ 15s" }),
      screen.getByRole("button", { name: "15s ⏩" }),
      screen.getByRole("button", { name: "‹ Попередній" }),
      screen.getByRole("button", { name: "Наступний ›" }),
    ];
    for (const button of transport) {
      expect(button.className.split(/\s+/)).toContain("player-transport");
    }

    // Order and glyphs are the existing ones: the fix changes the target, not
    // the chrome. The play/pause button stays between the two skip buttons.
    const skipRow = transport[0].parentElement!;
    expect(
      Array.from(skipRow.querySelectorAll("button")).map((b) => b.textContent)
    ).toEqual(["⏪ 15s", "▶", "15s ⏩"]);
    const chapterRow = transport[2].parentElement!;
    expect(
      Array.from(chapterRow.querySelectorAll("button")).map(
        (b) => b.textContent
      )
    ).toEqual(["‹ Попередній", "Наступний ›"]);

    // The floor itself is the stylesheet rule; BOTH dimensions, separately.
    const rule = ruleFor(".player-transport");
    expect(rule).toMatch(/min-width:\s*48px/);
    expect(rule).toMatch(/min-height:\s*48px/);
  });

  it("raises every interactive rating star to at least 24 × 24 without changing the glyph or the static stars", () => {
    // The book surface: the narration-rating row draws a static average and the
    // listener's interactive stars side by side.
    render(
      <NarrationRatingRow
        average={4}
        voteCount={2}
        ownRating={3}
        canRate
        onRate={vi.fn()}
      />
    );

    const staticStars = Array.from(
      document.querySelectorAll<HTMLElement>(
        ".review-stars:not(.review-stars-interactive) .review-star"
      )
    );
    expect(staticStars).toHaveLength(5);
    for (const star of staticStars) {
      // Decorative stars are not controls: no button, no interactive class.
      expect(star.tagName).toBe("SPAN");
      expect(star.className).not.toContain("review-stars-interactive");
    }

    const bookStars = screen.getAllByRole("radio");
    expect(bookStars).toHaveLength(5);
    for (const star of bookStars) {
      expect(star.tagName).toBe("BUTTON");
      expect(star.className.split(/\s+/)).toContain("review-star");
      expect(star.textContent).toBe("★");
    }
    cleanup();

    // The collection surface: the same interactive class, the same rule.
    const collection = decodePublishedCollection({
      authorId: "curator-1",
      collectionId: "c1",
      pseudonym: "Книголюб",
      title: "Космос",
      description: "Про зорі та планети",
      bookIds: ["w-1"],
      reasons: ["бо космос"],
      ratingSum: 0,
      ratingCount: 0,
      hidden: false,
      reportCount: 0,
      items: [],
      publishedAt: 1,
    });
    if (collection === null) throw new Error("fixture must decode");
    const store = new InMemoryCollectionsStore();
    store.seed(collection);
    render(
      <CollectionDetailSheet
        collection={collection}
        profile={profile}
        collectionsStore={store}
        onClose={vi.fn()}
      />
    );

    const collectionStars = screen.getAllByRole("radio");
    expect(collectionStars).toHaveLength(5);
    for (const star of collectionStars) {
      expect(star.tagName).toBe("BUTTON");
      expect(star.className.split(/\s+/)).toContain("review-star");
      expect(star.textContent).toBe("★");
    }
    cleanup();

    // The TARGET grows, not the glyph: the 16 px star and its inherited page
    // font stay, while both minimum dimensions clear the 24 px floor.
    const rule = ruleFor(".review-stars-interactive .review-star");
    expect(
      Number(rule.match(/min-width:\s*(\d+)px/)?.[1] ?? 0)
    ).toBeGreaterThanOrEqual(24);
    expect(
      Number(rule.match(/min-height:\s*(\d+)px/)?.[1] ?? 0)
    ).toBeGreaterThanOrEqual(24);
    expect(rule).toMatch(/font:\s*inherit/);
    expect(ruleFor(".review-star")).toMatch(/font-size:\s*16px/);
  });
});
