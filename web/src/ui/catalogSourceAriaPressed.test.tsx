// @vitest-environment jsdom
/**
 * #slk-20261202-5c8469 — source filter pills on web Огляд expose their
 * selected state via aria-pressed, mirroring the language filter pills.
 */
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import "fake-indexeddb/auto";
import { IDBFactory } from "fake-indexeddb";
import { api } from "../api/client";
import { setUiLocale } from "../i18n/locale";
import { Catalog } from "./Catalog";
import { resetSearchMemory } from "./searchMemory";

beforeEach(() => {
  globalThis.indexedDB = new IDBFactory();
  setUiLocale("uk");
  resetSearchMemory();
  vi.spyOn(api, "catalog").mockResolvedValue({ sections: [] });
  vi.spyOn(api, "workFeed").mockResolvedValue({ works: [] });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

describe("source filter pills aria-pressed", () => {
  it("announces the active source as pressed and moves with selection", async () => {
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);

    await waitFor(() =>
      expect(screen.getByRole("button", { name: "Усі джерела" })).toBeTruthy()
    );

    const allPill = screen.getByRole("button", { name: "Усі джерела" });
    expect(allPill.getAttribute("aria-pressed")).toBe("true");

    const sluhayPill = screen.getByRole("button", { name: "Sluhay" });
    expect(sluhayPill.getAttribute("aria-pressed")).toBe("false");

    const user = userEvent.setup();
    await user.click(sluhayPill);

    await waitFor(() =>
      expect(sluhayPill.getAttribute("aria-pressed")).toBe("true")
    );
    expect(allPill.getAttribute("aria-pressed")).toBe("false");
  });
});
