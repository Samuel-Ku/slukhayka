import { useEffect, useState, type CSSProperties } from "react";
import type { AudioEngine } from "../player/audioEngine";
import type { EngineState } from "../player/engine";
import { useTranslate } from "../i18n/locale";
import { useOnline } from "../offline/status";
import { formatClock } from "./playerExtras";
import { composePlayPauseLabel, chapterLabelFor } from "./playPauseLabel";

export function MiniPlayer({
  engine,
  onExpand,
  placement = "compact",
  workTitle,
  title,
  bookTitle,
  work,
  lastPlayed,
  chapters: chaptersProp,
}: {
  engine: AudioEngine;
  onExpand: () => void;
  /** #1236 — the full-width strip, or the leading column under the rail. */
  placement?: "compact" | "bottom" | "rail";
  workTitle?: string;
  title?: string;
  bookTitle?: string;
  work?: string;
  lastPlayed?: { title?: string } | null;
  chapters?: { title: string }[] | null;
}) {
  const t = useTranslate();
  const online = useOnline();
  const [state, setState] = useState<EngineState>(engine.getState());
  useEffect(() => engine.subscribe(setState), [engine]);
  if (state.status === "idle") return null;
  const isPlaying = state.status === "playing";
  const resolvedWorkTitle =
    workTitle ?? title ?? bookTitle ?? work ?? lastPlayed?.title ?? undefined;
  const chapters =
    chaptersProp ??
    (typeof engine.chaptersOf === "function" ? engine.chaptersOf() : []);
  const chapterLabel = chapterLabelFor(
    chapters[state.chapterIndex]?.title,
    state.chapterIndex,
    (n) => t("chapter", { n })
  );
  const transportLabel = composePlayPauseLabel(
    isPlaying ? t("miniPause") : t("miniPlay"),
    resolvedWorkTitle,
    chapterLabel
  );
  const placementStyle: CSSProperties =
    placement === "rail"
      ? {
          position: "static",
          width: "100%",
          marginTop: "auto",
          background: "var(--surface)",
          borderTop: "1px solid var(--line)",
          padding: "8px 10px",
          display: "flex",
          alignItems: "center",
          gap: 8,
        }
      : placement === "bottom"
        ? {
            position: "static",
            margin: "0 8px 8px",
            background: "var(--surface)",
            border: "1px solid var(--line)",
            borderRadius: 12,
            padding: "8px 12px",
            display: "flex",
            alignItems: "center",
            gap: 12,
          }
        : {
            position: "static",
            margin: "0 8px 8px",
            background: "var(--surface)",
            border: "1px solid var(--line)",
            borderRadius: 12,
            padding: "8px 12px",
            display: "flex",
            alignItems: "center",
            gap: 12,
          };
  return (
    <div
      className={`mini-player mini-player-${placement}`}
      style={placementStyle}
    >
      {/* #1689 — the ONLY door to the full player is a real button: Tab reaches
          it, Enter/Space open it, and a screen reader announces the ACTION
          instead of a bare chapter string. The strip used to be a click-only
          <div>, so keyboard and screen-reader listeners were locked out. */}
      <button
        type="button"
        className="mini-player-expand"
        onClick={onExpand}
        aria-label={t("miniOpenPlayer")}
        style={{
          flex: 1,
          display: "flex",
          alignItems: "center",
          gap: 8,
          background: "none",
          border: "none",
          color: "inherit",
          padding: 0,
          textAlign: "left",
          fontSize: 14,
          whiteSpace: "nowrap",
          overflow: "hidden",
          textOverflow: "ellipsis",
        }}
      >
        <span
          style={{
            overflow: "hidden",
            textOverflow: "ellipsis",
          }}
        >
          {t("miniChapter", {
            n: state.chapterIndex + 1,
            // The ONE playback-time formatter: the mini strip and the full
            // player must never disagree about where the listener is.
            time: formatClock(state.positionSeconds),
          })}
          {!online && <span className="offline-chip">{t("offline")}</span>}
        </span>
      </button>
      <button
        type="button"
        className="mini-transport"
        aria-label={transportLabel}
        onClick={() => (isPlaying ? engine.pause() : engine.play())}
        style={{
          background: "var(--accent)",
          color: "var(--accent-contrast)",
          border: "none",
          borderRadius: 999,
        }}
      >
        {isPlaying ? "⏸" : "▶"}
      </button>
      <button
        type="button"
        className="mini-transport"
        aria-label={t("miniSeekForward")}
        onClick={() => engine.skip(15)}
        style={{ background: "none", border: "none", color: "var(--fg-dim)" }}
      >
        +15s
      </button>
    </div>
  );
}
