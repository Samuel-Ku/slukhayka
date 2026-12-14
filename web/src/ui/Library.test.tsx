// @vitest-environment jsdom
/**
 * #584 W1.2 — the Медіатека screen: honest counters, the status trilogy,
 * canonical empty states, and the three-level deletion whose confirmation
 * quotes the exact scope and whose verdict writes a tombstone.
 */
import "fake-indexeddb/auto";
import { IDBFactory } from "fake-indexeddb";
import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { DomainStore } from "../local/domain";
import { EditionLinkStore } from "../local/editionLinks";
import type { LocalListeningStateSnapshot } from "../player/localState";
import type { ListenerDatabase } from "../local/listeningState";
import { setUiLocale } from "../i18n/locale";
import { Library } from "./Library";
import { DeleteBookSheet } from "./DeleteBookSheet";

class MemoryListeningStore implements Pick<
  ListenerDatabase,
  "allSnapshots" | "clearSnapshot"
> {
  private rows = new Map<string, LocalListeningStateSnapshot>();
  constructor(initial: LocalListeningStateSnapshot[] = []) {
    for (const snapshot of initial) this.rows.set(snapshot.editionId, snapshot);
  }
  async allSnapshots(): Promise<LocalListeningStateSnapshot[]> {
    return [...this.rows.values()];
  }
  async clearSnapshot(editionId: string): Promise<void> {
    this.rows.delete(editionId);
  }
  has(editionId: string): boolean {
    return this.rows.has(editionId);
  }
}

/** The SectionHeader counter's real number (ADR-0014: or nothing). */
function counterOf(): string | null {
  return (
    document
      .querySelector(".sec-head-count")
      ?.textContent?.replace("·", "")
      .trim() ?? null
  );
}

beforeEach(() => {
  // A fresh factory per test: the listener DB must never leak rows between tests.
  globalThis.indexedDB = new IDBFactory();
  setUiLocale("uk");
});

afterEach(() => {
  cleanup();
});

describe("Library", () => {
  it("renders an empty library with the canonical empty state", async () => {
    render(
      <Library
        domainStore={new DomainStore()}
        linkStore={new EditionLinkStore()}
        listening={new MemoryListeningStore()}
        pushAfterChange={vi.fn()}
      />
    );
    expect(await screen.findByText("Медіатека порожня")).toBeTruthy();
    expect(
      screen.getByRole("heading", { level: 1, name: "Медіатека" })
    ).toBeTruthy();
  });

  it("lists entries with honest counters, hairlines and no fabricated numbers", async () => {
    const domain = new DomainStore();
    const links = new EditionLinkStore();
    await domain.addLibraryEntry({
      title: "Трохи ненависті",
      author: "Артем Чех",
    });
    await domain.addLibraryEntry({ title: "Кобзар", author: "Тарас Шевченко" });
    await links.link({
      editionId: "ed-hate",
      mergeKey: "трохи ненависті|артем чех",
      narrator: "Диктор",
      language: "uk",
      durationSeconds: 200,
      chapterDurations: [100, 100],
    });
    render(
      <Library
        domainStore={domain}
        linkStore={links}
        listening={
          new MemoryListeningStore([
            {
              editionId: "ed-hate",
              chapterIndex: 1,
              positionSeconds: 50,
              isCompleted: false,
              preferredSpeed: null,
              lastPausedAtEpochMs: 900,
            },
          ])
        }
        pushAfterChange={vi.fn()}
      />
    );

    expect(await screen.findByText("Трохи ненависті")).toBeTruthy();
    expect(screen.getByText("Кобзар")).toBeTruthy();
    // The header counter is the real number of visible rows (ADR-0014).
    expect(counterOf()).toBe("2");
    // A real fraction renders as data; the untouched Work renders no hairline.
    expect(
      screen.getByText(/Трохи ненависті/).closest("li")!.innerHTML
    ).toContain("bookrow-progress");
    expect(screen.getByText(/Кобзар/).closest("li")!.innerHTML).not.toContain(
      "bookrow-progress"
    );
  });

  it("speaks the author, narration and real progress in one row name (#1690)", async () => {
    const domain = new DomainStore();
    const links = new EditionLinkStore();
    await domain.addLibraryEntry({
      title: "Трохи ненависті",
      author: "Артем Чех",
    });
    await links.link({
      editionId: "ed-hate",
      mergeKey: "трохи ненависті|артем чех",
      narrator: "Диктор",
      language: "uk",
      durationSeconds: 200,
      chapterDurations: [100, 100],
    });
    render(
      <Library
        domainStore={domain}
        linkStore={links}
        listening={
          new MemoryListeningStore([
            {
              editionId: "ed-hate",
              chapterIndex: 1,
              positionSeconds: 50,
              isCompleted: false,
              preferredSpeed: null,
              lastPausedAtEpochMs: 900,
            },
          ])
        }
        pushAfterChange={vi.fn()}
        onOpen={vi.fn()}
      />
    );

    await screen.findByText("Трохи ненависті");
    const open = screen.getByRole("button", {
      name: /Відкрити книгу: Трохи ненависті/,
    });
    const spoken = open.getAttribute("aria-label") ?? "";
    // The bare action label used to MASK the whole row; now it carries the
    // visible subtitle (author · narrator) and the REAL progress.
    expect(spoken).toContain("Артем Чех · Диктор");
    expect(spoken).toContain("Прослухано 75%");
    // The hairline is a progressbar, not aria-hidden chrome.
    const bar = open.querySelector('[role="progressbar"]');
    expect(bar).toBeTruthy();
    expect(bar!.getAttribute("aria-valuenow")).toBe("75");
    expect(bar!.getAttribute("aria-valuetext")).toBe("Прослухано 75%");
  });

  it("filters by the status trilogy and keeps the counter live", async () => {
    const user = userEvent.setup();
    const domain = new DomainStore();
    const links = new EditionLinkStore();
    await domain.addLibraryEntry({ title: "Слухана", author: "А" });
    await domain.addLibraryEntry({ title: "Нова", author: "Б" });
    await links.link({
      editionId: "ed1",
      mergeKey: "слухана|а",
      narrator: "",
      language: "",
      durationSeconds: null,
      chapterDurations: null,
    });
    render(
      <Library
        domainStore={domain}
        linkStore={links}
        listening={
          new MemoryListeningStore([
            {
              editionId: "ed1",
              chapterIndex: 0,
              positionSeconds: 10,
              isCompleted: false,
              preferredSpeed: null,
              lastPausedAtEpochMs: 5,
            },
          ])
        }
        pushAfterChange={vi.fn()}
      />
    );
    expect(await screen.findByText("Слухана")).toBeTruthy();

    await user.click(screen.getByRole("button", { name: "Нові" }));
    expect(screen.queryByText("Слухана")).toBeNull();
    expect(screen.getByText("Нова")).toBeTruthy();
    expect(counterOf()).toBe("1");

    await user.click(screen.getByRole("button", { name: "Слухаю" }));
    expect(screen.getByText("Слухана")).toBeTruthy();
    expect(screen.queryByText("Нова")).toBeNull();
  });

  it("an empty filter shows the honest empty row, not the empty-library state", async () => {
    const user = userEvent.setup();
    const domain = new DomainStore();
    await domain.addLibraryEntry({ title: "Книга", author: "А" });
    render(
      <Library
        domainStore={domain}
        linkStore={new EditionLinkStore()}
        listening={new MemoryListeningStore()}
        pushAfterChange={vi.fn()}
      />
    );
    expect(await screen.findByText("Книга")).toBeTruthy();
    await user.click(screen.getByRole("button", { name: "Завершені" }));
    expect(screen.getByText("У цьому фільтрі нічого.")).toBeTruthy();
  });

  it("tier 1 — «прибрати з медіатеки» cascades immediately from the options sheet", async () => {
    const user = userEvent.setup();
    const domain = new DomainStore();
    const links = new EditionLinkStore();
    const listening = new MemoryListeningStore([
      {
        editionId: "ed-del",
        chapterIndex: 0,
        positionSeconds: 10,
        isCompleted: false,
        preferredSpeed: null,
        lastPausedAtEpochMs: 7,
      },
    ]);
    const push = vi.fn(async () => undefined);
    await domain.addLibraryEntry({
      title: "Заяць",
      author: "Михайло Коцюбинський",
    });
    await links.link({
      editionId: "ed-del",
      mergeKey: "заяць|михайло коцюбинський",
      narrator: "",
      language: "",
      durationSeconds: null,
      chapterDurations: null,
    });

    render(
      <Library
        domainStore={domain}
        linkStore={links}
        listening={listening}
        pushAfterChange={push}
      />
    );
    expect(await screen.findByText("Заяць")).toBeTruthy();

    // Tier 1: the row's ⋮ action opens the options sheet (Android's flow).
    await user.click(
      screen.getByRole("button", { name: "Дії з книгою: Заяць" })
    );
    const sheet = screen.getByRole("dialog", { name: "Видалити «Заяць»" });
    expect(sheet).toBeTruthy();
    // The sheet names each tier's consequence before anything happens.
    expect(screen.getByText("Книга зникне зі списку.")).toBeTruthy();
    expect(
      screen.getByText(
        "Повністю видалить книгу і всі її дані. Дію не можна скасувати."
      )
    ).toBeTruthy();
    // No downloads on web (the platform ledger) — the downloads tier is absent.
    expect(screen.queryByText(/завантажену копію/i)).toBeNull();

    await user.click(
      screen.getByRole("button", { name: /Прибрати «Заяць» з медіатеки/ })
    );

    await waitFor(() => expect(screen.queryByText("Заяць")).toBeNull());
    const relationship = await domain.relationshipOf(
      "заяць|михайло коцюбинський"
    );
    expect(relationship?.state).toBe("tombstone");
    expect(listening.has("ed-del")).toBe(false);
    expect(await links.linksFor("заяць|михайло коцюбинський")).toEqual([]);
    expect(push).toHaveBeenCalledWith("заяць|михайло коцюбинський");
    expect(
      await screen.findByText(/«Заяць» видалено з Медіатеки\./)
    ).toBeTruthy();
  });

  it("tier 3 — «видалити та файли» requires the exact-scope confirmation", async () => {
    const user = userEvent.setup();
    const domain = new DomainStore();
    const links = new EditionLinkStore();
    const listening = new MemoryListeningStore();
    const push = vi.fn(async () => undefined);
    await domain.addLibraryEntry({
      title: "Заяць",
      author: "Михайло Коцюбинський",
    });
    await links.link({
      editionId: "ed-t3",
      mergeKey: "заяць|михайло коцюбинський",
      narrator: "",
      language: "",
      durationSeconds: null,
      chapterDurations: null,
    });
    // A synthetic downloaded copy: the tier-2 slot and the file-size wording
    // appear the moment downloads exist (the once-downloads-exist contract).
    const downloadsOf = () => ({
      fileCount: 12,
      bytes: 2.3 * 1024 * 1024 * 1024,
    });

    render(
      <Library
        domainStore={domain}
        linkStore={links}
        listening={listening}
        pushAfterChange={push}
        downloadsOf={downloadsOf}
      />
    );
    expect(await screen.findByText("Заяць")).toBeTruthy();

    await user.click(
      screen.getByRole("button", { name: "Дії з книгою: Заяць" })
    );
    // The downloads tier is real now.
    expect(screen.getByText(/Видалити завантажену копію «Заяць»/)).toBeTruthy();
    expect(
      screen.getByText("Книга зникне зі списку, файли на пристрої лишаться.")
    ).toBeTruthy();

    await user.click(
      screen.getByRole("button", {
        name: /Видалити «Заяць» та файли з пристрою/,
      })
    );
    // The exact-scope confirmation quotes count + size (ADR-0014).
    expect(screen.getByRole("alertdialog")).toBeTruthy();
    expect(
      screen.getByText(
        (_, node) =>
          node?.textContent ===
          "Буде видалено «Заяць» разом із прогресом і завантаженими файлами. Завантажені файли: 12 файлів (2,3 ГБ). Дію не можна скасувати."
      )
    ).toBeTruthy();

    await user.click(screen.getByRole("button", { name: "Видалити" }));
    await waitFor(() => expect(screen.queryByText("Заяць")).toBeNull());
    expect(
      (await domain.relationshipOf("заяць|михайло коцюбинський"))?.state
    ).toBe("tombstone");
    expect(push).toHaveBeenCalled();
  });

  it("the delete confirmation opens on the safe action, not the destructive one", async () => {
    const user = userEvent.setup();
    const domain = new DomainStore();
    const push = vi.fn(async () => undefined);
    await domain.addLibraryEntry({
      title: "Лісова пісня",
      author: "Леся Українка",
    });
    render(
      <Library
        domainStore={domain}
        linkStore={new EditionLinkStore()}
        listening={new MemoryListeningStore()}
        pushAfterChange={push}
      />
    );
    expect(await screen.findByText("Лісова пісня")).toBeTruthy();

    await user.click(
      screen.getByRole("button", { name: "Дії з книгою: Лісова пісня" })
    );
    await user.click(
      screen.getByRole("button", {
        name: /Видалити «Лісова пісня» та файли з пристрою/,
      })
    );

    // AC-1: the dialog opens on the safe target — its title or «Скасувати» —
    // and never on the destructive button.
    const safeTargets = [
      screen.getByRole("heading", { name: "Видалити «Лісова пісня»?" }),
      screen.getByRole("button", { name: "Скасувати" }),
    ];
    expect(safeTargets).toContain(document.activeElement);
    expect(document.activeElement).not.toBe(
      screen.getByRole("button", { name: "Видалити" })
    );

    // AC-2: one Enter on the safe target deletes nothing — the entry stays
    // and no tombstone is written.
    await user.keyboard("{Enter}");
    expect(screen.getByText("Лісова пісня")).toBeTruthy();
    expect(
      (await domain.relationshipOf("лісова пісня|леся українка"))?.state
    ).toBe("entry");
    expect(push).not.toHaveBeenCalled();
  });

  it("cancelling the confirmation deletes nothing and returns focus to the row", async () => {
    const user = userEvent.setup();
    const domain = new DomainStore();
    const push = vi.fn(async () => undefined);
    await domain.addLibraryEntry({
      title: "Лісова пісня",
      author: "Леся Українка",
    });
    render(
      <Library
        domainStore={domain}
        linkStore={new EditionLinkStore()}
        listening={new MemoryListeningStore()}
        pushAfterChange={push}
      />
    );
    expect(await screen.findByText("Лісова пісня")).toBeTruthy();

    await user.click(
      screen.getByRole("button", { name: "Дії з книгою: Лісова пісня" })
    );
    // The sheet's heading took focus when it opened.
    expect(document.activeElement?.textContent).toContain(
      "Видалити «Лісова пісня»"
    );
    await user.click(
      screen.getByRole("button", {
        name: /Видалити «Лісова пісня» та файли з пристрою/,
      })
    );
    // The dialog opens on the safe target (its title or «Скасувати»), never
    // on the destructive button.
    const safeTargets = [
      screen.getByRole("heading", { name: "Видалити «Лісова пісня»?" }),
      screen.getByRole("button", { name: "Скасувати" }),
    ];
    expect(safeTargets).toContain(document.activeElement);
    await user.click(screen.getByRole("button", { name: "Скасувати" }));

    expect(screen.queryByRole("alertdialog")).toBeNull();
    expect(screen.getByText("Лісова пісня")).toBeTruthy();
    // The focus-return contract: back to the ⋮ row that opened the flow.
    expect(document.activeElement?.getAttribute("aria-label")).toBe(
      "Дії з книгою: Лісова пісня"
    );
    const relationship = await domain.relationshipOf(
      "лісова пісня|леся українка"
    );
    expect(relationship?.state).toBe("entry");
    expect(push).not.toHaveBeenCalled();
  });
});

/**
 * #1841 (slk-20261129-f87f77) — «Видалити книгу» declares itself a modal
 * dialog: Tab/Shift+Tab stay inside and Escape is the web's Back. Escape only
 * dismisses — it must never pick a destructive tier.
 */
describe("the delete-everything confirmation is a keyboard-contained modal", () => {
  it("AC-1/AC-2: Tab wraps inside and Escape cancels without deleting", async () => {
    const user = userEvent.setup();
    const domain = new DomainStore();
    await domain.addLibraryEntry({
      title: "Лісова пісня",
      author: "Леся Українка",
    });
    render(
      <Library
        domainStore={domain}
        linkStore={new EditionLinkStore()}
        listening={new MemoryListeningStore()}
        pushAfterChange={vi.fn()}
      />
    );
    expect(await screen.findByText("Лісова пісня")).toBeTruthy();

    await user.click(
      screen.getByRole("button", { name: "Дії з книгою: Лісова пісня" })
    );
    await user.click(
      screen.getByRole("button", {
        name: /Видалити «Лісова пісня» та файли з пристрою/,
      })
    );
    const dialog = screen.getByRole("alertdialog");
    const controls = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])'
      )
    ).filter((element) => !element.hasAttribute("disabled"));
    const first = controls[0];
    const last = controls[controls.length - 1];

    // AC-1: Tab from the last control wraps to the first, Shift+Tab back.
    last.focus();
    fireEvent.keyDown(document, { key: "Tab" });
    expect(document.activeElement).toBe(first);
    first.focus();
    fireEvent.keyDown(document, { key: "Tab", shiftKey: true });
    expect(document.activeElement).toBe(last);

    // AC-2: Escape cancels — the book stays and no tombstone is written.
    fireEvent.keyDown(document, { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    expect(screen.getByText("Лісова пісня")).toBeTruthy();
    expect(
      (await domain.relationshipOf("лісова пісня|леся українка"))?.state
    ).toBe("entry");
  });
});

describe("the deletion options sheet is a keyboard-contained modal", () => {
  function renderSheet() {
    const onDismiss = vi.fn();
    const onRemoveFromLibrary = vi.fn();
    const onDeleteEverything = vi.fn();
    render(
      <DeleteBookSheet
        workTitle="Заяць"
        downloads={null}
        onRemoveFromLibrary={onRemoveFromLibrary}
        onDeleteEverything={onDeleteEverything}
        onDismiss={onDismiss}
      />
    );
    return {
      dialog: screen.getByRole("dialog", { name: "Видалити «Заяць»" }),
      onDismiss,
      onRemoveFromLibrary,
      onDeleteEverything,
    };
  }

  it("AC-1: wraps Tab and Shift+Tab inside the sheet", () => {
    const { dialog } = renderSheet();
    const controls = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])'
      )
    ).filter((element) => !element.hasAttribute("disabled"));
    const first = controls[0];
    const last = controls[controls.length - 1];

    last.focus();
    fireEvent.keyDown(document, { key: "Tab" });
    expect(document.activeElement).toBe(first);
    first.focus();
    fireEvent.keyDown(document, { key: "Tab", shiftKey: true });
    expect(document.activeElement).toBe(last);
  });

  it("AC-2: Escape dismisses and never picks a destructive tier", () => {
    const { onDismiss, onRemoveFromLibrary, onDeleteEverything } =
      renderSheet();
    fireEvent.keyDown(document, { key: "Escape" });
    expect(onDismiss).toHaveBeenCalledTimes(1);
    expect(onRemoveFromLibrary).not.toHaveBeenCalled();
    expect(onDeleteEverything).not.toHaveBeenCalled();
  });
});
