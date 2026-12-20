// Tiny DOM construction helpers — enough to build the UI without a framework.

import { icon } from "./icons";
import type { IconName } from "./icons";
import { haptic, selectionFx } from "./fx";

type Child = Node | string | null | undefined | false;

export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  attrs: Record<string, string> = {},
  children: Child[] = [],
): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === "class") node.className = v;
    else node.setAttribute(k, v);
  }
  for (const c of children) {
    if (c === null || c === undefined || c === false) continue;
    node.appendChild(typeof c === "string" ? document.createTextNode(c) : c);
  }
  return node;
}

export function clear(node: HTMLElement): void {
  while (node.firstChild) node.removeChild(node.firstChild);
}

/** A button with text + click handler. */
export function btn(text: string, onClick: () => void, cls = "btn", title = ""): HTMLButtonElement {
  const b = el("button", title ? { class: cls, title } : { class: cls }, [text]);
  // A destructive button (`.btn.danger`, Android DangerButton) commits with the Reject haptic.
  const danger = cls.split(" ").includes("danger");
  b.addEventListener("click", danger ? () => { haptic("Reject"); onClick(); } : onClick);
  return b;
}

// ---------- Component consolidation (GUI_DESIGN.md §4, GUI review §5.4) ----------
// One control per job; Android twins in Components.kt. Typed arrow glyphs and emoji never
// appear in button labels — the icon carries the meaning (pinned by ComponentLintTest).
// `.btn` is the tonal secondary button; `.btn.primary` filled; `.btn.text` text;
// `.btn.danger` outlined error (destructive only).

/** A button with an icon and a text label (icon leading unless `trailing`). */
export function iconTextButton(name: IconName, text: string, onClick: () => void, cls = "btn",
  trailing = false): HTMLButtonElement {
  const ic = icon(name, 18);
  const b = el("button", { class: cls + " icon-text" }, trailing ? [el("span", {}, [text]), ic] : [ic, el("span", {}, [text])]);
  b.addEventListener("click", onClick);
  return b;
}

/** `‹ Prev` — the icon carries the direction. */
export function prevButton(onClick: () => void, label = "Prev", cls = "btn"): HTMLButtonElement {
  return iconTextButton("chevronLeft", label, onClick, cls);
}

/** `Next ›` — the icon carries the direction. */
export function nextButton(onClick: () => void, label = "Next", cls = "btn"): HTMLButtonElement {
  return iconTextButton("chevronRight", label, onClick, cls, true);
}

/** Filled Play / Stop with the play / stop icon (no typed ▶ ■). */
export function playStopButton(playing: boolean, onClick: () => void, playLabel = "Play", stopLabel = "Stop",
  cls = "btn primary"): HTMLButtonElement {
  return iconTextButton(playing ? "stop" : "play", playing ? stopLabel : playLabel, onClick, cls);
}

/** An action that plays / starts something (Start challenge, Replay, Generate). */
export function playActionButton(text: string, onClick: () => void, cls = "btn primary"): HTMLButtonElement {
  return iconTextButton("play", text, onClick, cls);
}

/** A picker button: `Value ⌄` with a chevron icon (never a typed ▾). */
export function pickerButton(text: string, onClick: () => void, cls = "btn"): HTMLButtonElement {
  return iconTextButton("chevronDown", text, onClick, cls, true);
}

/** Icon-only stepper / command button with aria-label + title. */
export function stepButton(name: IconName, label: string, onClick: () => void, disabled = false,
  cls = "btn"): HTMLButtonElement {
  const b = el("button", { class: cls + " icon-only", "aria-label": label, title: label }, [icon(name, 18)]);
  b.disabled = disabled;
  b.addEventListener("click", onClick);
  return b;
}

/** Filter chip for pick-many: a leading check when on. */
export function checkChip(label: string, selected: boolean, onClick: () => void): HTMLButtonElement {
  const b = el("button", { class: selected ? "chip selected check-chip" : "chip check-chip", "aria-pressed": String(selected) },
    selected ? [icon("check", 14), label] : [label]);
  // Selection colour tween (100 ms) only when this chip just turned on.
  selectionFx(b, `check:${label}`, selected ? "on" : "off");
  if (!selected) b.classList.remove("fx-sel");
  b.addEventListener("click", () => { haptic("Tick"); onClick(); });
  return b;
}

/** Choice chips in a FIXED grid (pick 1 of 5–12): `columns` equal cells per row, so every
 *  option keeps its position (no reflowing chip row). Android twin: ChoiceGrid. */
export function choiceGrid<T>(
  options: readonly { value: T; label: string }[],
  columns: number,
  isSelected: (v: T) => boolean,
  onSelect: (v: T) => void,
): HTMLElement {
  const grid = el("div", { class: "choice-grid", style: `grid-template-columns:repeat(${columns},minmax(0,1fr))` });
  for (const opt of options) {
    const b = el("button", { class: isSelected(opt.value) ? "chip selected" : "chip" }, [opt.label]);
    b.addEventListener("click", () => onSelect(opt.value));
    grid.appendChild(b);
  }
  return grid;
}

/** Press-and-hold threshold for a long press (GUI review §4.1), the same 450 ms the
 *  drum grid's long-press-to-clear uses. */
export const PRESS_HOLD_MS = 450;

/**
 * Give `target` a tap action and a long-press action. A press held still for
 * PRESS_HOLD_MS fires `onLong` and swallows the click that follows; a shorter press is a
 * normal click → `onTap`. The context menu (right-click, touch-hold callout) is
 * suppressed. Keyboard: Enter / Space = tap (the native button click), Shift+Enter =
 * long press. Mirrors Compose `combinedClickable(onClick, onLongClick)`.
 */
export function pressable(target: HTMLElement, onTap: () => void, onLong: () => void): void {
  let timer = 0;
  let fired = false;
  let sx = 0;
  let sy = 0;
  const cancel = (): void => { if (timer !== 0) { window.clearTimeout(timer); timer = 0; } };
  target.addEventListener("pointerdown", (e) => {
    if (e.button !== 0) return;
    fired = false; sx = e.clientX; sy = e.clientY;
    cancel();
    timer = window.setTimeout(() => { timer = 0; fired = true; haptic("LongPress"); onLong(); }, PRESS_HOLD_MS);
  });
  // A finger that slides off (a scroll) is not a hold.
  target.addEventListener("pointermove", (e) => {
    if (timer !== 0 && Math.hypot(e.clientX - sx, e.clientY - sy) > 10) cancel();
  });
  target.addEventListener("pointerup", cancel);
  target.addEventListener("pointercancel", cancel);
  target.addEventListener("pointerleave", cancel);
  target.addEventListener("contextmenu", (e) => { e.preventDefault(); });
  target.addEventListener("click", (e) => {
    if (fired) { fired = false; e.preventDefault(); return; }
    onTap();
  });
  target.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && e.shiftKey) { e.preventDefault(); e.stopPropagation(); haptic("LongPress"); onLong(); }
  });
}

/** A single-choice segmented control. */
export function segmented<T extends string>(
  options: { value: T; label: string }[],
  selected: T,
  onSelect: (v: T) => void,
  full = true,
): HTMLElement {
  const row = el("div", { class: full ? "seg full" : "seg" });
  const slot = "seg:" + options.map((o) => o.value).join(",");
  for (const opt of options) {
    const b = el("button", { class: opt.value === selected ? "selected" : "" }, [opt.label]);
    // Selection colour tween (100 ms) on the segment that just became selected.
    if (opt.value === selected) selectionFx(b, slot, selected);
    b.addEventListener("click", () => { if (opt.value !== selected) haptic("Tick"); onSelect(opt.value); });
    row.appendChild(b);
  }
  return row;
}

/** A wrapping row of filter chips. */
export function chipRow<T>(
  options: { value: T; label: string }[],
  isSelected: (v: T) => boolean,
  onSelect: (v: T) => void,
): HTMLElement {
  const row = el("div", { class: "chip-row" });
  for (const opt of options) {
    const b = el("button", { class: isSelected(opt.value) ? "chip selected" : "chip" }, [opt.label]);
    b.addEventListener("click", () => { haptic("Tick"); onSelect(opt.value); });
    row.appendChild(b);
  }
  return row;
}

/** A labeled slider that reports its live value. Hovering + mouse wheel
 *  nudges the value by one step (or 1 % of the range for fine-step sliders).
 *  `live` fires UNTHROTTLED on every movement — full re-renders stay deferred
 *  while the pointer is down, so pass it to keep a value label current mid-drag. */
export function slider(min: number, max: number, value: number, onInput: (v: number) => void, step = 1,
  live?: (v: number) => void): HTMLInputElement {
  const s = el("input", { type: "range", min: String(min), max: String(max), step: String(step), value: String(value) });
  // Throttle to one state update per animation frame: a drag fires "input" per
  // pixel, and each update triggers a full re-render pass upstream.
  let raf = 0;
  s.addEventListener("input", () => {
    live?.(parseFloat(s.value));
    if (raf) return;
    raf = requestAnimationFrame(() => { raf = 0; onInput(parseFloat(s.value)); });
  });
  // Always deliver the final value on release.
  s.addEventListener("change", () => {
    if (raf) { cancelAnimationFrame(raf); raf = 0; }
    onInput(parseFloat(s.value));
  });
  // Wheel on hover nudges by one step (fine-step sliders move 1% of the range).
  s.addEventListener("wheel", (e) => {
    e.preventDefault();
    e.stopPropagation();
    const nudge = Math.max(step, (max - min) / 100);
    const v = Math.min(Math.max(parseFloat(s.value) + (e.deltaY < 0 ? nudge : -nudge), min), max);
    s.value = String(v);
    live?.(v);
    onInput(v);
  }, { passive: false });
  return s;
}

/** A slider COUPLED to a value label: `fmt(v)` renders the label text, which
 *  updates LIVE while dragging (the app's full re-renders are press-deferred),
 *  and DOUBLE-CLICKING the label prompts for a typed value. Place `label` and
 *  `input` wherever the layout needs them. */
export function valueSlider(
  fmt: (v: number) => string, min: number, max: number, value: number,
  onInput: (v: number) => void, step = 1,
): { label: HTMLElement; input: HTMLInputElement } {
  const label = el("span", { title: "double-click to type a value" }, [fmt(value)]);
  const input = slider(min, max, value, onInput, step, (v) => { label.textContent = fmt(v); });
  label.addEventListener("dblclick", () => {
    const raw = window.prompt("Value:", input.value);
    if (raw === null) return;
    const n = parseFloat(raw.replace(",", "."));
    if (Number.isNaN(n)) return;
    const v = Math.min(Math.max(n, min), max);
    input.value = String(v);
    label.textContent = fmt(v);
    onInput(v);
  });
  return { label, input };
}

/** A toggle switch with a label + optional sub-text. */
export function switchRow(label: string, sub: string | null, checked: boolean, onChange: (v: boolean) => void): HTMLElement {
  const input = el("input", { type: "checkbox" });
  input.checked = checked;
  input.addEventListener("change", () => onChange(input.checked));
  const sw = el("label", { class: "switch" }, [input, el("span", { class: "track" }), el("span", { class: "thumb" })]);
  const text = el("div", { class: "switch-text" }, [el("div", {}, [label]), sub ? el("div", { class: "sub" }, [sub]) : null]);
  return el("div", { class: "switch-row" }, [text, sw]);
}

/** A compact inline on/off: label then a switch (for a toolbar row; full settings use switchRow). */
export function inlineSwitch(label: string, checked: boolean, onChange: (v: boolean) => void): HTMLElement {
  const input = el("input", { type: "checkbox", "aria-label": label });
  input.checked = checked;
  input.addEventListener("change", () => onChange(input.checked));
  const sw = el("label", { class: "switch" }, [input, el("span", { class: "track" }), el("span", { class: "thumb" })]);
  return el("div", { class: "inline-switch", style: "display:inline-flex;align-items:center;gap:6px" }, [el("span", {}, [label]), sw]);
}

export function labelSm(text: string): HTMLElement {
  return el("span", { class: "label-sm" }, [text]);
}

/** A song list row: the "Title — Artist" text is a link that opens a YouTube search
 *  (default, new tab); a Spotify glyph opens the same query on Spotify (alternative);
 *  plus a copy button that puts "Title — Artist" on the clipboard so you can search
 *  yourself. `extra` is appended to the label (e.g. " (key A)"). */
/** A song row for surfaces where ▶ means "the app plays audio" (Theory tab,
 *  Workout curriculum): the title is plain text and the two search links are
 *  explicitly labelled, so nothing here looks like an in-app play button. */
export function externalSongRow(title: string, artist: string, extra = ""): HTMLElement {
  const label = artist ? `${title} — ${artist}${extra}` : `${title}${extra}`;
  const q = encodeURIComponent(`${title} ${artist}`.trim());
  const link = (text: string, href: string, colour: string) => el("a", {
    href, target: "_blank", rel: "noopener", class: "btn text",
    style: `padding:0 6px;min-width:0;font-size:12px;color:${colour};text-decoration:none;font-weight:600`,
  }, [text]);
  return el("div", { style: "display:flex;align-items:center;gap:6px;font-size:14px;padding:2px 0;flex-wrap:wrap" }, [
    el("span", { style: "flex:1;min-width:140px" }, [`🔗  ${label}`]),
    link("YouTube", `https://www.youtube.com/results?search_query=${q}`, "#FF0000"),
    link("Spotify", `https://open.spotify.com/search/${q}`, "#1DB954"),
  ]);
}

export function songLinkRow(title: string, artist: string, extra = ""): HTMLElement {
  const label = `${title} — ${artist}${extra}`;
  const q = encodeURIComponent(`${title} ${artist}`);
  const link = el("a", {
    href: `https://www.youtube.com/results?search_query=${q}`,
    target: "_blank",
    rel: "noopener",
    style: "flex:1;color:inherit;text-decoration:none;cursor:pointer",
    title: "Search on YouTube",
  }, [`▶  ${label}`]);
  // Spotify alternative — search the same query on open.spotify.com.
  const spotify = el("a", {
    href: `https://open.spotify.com/search/${q}`,
    target: "_blank",
    rel: "noopener",
    class: "btn text",
    style: "padding:0 6px;min-width:0;color:#1DB954;text-decoration:none;font-weight:700",
    title: "Search on Spotify",
  }, ["♫"]);
  spotify.addEventListener("click", (e) => e.stopPropagation());
  const copy = el("button", { class: "btn text", style: "padding:0 6px;min-width:0", title: "Copy" }, ["⧉"]);
  copy.addEventListener("click", (e) => {
    e.preventDefault();
    e.stopPropagation();
    navigator.clipboard?.writeText(label);
    const prev = copy.textContent;
    copy.textContent = "✓";
    setTimeout(() => { copy.textContent = prev; }, 900);
  });
  return el("div", { style: "display:flex;align-items:center;gap:6px;font-size:14px;padding:2px 0" }, [link, spotify, copy]);
}

// ---------- Shared app bar (GUI_DESIGN.md §3.2; Android twin: AppBar in Components.kt) ----------

/** One app-bar icon action. `label` is the aria-label + tooltip, and the row text when
 *  the action spills into the ⋮ overflow. */
export interface AppBarAction {
  readonly icon: IconName;
  readonly label: string;
  readonly onClick: () => void;
  /** Greyed tap (default true). A long-press action stays live while disabled. */
  readonly enabled?: boolean;
  /** Optional secondary action on long-press / right-click (Drums: Undo → Redo). */
  readonly onLongClick?: () => void;
}

/** One ⋮ overflow row (also a context-chip menu row). */
export interface AppBarMenuItem {
  readonly label: string;
  readonly onClick: () => void;
  /** Greyed, non-clickable row (default true). */
  readonly enabled?: boolean;
}

/** At most this many icon actions sit in the bar; the rest move into ⋮. */
export const APP_BAR_MAX_ACTIONS = 3;

export interface AppBarOptions {
  readonly title: string;
  /** The one piece of state the user always wants (e.g. `Q 3/10 · 2 right`). */
  readonly chip?: string | null;
  /** When non-empty the chip becomes a button (with ▾) opening these rows — e.g.
   *  Drums' beat-name chip: Load / Save / Rename. */
  readonly chipMenu?: readonly AppBarMenuItem[];
  readonly actions?: readonly AppBarAction[];
  readonly overflow?: readonly AppBarMenuItem[];
  /** A compact in-bar control (e.g. Drums' Beat|Blocks pill), placed after the chip. */
  readonly middle?: HTMLElement | null;
  /** Show the global Guitar/Cavaco chip + settings gear (default true). Off only on
   *  screens tied to one instrument (cavaquinho Progressions, the guitar CAGED trainer). */
  readonly instrumentSwitch?: boolean;
}

/** What every app bar needs for the global controls: the instrument, a one-tap switch to
 *  the other one, and Settings opened OVER the current screen. Registered once by the
 *  shell (ui.ts), so no screen has to wire it. Mirror of Android LocalGlobalBar. */
export interface GlobalBarHooks {
  readonly isCavaco: () => boolean;
  readonly toggleInstrument: () => void;
  readonly openSettings: () => void;
}
let globalBar: GlobalBarHooks | null = null;
export function setGlobalBarHooks(h: GlobalBarHooks | null): void { globalBar = h; }

/** The instrument and its one-tap switch, for a place that is not a header (the ear
 *  challenge's "More tools" fold). Null before the shell registers the hooks. */
export function globalBarInstrument(): { cavaco: boolean; toggle: () => void } | null {
  const g = globalBar;
  return g ? { cavaco: g.isCavaco(), toggle: () => g.toggleInstrument() } : null;
}

/** The Guitar/Cavaco chip (tap = switch, applied at once) and the settings gear. Sized
 *  for the 6 Dec screen headers (.tool-topbar): a 32 px chip and a 34 px round gear (the
 *  .tune-btn look), so no header gets taller. `showChip` false = the gear alone. */
export function globalBarControls(showChip = true): HTMLElement[] {
  const g = globalBar;
  if (!g) return [];
  const cavaco = g.isCavaco();
  const chip = el("button", {
    class: "instrument-chip" + (cavaco ? " cavaco" : ""),
    title: cavaco ? "Switch to guitar" : "Switch to cavaquinho",
    "aria-label": cavaco ? "Cavaquinho - switch to guitar" : "Guitar - switch to cavaquinho",
  }, [cavaco ? "Cavaco ⇄" : "Guitar ⇄"]);
  chip.addEventListener("click", () => g.toggleInstrument());
  const gear = el("button", { class: "tune-btn", "aria-label": "Settings", title: "Settings" }, [icon("gear", 18)]);
  gear.addEventListener("click", () => g.openSettings());
  return showChip ? [chip, gear] : [gear];
}

/** An icon-only button with aria-label + title (the app-bar action look). */
export function iconBtn(name: IconName, label: string, onClick: () => void): HTMLButtonElement {
  const b = el("button", { class: "app-bar-btn", "aria-label": label, title: label }, [icon(name, 20)]);
  b.addEventListener("click", onClick);
  return b;
}

/** Open a dropdown of `items` under `anchor` (a backdrop closes it). `alignLeft`
 *  hangs it from the anchor's left edge instead of its right. */
export function openMenuAt(anchor: HTMLElement, items: readonly AppBarMenuItem[], alignLeft = false): void {
  const r = anchor.getBoundingClientRect();
  const backdrop = el("div", { class: "ctx-backdrop" });
  const side = alignLeft
    ? `left:${Math.max(4, Math.round(r.left))}px`
    : `right:${Math.max(4, Math.round(window.innerWidth - r.right))}px`;
  const list = el("div", { class: "ctx-menu", role: "menu", style: `top:${Math.round(r.bottom + 4)}px;${side}` });
  const close = (): void => { backdrop.remove(); };
  for (const m of items) {
    const enabled = m.enabled ?? true;
    const item = el("div", {
      class: enabled ? "ctx-item" : "ctx-item disabled", role: "menuitem", tabindex: enabled ? "0" : "-1",
    }, [m.label]);
    if (enabled) {
      const run = (e: Event): void => { e.stopPropagation(); close(); m.onClick(); };
      item.addEventListener("click", run);
      item.addEventListener("keydown", (e) => { if (e.key === "Enter" || e.key === " ") run(e); });
    }
    list.appendChild(item);
  }
  // Presses inside the menu must not reach the backdrop's dismiss.
  list.addEventListener("pointerdown", (e) => { e.stopPropagation(); });
  backdrop.addEventListener("pointerdown", close);
  backdrop.addEventListener("contextmenu", (e) => { e.preventDefault(); close(); });
  backdrop.appendChild(list);
  document.body.appendChild(backdrop);
}

/** An app-bar action button: plain tap, plus an optional long-press (500 ms) or
 *  right-click secondary action. */
function actionBtn(a: AppBarAction): HTMLButtonElement {
  const enabled = a.enabled ?? true;
  const long = a.onLongClick;
  if (!long) {
    const b = iconBtn(a.icon, a.label, a.onClick);
    b.disabled = !enabled;
    return b;
  }
  const b = el("button", {
    class: enabled ? "app-bar-btn" : "app-bar-btn dim", "aria-label": a.label, title: a.label,
  }, [icon(a.icon, 20)]);
  let timer: number | undefined;
  let fired = false;
  b.addEventListener("pointerdown", () => {
    fired = false;
    timer = window.setTimeout(() => { fired = true; timer = undefined; long(); }, 500);
  });
  const cancel = (): void => { if (timer !== undefined) { clearTimeout(timer); timer = undefined; } };
  b.addEventListener("pointerup", cancel);
  b.addEventListener("pointerleave", cancel);
  b.addEventListener("pointercancel", cancel);
  b.addEventListener("click", () => { if (!fired && enabled) a.onClick(); fired = false; });
  b.addEventListener("contextmenu", (e) => { e.preventDefault(); cancel(); if (!fired) long(); fired = false; });
  return b;
}

/**
 * The one app bar every full-screen tool uses: title (sentence case, text colour —
 * never ALL-CAPS, never the act colour), an optional context chip, an optional middle
 * control, then at most APP_BAR_MAX_ACTIONS icon actions and a ⋮ overflow holding
 * `overflow` plus any actions past the limit. No Back button: browser Back / Escape
 * and the tab bar own navigation (GUI_DESIGN.md §3.3). 48 px tall (40 px on a short
 * landscape viewport, via CSS) — a minimum, so large text still fits.
 */
export function appBar(o: AppBarOptions): HTMLElement {
  const actions = o.actions ?? [];
  const shown = actions.slice(0, APP_BAR_MAX_ACTIONS);
  const menu: AppBarMenuItem[] = [
    ...actions.slice(APP_BAR_MAX_ACTIONS).map((a) => ({ label: a.label, onClick: a.onClick, enabled: a.enabled ?? true })),
    ...(o.overflow ?? []),
  ];
  const bar = el("div", { class: "app-bar" }, [el("h1", { class: "app-bar-title" }, [o.title])]);
  const chipMenu = o.chipMenu ?? [];
  if (o.chip && chipMenu.length > 0) {
    const chip = el("button", { class: "app-bar-chip app-bar-chip-btn", title: o.chip }, [o.chip, icon("chevronDown", 16)]);
    chip.addEventListener("click", () => openMenuAt(chip, chipMenu, true));
    bar.appendChild(chip);
  } else if (o.chip) {
    bar.appendChild(el("span", { class: "app-bar-chip" }, [o.chip]));
  }
  if (o.middle) bar.appendChild(el("div", { class: "app-bar-middle" }, [o.middle]));
  else bar.appendChild(el("span", { class: "app-bar-spacer" }));
  if (o.instrumentSwitch !== false) for (const c of globalBarControls()) bar.appendChild(c);
  for (const a of shown) bar.appendChild(actionBtn(a));
  if (menu.length > 0) {
    const more = iconBtn("moreVert", "More options", () => openMenuAt(more, menu));
    bar.appendChild(more);
  }
  return bar;
}

/** Transient message floating above the content (position: fixed, so it takes no
 *  layout space and moves nothing); fades out on its own. Mirrors an Android Toast. */
export function showToast(text: string, ms = 3500): void {
  if (typeof document === "undefined") return;
  const t = document.createElement("div");
  t.className = "app-toast";
  t.setAttribute("role", "status");
  t.textContent = text;
  document.body.appendChild(t);
  window.setTimeout(() => { t.classList.add("out"); }, ms);
  window.setTimeout(() => { t.remove(); }, ms + 400);
}
