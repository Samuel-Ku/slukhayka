// @vitest-environment jsdom
/**
 * #1841 (slk-20261129-f87f77) — the first language choice declares itself a
 * modal dialog, so it must hold the keyboard focus: Tab/Shift+Tab wrap inside
 * and a focus that escapes behind it is pulled back. The question is
 * TERMINAL (D3): Escape neither closes it nor answers it — only an explicit
 * button does.
 */
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { FirstLanguageChoiceSheet } from "./FirstLanguageChoiceSheet";
import { setUiLocale } from "../i18n/locale";

beforeEach(() => {
  setUiLocale("uk");
});

afterEach(() => {
  cleanup();
});

function renderSheet() {
  const onAnswer = vi.fn();
  render(
    <FirstLanguageChoiceSheet languages={["uk", "en"]} onAnswer={onAnswer} />
  );
  return {
    dialog: screen.getByRole("dialog", {
      name: "Якими мовами показувати книжки?",
    }),
    onAnswer,
  };
}

const controlsOf = (dialog: HTMLElement): HTMLElement[] =>
  Array.from(
    dialog.querySelectorAll<HTMLElement>(
      'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])'
    )
  ).filter((element) => !element.hasAttribute("disabled"));

describe("the first language choice is a keyboard-contained terminal modal", () => {
  it("AC-1: wraps Tab and Shift+Tab inside the sheet and never lets focus fall behind it", () => {
    const { dialog } = renderSheet();
    const controls = controlsOf(dialog);
    const first = controls[0];
    const last = controls[controls.length - 1];

    last.focus();
    fireEvent.keyDown(document, { key: "Tab" });
    expect(document.activeElement).toBe(first);

    first.focus();
    fireEvent.keyDown(document, { key: "Tab", shiftKey: true });
    expect(document.activeElement).toBe(last);

    // A focus that escaped to the page behind is pulled back inside.
    const behind = document.createElement("button");
    behind.textContent = "behind";
    document.body.appendChild(behind);
    try {
      behind.focus();
      expect(dialog.contains(document.activeElement)).toBe(false);
      fireEvent.keyDown(document, { key: "Tab" });
      expect(dialog.contains(document.activeElement)).toBe(true);
    } finally {
      behind.remove();
    }
  });

  it("AC-3: Escape neither closes the sheet nor answers the question", () => {
    const { dialog, onAnswer } = renderSheet();
    fireEvent.keyDown(document, { key: "Escape" });
    expect(onAnswer).not.toHaveBeenCalled();
    expect(screen.getByRole("dialog")).toBe(dialog);
    expect(dialog.contains(document.activeElement)).toBe(true);
  });
});
