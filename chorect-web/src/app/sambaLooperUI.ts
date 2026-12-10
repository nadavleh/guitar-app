// Drum-machine screen, ported from app/.../SambaLooperScreen.kt. Layout (GUI
// review §3.4): app bar = title, beat-name chip (Load / Save / Rename), Beat|Blocks,
// Undo (long-press = Redo), ⋮ file operations; one line above the grid with the
// meter chip and the swing chip (each opens a small popover); the grid (tap = the
// current tool, long-press/right-click clears); "+ Track" and a one-line tool hint
// under it; the ONE tool row (Draw | Accent | Dynamics | Erase + the selected
// track's voices) pinned above the dock; Tap tempo and the click in the dock.

import { SambaLooperState, DrumTool } from "./sambaLooperState";
import { BlocksState } from "./blocksState";
import { EarTrainingState } from "./earTrainingState";
import { Colors } from "./theme";
import { el, btn, valueSlider, segmented, switchRow, labelSm, appBar, AppBarMenuItem, iconTextButton, stepButton } from "./dom";
import { icon } from "./icons";
import type { IconName } from "./icons";
import { haptic, reducedMotion } from "./fx";
import { transportDock, toneSheet } from "./transport";
import { AppState } from "./appState";
import {
  PercussionInstrument, PercussionPattern, PercussionMeter, voicesFor, voiceOf, BUILTIN_PATTERNS, STUDY_PATTERNS,
  PresetTrack, DIVISIONS, encodeBeatFile, decodeBeatFile, BuiltinPattern,
  encodePhraseFile, decodePhraseFile, SwingModel, SWING_MODEL_FORMULA,
} from "../theory";

/** Time signatures offered in the Time dropdown (beatsPerBar / beatUnit). */
const TIME_SIGNATURES: [number, number][] = [
  [2, 4], [3, 4], [4, 4], [5, 4], [6, 8], [3, 8], [12, 8], [2, 2],
];

const LONG_PRESS_MS = 450;

/** Meter chip label: "2 bars · 2/4 · 16ths" (mirrors Kotlin meterChipLabel). */
function meterChipLabel(m: PercussionMeter): string {
  const div = m.division === 4 ? "quarters" : m.division === 8 ? "8ths" : m.division === 16 ? "16ths"
    : m.division === 32 ? "32nds" : `1/${m.division}`;
  return `${m.bars} bar${m.bars === 1 ? "" : "s"} · ${m.beatsPerBar}/${m.beatUnit} · ${div}`;
}

/** One-line hint under the grid; changes with the tool (mirrors Kotlin toolHint). */
function toolHint(tool: DrumTool, voiceName: string | null): string {
  switch (tool) {
    case "draw": return voiceName !== null
      ? `Draw: tap a cell to place ${voiceName} · tap it again to clear · hold = clear`
      : "Draw: tap a cell to cycle its voices · hold or right-click = clear · tap a track name for its voices";
    case "accent": return "Accent: tap a hit to make it louder (teal ring) · tap again to undo";
    case "dynamics": return "Dynamics: tap a hit to cycle its volume 100 → 75 → 50 → 25 %";
    case "erase": return "Erase: tap any cell to clear it";
  }
}

/** Tool-row labels, in radio order (mirrors Kotlin DrumTool.entries). */
const TOOLS: readonly { readonly tool: DrumTool; readonly label: string }[] = [
  { tool: "draw", label: "Draw" }, { tool: "accent", label: "Accent" },
  { tool: "dynamics", label: "Dynamics" }, { tool: "erase", label: "Erase" },
];

const SWING_MODEL_OPTIONS: { value: SwingModel; label: string }[] = [
  { value: SwingModel.Default, label: "Default" }, { value: SwingModel.Hemiola, label: "Hemiola" },
  { value: SwingModel.Brazilian, label: "Brazilian" }, { value: SwingModel.Static, label: "Static" },
];

/** `[+] Label ⌄` — leading icon, label, trailing chevron (Android IconLabel with both). */
function addPickerButton(text: string, open: boolean, onClick: () => void, cls = "btn"): HTMLButtonElement {
  const b = el("button", { class: cls + " icon-text" }, [icon("add", 18), el("span", {}, [text]), icon(open ? "chevronUp" : "chevronDown", 18)]);
  b.addEventListener("click", onClick);
  return b;
}

/** Small icon-only row action (lists, grid headers); `destructive` adds the Reject haptic. */
function rowAction(name: IconName, label: string, onClick: () => void, destructive = false): HTMLButtonElement {
  const b = stepButton(name, label, () => undefined, false, "btn text");
  b.addEventListener("click", (e) => { e.stopPropagation(); if (destructive) haptic("Reject"); onClick(); });
  return b;
}

export class SambaLooperUI {
  /** Instrument id whose voice popup (overall + per-voice volume, Remove) is open. */
  private openVoiceMenu: string | null = null;
  private addMenuOpen = false;
  /** Whether the "＋ Opening ▾" picker (empty / from a preset track) is open. */
  private openingMenuOpen = false;
  /** Meter / swing chip popovers above the grid. */
  private meterPopOpen = false;
  private swingPopOpen = false;
  /** Gesture legend card (⋮ > Gesture help); hidden by default. */
  private legendShown = false;
  /** Shared lane scroll position, preserved across the full re-renders. */
  private laneScrollLeft = 0;
  /** Beats side-panel scroll position, preserved across the full re-renders
   *  (playback rebuilds the DOM every slot — without this the panel snaps to top). */
  private sideScrollTop = 0;
  /** The single active outside-tap popup closer (never stacked). */
  private outsideCloser: ((e: Event) => void) | null = null;
  private toneSheetOpen = false;
  /** Track index currently being drag-reordered, or null. */
  private dragIndex: number | null = null;
  /** Which section the drag started in (drops only land in the same section). */
  private dragFromOpening = false;
  /** Whether the notes editor under the beat header is open. */
  private notesOpen = false;
  /** Caret position + last-edit time of the notes editor (focus survives rebuilds). */
  private notesCaret = 0;
  private lastNotesEditMs = 0;

  /** Which view the screen shows: the step-grid Beat editor or the phrase Blocks. */
  private viewMode: "beat" | "blocks" = "beat";
  /** Blocks: cell whose phrase palette is open (tap a block cell to pick). */
  private blockPick: { track: number; col: number } | null = null;
  /** In-flight drag of a block phrase cell (drag to reorder within its track). */
  private blockDrag: { track: number; col: number } | null = null;
  private blockLoadOpen = false;
  private blockMergeOpen = false;
  private blockAddOpen = false;
  /** Blocks: render each cell's phrase as a mini 16-step grid (Grid toggle). */
  private blockMiniGrid = true;   // show the big beat-grid-style phrase preview by default

  // ---- rectangle select + copy/paste of strikes (web only) ----
  // The rubber-band itself is app-level (ui.ts setupMarquee): it draws anywhere
  // on the screen and reports its rect here; only grid cells (elements tagged
  // with data-sect/data-track/data-slot) are actually selected. More selectable
  // element kinds can join later by tagging themselves the same way.
  /** The selected rectangle (inclusive), or null. */
  private selRect: { inOpening: boolean; t0: number; t1: number; s0: number; s1: number } | null = null;
  /** The cell a tap just edited ("o|l:instId:slot"): its next render plays the place pop. */
  private pendingPop: string | null = null;
  /** Cell the mouse is currently over — the Ctrl+V paste anchor. */
  private hoverCell: { track: number; slot: number; inOpening: boolean } | null = null;
  /** Copied region (rows × slots of raw cell values). */
  private cellClipboard: (number | null)[][] | null = null;
  /** In-flight left-drag of the current selection (item 2). `base` is the grid
   *  snapshot at drag start; `delta` is the current horizontal shift in slots. */
  private moveDrag: { base: PercussionPattern; rect: { inOpening: boolean; t0: number; t1: number; s0: number; s1: number }; startSlot: number; delta: number; moved: boolean } | null = null;
  /** Right-click context menu over the selection (Copy/Cut/Paste), or null. */
  private cellMenu: { x: number; y: number; track: number; slot: number; inOpening: boolean } | null = null;
  /** Right-click menu on a track name (Delete track), or null. */
  private trackMenu: { x: number; y: number; instId: string; inOpening: boolean } | null = null;

  /** True if (track, slot) lies inside the current selection rectangle. */
  private cellInSelection(track: number, slot: number, inOpening: boolean): boolean {
    const r = this.selRect;
    return r !== null && r.inOpening === inOpening &&
      track >= r.t0 && track <= r.t1 && slot >= r.s0 && slot <= r.s1;
  }
  /** Finalize an in-flight selection drag: commit the horizontal move, or (when
   *  it never moved — a plain click on the selection) just deselect. Called by the
   *  cell's own pointerup and, as a safety net, by a document-level pointerup in
   *  ui.ts for drags that end off the grid. */
  finishMoveDrag(): void {
    const md = this.moveDrag;
    if (!md) return;
    this.moveDrag = null;
    if (md.moved && md.delta !== 0) {
      this.samba.commitSelectionMove(md.rect.inOpening, md.base, md.rect, md.delta);
      this.selRect = { inOpening: md.rect.inOpening, t0: md.rect.t0, t1: md.rect.t1, s0: md.rect.s0 + md.delta, s1: md.rect.s1 + md.delta };
    } else {
      this.selRect = null;   // a plain click on the selection deselects it (item 3)
    }
    this.rerender();
  }

  /** Live marquee update from ui.ts: select the grid cells intersecting the
   *  viewport rect. If the rect spans both grids, the section holding most of
   *  the hits wins (a selection is rectangular within ONE section). */
  marqueeSelect(rect: { left: number; top: number; right: number; bottom: number }): void {
    const hits = Array.from(document.querySelectorAll<HTMLElement>(".drum-cell[data-slot]"))
      .map((elm) => ({ elm, r: elm.getBoundingClientRect() }))
      .filter(({ r }) => r.right > rect.left && r.left < rect.right && r.bottom > rect.top && r.top < rect.bottom)
      .map(({ elm }) => ({ sect: elm.dataset.sect!, track: Number(elm.dataset.track), slot: Number(elm.dataset.slot) }));
    if (hits.length === 0) {
      if (this.selRect) { this.selRect = null; this.rerender(); }
      return;
    }
    const openingHits = hits.filter((h) => h.sect === "o").length;
    const inOpening = openingHits > hits.length / 2;
    const sel = hits.filter((h) => (h.sect === "o") === inOpening);
    const next = {
      inOpening,
      t0: Math.min(...sel.map((h) => h.track)), t1: Math.max(...sel.map((h) => h.track)),
      s0: Math.min(...sel.map((h) => h.slot)), s1: Math.max(...sel.map((h) => h.slot)),
    };
    const cur = this.selRect;
    if (!cur || cur.inOpening !== next.inOpening || cur.t0 !== next.t0 || cur.t1 !== next.t1 || cur.s0 !== next.s0 || cur.s1 !== next.s1) {
      this.selRect = next;
      this.rerender();
    }
  }

  /** A plain right-click (no drag) on a grid cell clears it (classic behavior).
   *  Returns false when the element isn't a grid cell (native menu proceeds). */
  rightClickCell(elm: HTMLElement): boolean {
    const { sect, track, slot } = elm.dataset;
    if (sect === undefined || track === undefined || slot === undefined) return false;
    const inOpening = sect === "o";
    const pat = inOpening ? this.samba.opening : this.samba.pattern;
    const inst = pat?.instruments[Number(track)];
    if (!pat || !inst) return false;
    this.selRect = null;
    this.samba.editOpening(inOpening);
    this.samba.clearCell(inst, Number(slot));
    return true;
  }

  /** Ctrl+C: copy the selected rectangle. False = no selection (let native copy run). */
  copySelection(): boolean {
    const r = this.selRect;
    if (!r) return false;
    const pat = r.inOpening ? this.samba.opening : this.samba.pattern;
    if (!pat) return false;
    const rows: (number | null)[][] = [];
    for (let t = r.t0; t <= Math.min(r.t1, pat.instruments.length - 1); t++) {
      const inst = pat.instruments[t];
      const row: (number | null)[] = [];
      for (let s = r.s0; s <= Math.min(r.s1, pat.slots - 1); s++) row.push(pat.grid.get(inst.id)![s]);
      rows.push(row);
    }
    this.cellClipboard = rows;
    return rows.length > 0;
  }

  /** Ctrl+X: copy the selection, then blank it. False = nothing selected. */
  cutSelection(): boolean {
    const r = this.selRect;
    if (!this.copySelection()) return false;
    if (r) this.samba.clearRegion(r.inOpening, r.t0, r.t1, r.s0, r.s1);
    this.selRect = null;
    this.rerender();
    return true;
  }

  /** Delete / Backspace: blank the selected rectangle (no clipboard write, unlike
   *  Cut) and drop the selection. False = nothing selected, so the key falls through. */
  deleteSelection(): boolean {
    const r = this.selRect;
    if (!r) return false;
    this.samba.clearRegion(r.inOpening, r.t0, r.t1, r.s0, r.s1);
    this.selRect = null;
    this.rerender();
    return true;
  }

  /** Ctrl+V: paste the copied region anchored at the hovered cell. */
  pasteAtHover(): boolean {
    const h = this.hoverCell, cb = this.cellClipboard;
    if (!h || !cb) return false;
    this.samba.editOpening(h.inOpening);
    this.samba.pasteCells(h.track, h.slot, cb);
    return true;
  }

  /** Right-click on a grid cell (no drag): if it's inside the selection, open the
   *  Copy/Cut/Paste menu at the cursor; otherwise clear that single cell (classic).
   *  Returns true when it handled the click (suppress the native menu). */
  rightClickCellOrMenu(elm: HTMLElement, x: number, y: number): boolean {
    const { sect, track, slot } = elm.dataset;
    if (sect === undefined || track === undefined || slot === undefined) return false;
    const inOpening = sect === "o";
    if (this.cellInSelection(Number(track), Number(slot), inOpening)) {
      this.cellMenu = { x, y, track: Number(track), slot: Number(slot), inOpening };
      this.trackMenu = null;
      this.rerender();
      return true;
    }
    return this.rightClickCell(elm);
  }

  /** A floating menu at (x, y) with a full-screen backdrop that dismisses it. */
  private floatingMenu(x: number, y: number, items: { label: string; danger?: boolean; disabled?: boolean; onClick: () => void }[]): HTMLElement {
    const backdrop = el("div", { class: "ctx-backdrop" });
    const menu = el("div", { class: "ctx-menu", style: `left:${x}px;top:${y}px` });
    for (const it of items) {
      const item = el("div", { class: "ctx-item" + (it.danger ? " danger" : "") + (it.disabled ? " disabled" : "") }, [it.label]);
      if (!it.disabled) item.addEventListener("click", (e) => { e.stopPropagation(); it.onClick(); });
      menu.appendChild(item);
    }
    const dismiss = () => { this.cellMenu = null; this.trackMenu = null; this.rerender(); };
    backdrop.addEventListener("pointerdown", dismiss);
    backdrop.addEventListener("contextmenu", (e) => { e.preventDefault(); dismiss(); });
    backdrop.appendChild(menu);
    return backdrop;
  }

  /** Copy / Cut / Paste menu shown when right-clicking inside a cell selection. */
  private buildCellMenu(): HTMLElement {
    const m = this.cellMenu!;
    return this.floatingMenu(m.x, m.y, [
      { label: "Copy", onClick: () => { this.copySelection(); this.cellMenu = null; this.rerender(); } },
      { label: "Cut", onClick: () => { this.cellMenu = null; this.cutSelection(); } },
      { label: "Paste", disabled: this.cellClipboard === null, onClick: () => {
          this.hoverCell = { track: m.track, slot: m.slot, inOpening: m.inOpening };
          this.pasteAtHover();
          this.cellMenu = null;
          this.rerender();
        } },
    ]);
  }

  /** Track-name menu (item 6): Delete track, without deleting on the click itself. */
  private buildTrackMenu(): HTMLElement {
    const m = this.trackMenu!;
    return this.floatingMenu(m.x, m.y, [
      { label: "Delete track", danger: true, onClick: () => {
          haptic("Reject");
          const s = this.samba;
          s.editOpening(m.inOpening);
          const inst = s.editPattern.instruments.find((i) => i.id === m.instId);
          if (inst) s.removeInstrument(inst);
          this.trackMenu = null;
          this.rerender();
        } },
    ]);
  }

  constructor(
    private samba: SambaLooperState,
    private blocks: BlocksState,
    private state: AppState,
    private ear: EarTrainingState,
  ) {}

  render(container: HTMLElement): void {
    const s = this.samba;
    const screen = el("div", { class: "tool-screen" });

    // Shared app bar (GUI review §3.4): [Beat | Blocks] in the middle slot, the beat
    // (or block) name chip opening Load / Save / Rename, Undo (long-press = Redo) and
    // a ⋮ of file operations. No Back button: leaving (browser Back / tab bar) stops
    // both loops in App.renderInner.
    const modeSwitch = segmented<"beat" | "blocks">(
      [{ value: "beat", label: "Beat" }, { value: "blocks", label: "Blocks" }],
      this.viewMode,
      (v) => {
        this.viewMode = v;
        if (v === "beat") this.blocks.stop(); else this.samba.stop();
        this.rerender();
      },
    );
    if (this.viewMode === "blocks") {
      const b = this.blocks;
      screen.appendChild(appBar({
        title: "Drums",
        chip: b.block.name,
        chipMenu: [
          { label: "Load block…", onClick: () => { this.blockLoadOpen = true; this.blockMergeOpen = false; this.blockAddOpen = false; this.rerender(); } },
          { label: "Save block", onClick: () => b.saveCurrent() },
          { label: "Rename…", onClick: () => {
            const raw = window.prompt("Block name:", b.block.name);
            if (raw !== null && raw.trim()) b.rename(raw.trim());
          } },
        ],
        middle: modeSwitch,
        actions: [{
          icon: "grid", label: this.blockMiniGrid ? "Hide phrase grids" : "Show phrase grids",
          onClick: () => { this.blockMiniGrid = !this.blockMiniGrid; this.rerender(); },
        }],
        overflow: [
          { label: "Export block…", onClick: () => this.exportBlock() },
          { label: "Import…", onClick: () => this.importBeat() },
          { label: "Clear block", onClick: () => { this.blockPick = null; b.clear(); } },
        ],
      }));
    } else {
      const name = s.loadedName;
      const chipMenu: AppBarMenuItem[] = [
        { label: "Load…", onClick: () => this.revealBeatList() },
        { label: "Save…", onClick: () => this.saveBeatAs(name ?? "") },
        { label: "Rename…", enabled: name !== null, onClick: () => this.renameBeat() },
      ];
      screen.appendChild(appBar({
        title: "Drums",
        chip: name ?? "Untitled beat",
        chipMenu,
        middle: modeSwitch,
        actions: [{
          icon: "undo", label: "Undo (long-press: Redo)", enabled: s.canUndo,
          onClick: () => s.undo(), onLongClick: () => s.redo(),
        }],
        overflow: [
          { label: "Save as…", onClick: () => this.saveBeatAs("") },
          { label: "Export beat…", onClick: () => this.exportBeat() },
          { label: "Export audio (WAV)…", onClick: () => this.openWavExport() },
          { label: "Import…", onClick: () => this.importBeat() },
          { label: "Clear cells", onClick: () => s.clearAll() },
          { label: "Remove all tracks", onClick: () => s.removeAllTracks() },
          { label: s.beatNotes || this.notesOpen ? "Hide notes" : "Notes", onClick: () => { this.notesOpen = !this.notesOpen; this.rerender(); } },
          { label: this.legendShown ? "Hide gesture help" : "Gesture help", onClick: () => { this.legendShown = !this.legendShown; this.rerender(); } },
        ],
      }));
    }

    if (this.viewMode === "blocks") {
      const body = el("div", { class: "et-scroll" });
      body.appendChild(this.blocksBody());
      screen.appendChild(el("div", { class: "drum-main" }, [body]));
      screen.appendChild(transportDock({
        playing: this.blocks.isPlaying,
        onPlayStop: () => this.blocks.toggle(),
        bpm: this.blocks.bpm,
        onBpm: (v) => this.blocks.setBpm(v),
        inlineBpm: true,
        toneLabel: this.state.sound,
        onTone: () => { this.toneSheetOpen = true; this.rerender(); },
        // Transport functions live in the dock (GUI review §3.4).
        chips: [
          { label: "Click", on: this.blocks.metronomeOn, onClick: () => { this.blocks.toggleMetronome(); this.rerender(); } },
          { label: "Count-in", on: this.blocks.countIn, onClick: () => { this.blocks.toggleCountIn(); this.rerender(); },
            title: "play a 2-beat count (16th ticks) before the loop starts" },
        ],
      }));
      container.appendChild(screen);
      if (this.toneSheetOpen) container.appendChild(toneSheet(this.state, this.ear, () => { this.toneSheetOpen = false; this.rerender(); }));
      return;
    }

    // Main row: the scrolling pattern editor + a constantly-open, scrollable
    // beats side panel (grooves / study / saved — replaces the Load… popup).
    const body = el("div", { class: "et-scroll" });
    body.appendChild(this.patternSection());
    screen.appendChild(el("div", { class: "drum-main" }, [body, this.beatSidebar()]));

    // The ONE tool row (Draw | Accent | Dynamics | Erase + the selected track's
    // voices) — pinned above the transport dock so it stays visible while the grid scrolls.
    const selInst = s.editPattern.instruments.find((i) => i.id === s.selectedTrackId) ?? null;
    screen.appendChild(this.toolRow(selInst));

    // Transport dock (Signal move #2): BPM lives here now — samba reads `bpm`
    // live every slot (see SambaLooperState.start()), so no restart is needed
    // when it changes, unlike the Ear progression loop.
    screen.appendChild(transportDock({
      playing: s.isPlaying,
      onPlayStop: () => { if (s.isPlaying) s.stop(); else s.start(); },
      bpm: s.bpm,
      onBpm: (v) => s.setBpm(v),
      inlineBpm: true,
      // Master fader: one output level for the step editor, Blocks and the click.
      volume: s.masterVolume,
      onVolume: (v) => s.setMasterVolume(v),
      toneLabel: this.state.sound,
      onTone: () => { this.toneSheetOpen = true; this.rerender(); },
      // Transport functions live in the dock (GUI review §3.4): Tap tempo + the click.
      chips: [
        { label: "Tap", on: null, onClick: () => s.tapTempo(), title: "tap along; the tempo follows" },
        { label: "Click", on: s.metronomeOn, onClick: () => { s.toggleMetronome(); this.rerender(); },
          title: "metronome click over the loop (higher on each bar's 1)" },
      ],
    }));

    container.appendChild(screen);
    if (this.toneSheetOpen) container.appendChild(toneSheet(this.state, this.ear, () => { this.toneSheetOpen = false; this.rerender(); }));
    if (this.cellMenu) container.appendChild(this.buildCellMenu());
    if (this.trackMenu) container.appendChild(this.buildTrackMenu());

    // Restore the side panel's scroll position (rebuilt fresh on every rerender).
    const side = screen.querySelector<HTMLElement>(".drum-side");
    if (side) side.scrollTop = this.sideScrollTop;

    // Keep all step lanes scrolled together (fixed-size cells scroll horizontally
    // so they stay a consistent size regardless of viewport width).
    const lanes = Array.from(screen.querySelectorAll<HTMLElement>(".drum-cells"));
    for (const lane of lanes) {
      lane.scrollLeft = this.laneScrollLeft;
      lane.addEventListener("scroll", () => {
        this.laneScrollLeft = lane.scrollLeft;
        for (const other of lanes) if (other !== lane && other.scrollLeft !== lane.scrollLeft) other.scrollLeft = lane.scrollLeft;
      });
    }
    // Auto-follow the playhead while playing: center the sounding column.
    if (s.isPlaying && lanes.length) {
      const ph = lanes[0].querySelector<HTMLElement>(".drum-cell.playhead");
      if (ph) {
        const target = Math.max(ph.offsetLeft - lanes[0].clientWidth / 2, 0);
        this.laneScrollLeft = target;
        for (const lane of lanes) lane.scrollLeft = target;
      }
    }

    // Close any open popup when the next tap lands outside a popup (so you don't
    // have to tap the same trigger again). A SINGLE tracked listener — re-renders
    // while a popup is open must not stack additional listeners.
    if (this.outsideCloser) {
      document.removeEventListener("pointerdown", this.outsideCloser, true);
      this.outsideCloser = null;
    }
    if (this.openVoiceMenu !== null || this.addMenuOpen || this.openingMenuOpen || this.meterPopOpen || this.swingPopOpen) {
      const onDoc = (e: Event) => {
        if (!(e.target as HTMLElement).closest(".drum-voice-pop, .drum-load-pop")) {
          document.removeEventListener("pointerdown", onDoc, true);
          if (this.outsideCloser === onDoc) this.outsideCloser = null;
          this.openVoiceMenu = null; this.addMenuOpen = false; this.openingMenuOpen = false;
          this.meterPopOpen = false; this.swingPopOpen = false;
          this.rerender();
        }
      };
      this.outsideCloser = onDoc;
      setTimeout(() => { if (this.outsideCloser === onDoc) document.addEventListener("pointerdown", onDoc, true); }, 0);
    }
  }

  private rerender(): void { (this.samba as unknown as { deps: { onChange: () => void } }).deps.onChange(); }

  /** Ask for a beat name (empty / reserved characters rejected); null = cancelled. */
  private askBeatName(title: string, initial: string): string | null {
    const raw = window.prompt(title, initial);
    if (raw === null) return null;
    const n = raw.trim();
    if (!n || [..."=;|,"].some((ch) => n.includes(ch))) {
      window.alert("A beat name can't be empty or contain = ; | ,");
      return null;
    }
    return n;
  }

  /** Beat chip > Save… and ⋮ > Save as…: save the current beat under a name. */
  private saveBeatAs(initial: string): void {
    const n = this.askBeatName("Save beat as:", initial);
    if (n !== null) this.samba.saveCurrent(n);
  }

  /** Beat chip > Rename…: save under the new name and drop the old saved copy
   *  (a built-in groove's name stays in the list). */
  private renameBeat(): void {
    const s = this.samba;
    const old = s.loadedName;
    const n = this.askBeatName("Rename beat:", old ?? "");
    if (n === null) return;
    if (old !== null && old !== n && s.savedPatterns().has(old)) s.deleteSaved(old);
    s.saveCurrent(n);
  }

  /** Beat chip > Load…: the beats list is the constantly-open side panel on the web —
   *  scroll it to the top and flash it. */
  private revealBeatList(): void {
    const side = document.querySelector<HTMLElement>(".drum-side");
    if (!side) return;
    side.scrollTop = 0;
    this.sideScrollTop = 0;
    side.classList.remove("flash");
    void side.offsetWidth;   // restart the CSS animation
    side.classList.add("flash");

  }

  /** Toggle play/stop for the ACTIVE view (blocks vs beat) — used by the spacebar
   *  shortcut so it never starts the beat looper while the Blocks view is showing. */
  togglePlay(): void {
    if (this.viewMode === "blocks") this.blocks.toggle();
    else if (this.samba.isPlaying) this.samba.stop();
    else this.samba.start();
  }

  /** Per-tick playhead repaint: toggle ONLY the `.playhead` class on the existing
   *  grid cells — no DOM rebuild — so mouse-wheel / touch scrolling stays smooth
   *  while the loop plays. Structural changes still go through a full rerender(). */
  paintPlayhead(): void {
    const s = this.samba;
    const cells = document.querySelectorAll<HTMLElement>(".drum-cell[data-slot]");
    cells.forEach((c) => {
      const inOpening = c.dataset.sect === "o";
      const ti = parseInt(c.dataset.track ?? "-1", 10);
      const slot = parseInt(c.dataset.slot ?? "-1", 10);
      const pat = inOpening ? s.opening : s.pattern;
      const inst = pat?.instruments[ti];
      const on = !!inst && s.isPlaying && s.playingOpening === inOpening && s.playheadSlotFor(inst) === slot;
      c.classList.toggle("playhead", on);
    });
  }

  // ---------- PATTERN section ----------

  private patternSection(): HTMLElement {
    const s = this.samba;
    const wrap = el("div", {});

    // Notes editor: free text saved + exported with the beat, auto-shown when the
    // loaded beat carries notes. Typing writes state silently (no rebuild), and a
    // rebuild mid-typing (e.g. the playhead) restores focus + caret.
    if (this.notesOpen || s.beatNotes) {
      const ta = el("textarea", { class: "drum-notes", placeholder: "Notes for this beat — saved and exported with it", rows: "3" }) as HTMLTextAreaElement;
      ta.value = s.beatNotes;
      ta.addEventListener("input", () => {
        s.beatNotes = ta.value;
        this.notesCaret = ta.selectionStart;
        this.lastNotesEditMs = Date.now();
      });
      wrap.appendChild(ta);
      if (Date.now() - this.lastNotesEditMs < 3000) {
        setTimeout(() => {
          if (document.activeElement === document.body && ta.isConnected) {
            ta.focus();
            ta.setSelectionRange(this.notesCaret, this.notesCaret);
          }
        }, 0);
      }
    }

    // Meter + swing chips: the two most important hidden facts, on one line above
    // the grid; each opens a small popover (GUI review §3.4).
    wrap.appendChild(this.meterSwingLine());

    // Gesture legend card (⋮ > Gesture help), dismissible.
    if (this.legendShown) {
      const closeBtn = el("button", { class: "tune-btn", "aria-label": "Dismiss" }, [icon("close", 16)]);
      closeBtn.addEventListener("click", () => { this.legendShown = false; this.rerender(); });
      const legendLine = (head: string, rest: string) => el("div", { class: "et-muted", style: "line-height:1.5" }, [
        el("b", { style: "color:var(--text-primary)" }, [head]), rest,
      ]);
      wrap.appendChild(el("div", { class: "et-card drum-legend", style: `background:var(--surface2)` }, [
        el("div", { class: "row", style: "align-items:flex-start" }, [
          el("div", { style: "flex:1" }, [
            legendLine("Draw:  ", "tap a cell = cycle its voice; with a track selected, pick a voice chip to place that voice · long-press (or right-click) = clear"),
            legendLine("Accent:  ", "tap a hit → it plays louder (teal ring)"),
            legendLine("Dynamics:  ", "tap a hit → its volume cycles 100 → 75 → 50 → 25 % (shown faded)"),
            legendLine("Erase:  ", "tap any cell → cleared"),
            legendLine("Copy strikes:  ", "right-click + drag to select a rectangle → Ctrl+C copies · hover a target cell → Ctrl+V pastes · Del clears the selection"),
            legendLine("Undo:  ", "Ctrl+Z · redo: Ctrl+Shift+Z / Ctrl+Y or long-press the Undo button"),
          ]),
          closeBtn,
        ]),
      ]));
    }
    wrap.appendChild(el("div", { class: "divider-line" }));

    // ---- grids: the opening (when present) sits ON TOP, separated from the
    // loop by a bold rule, so it reads as "played once, then the loop".
    const op = s.opening;
    if (op) {
      const removeBtn = iconTextButton("close", "Remove", () => s.removeOpening(), "btn text");
      removeBtn.title = "Remove opening";
      const minusB = btn("−", () => { s.editOpening(true); s.setBars(op.meter.bars - 1); });
      const plusB = btn("+", () => { s.editOpening(true); s.setBars(op.meter.bars + 1); });
      wrap.appendChild(el("div", { class: "drum-section-head opening" }, [
        el("span", { class: "drum-section-title" }, ["Opening — plays once"]),
        el("span", { class: "drum-setup-label", style: "margin-left:12px" }, ["Bars"]),
        minusB, el("span", { class: "drum-setup-val" }, [String(op.meter.bars)]), plusB,
        el("span", { style: "flex:1" }),
        removeBtn,
      ]));
      wrap.appendChild(this.countRow(op));
      op.instruments.forEach((inst, i) => wrap.appendChild(this.instrumentRow(inst, i, op, true)));
      wrap.appendChild(el("div", { class: "drum-caption" }, [op.meter.describe()]));
      // Bold divider between the opening and the loop.
      wrap.appendChild(el("div", { class: "drum-opening-divider" }));
      wrap.appendChild(el("div", { class: "drum-section-head" }, [
        el("span", { class: "drum-section-title" }, ["Loop"]),
      ]));
    }
    const loop = s.pattern;
    wrap.appendChild(this.countRow(loop));
    loop.instruments.forEach((inst, i) => wrap.appendChild(this.instrumentRow(inst, i, loop, false)));
    if (loop.instruments.length === 0) {
      wrap.appendChild(el("div", { class: "et-muted", style: "margin:10px 0" }, [
        "Clean slate — add a track with the Track button below, or tap a groove / track preset in the side panel.",
      ]));
    }
    wrap.appendChild(el("div", { class: "drum-caption" }, [loop.meter.describe()]));

    // Under the grid: + Track, and the one-line hint that changes with the tool.
    wrap.appendChild(el("div", { class: "row", style: "gap:8px;margin-top:6px" }, [this.addInstrumentControl()]));
    const selInst = s.selectedInstrument();
    const voiceName = s.drawVoice !== null && selInst ? voiceOf(selInst, s.drawVoice).displayName : null;
    wrap.appendChild(el("div", { class: "drum-hint" }, [toolHint(s.tool, voiceName)]));

    return wrap;
  }

  /** Meter chip ("2 bars · 2/4 · 16ths ▾" → bars / time / division / Shift, plus
   *  "＋ Opening" when there is none) and swing chip ("Swing 35% ▾" → amount slider
   *  + model), one line above the grid. Mirrors Kotlin MeterSwingLine. */
  private meterSwingLine(): HTMLElement {
    const s = this.samba;
    const swingActive = s.meter.beatUnit === 4 && s.meter.division === 16;

    const meterWrap = el("div", { style: "position:relative" });
    meterWrap.appendChild(iconTextButton("chevronDown", meterChipLabel(s.meter), () => {
      this.meterPopOpen = !this.meterPopOpen; this.swingPopOpen = false; this.openingMenuOpen = false; this.rerender();
    }, "line-chip", true));
    if (this.meterPopOpen) {
      const pop = el("div", { class: "drum-load-pop line-pop" }, [
        el("div", { style: "font-weight:700;font-size:12px" }, [s.editingOpening ? "Opening meter" : "Loop meter"]),
        this.loopSetupControls(),
      ]);
      if (!s.opening) {
        // The opening (intro, plays once) renders as its own grid section above the
        // loop; start one empty or pre-filled with a preset chunk (entrada).
        const opWrap = el("div", { style: "position:relative" });
        opWrap.appendChild(addPickerButton("Opening", this.openingMenuOpen, () => {
          this.openingMenuOpen = !this.openingMenuOpen; this.rerender();
        }));
        if (this.openingMenuOpen) {
          const opPop = el("div", { class: "drum-load-pop" });
          const emptyRow = el("div", { class: "lrow" }, ["(empty opening)"]);
          emptyRow.addEventListener("click", () => { this.openingMenuOpen = false; this.meterPopOpen = false; s.addOpening(); });
          opPop.appendChild(emptyRow);
          opPop.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary);cursor:default;font-size:11px" }, ["From a preset track"]));
          for (const p of this.blocks.allPresets()) {
            const row = el("div", { class: "lrow" }, [icon("star", 14), p.label]);
            row.addEventListener("click", () => { this.openingMenuOpen = false; this.meterPopOpen = false; s.addOpeningFromPreset(p); });
            opPop.appendChild(row);
          }
          opWrap.appendChild(opPop);
        }
        pop.appendChild(el("div", { class: "divider-line" }));
        pop.appendChild(opWrap);
      }
      meterWrap.appendChild(pop);
    }

    const swingWrap = el("div", { style: "position:relative" });
    const swingToggle = (): void => { this.swingPopOpen = !this.swingPopOpen; this.meterPopOpen = false; this.rerender(); };
    swingWrap.appendChild(!swingActive
      ? btn("Swing –", swingToggle, "line-chip")
      : iconTextButton("chevronDown", s.swing === 0 ? "Swing off" : `Swing ${s.swing}%`, swingToggle, "line-chip", true));
    if (this.swingPopOpen) {
      // Brazilian 16th-note swing (0 = straight). Only meaningful on a 1/16 grid: it
      // keeps the 1st & 2nd 16ths on the grid and pulls the 3rd and (more so) the 4th
      // early. On any other division it does nothing, so the slider is disabled.
      const swingVS = valueSlider(
        (v) => (!swingActive ? "Swing: 1/16 grid only" : Math.round(v) === 0 ? "Swing: straight" : `Swing: ${Math.round(v)}% (16ths)`),
        0, 100, s.swing, (v) => s.setSwing(v));
      swingVS.input.disabled = !swingActive;
      const pop = el("div", { class: "drum-load-pop line-pop", style: "right:0;left:auto" }, [
        el("div", { class: "label-sm" }, [swingVS.label]), swingVS.input,
      ]);
      if (swingActive) {
        pop.appendChild(el("div", { class: "label-sm", style: "margin-top:6px" }, ["Swing model  ·  p = swing%/100"]));
        pop.appendChild(segmented<SwingModel>(SWING_MODEL_OPTIONS, s.swingModel, (m) => { s.setSwingModel(m); this.rerender(); }));
        pop.appendChild(el("div", { class: "mono", style: "font-size:11px;opacity:0.85;margin-top:4px" }, [SWING_MODEL_FORMULA[s.swingModel]]));
      }
      swingWrap.appendChild(pop);
    }
    return el("div", { class: "drum-meter-line" }, [meterWrap, el("span", { style: "flex:1" }), swingWrap]);
  }

  /** Bars stepper + time-signature / division dropdowns + loop-translate control. */
  private loopSetupControls(): HTMLElement {
    const s = this.samba;
    const m = s.meter;

    // Bars −/+ stepper
    const minus = btn("−", () => s.setBars(m.bars - 1));
    if (m.bars <= 1) minus.disabled = true;
    const plus = btn("+", () => s.setBars(m.bars + 1));
    if (m.bars >= 8) plus.disabled = true;
    const bars = el("div", { class: "drum-setup-item" }, [
      el("span", { class: "drum-setup-label" }, ["Bars"]),
      minus, el("span", { class: "drum-setup-val" }, [String(m.bars)]), plus,
    ]);

    // Time-signature dropdown
    const timeSel = el("select", { class: "drum-select" }) as HTMLSelectElement;
    for (const [b, u] of TIME_SIGNATURES) {
      const opt = el("option", { value: `${b}/${u}` }, [`${b}/${u}`]) as HTMLOptionElement;
      if (b === m.beatsPerBar && u === m.beatUnit) opt.selected = true;
      timeSel.appendChild(opt);
    }
    timeSel.addEventListener("change", () => {
      const [b, u] = timeSel.value.split("/").map((x) => parseInt(x, 10));
      s.setTimeSignature(b, u);
    });
    const time = el("div", { class: "drum-setup-item" }, [
      el("span", { class: "drum-setup-label" }, ["Time"]), timeSel,
    ]);

    // Division dropdown (only divisions that are multiples of the current beat unit)
    const divSel = el("select", { class: "drum-select" }) as HTMLSelectElement;
    for (const d of DIVISIONS.filter((x) => x % m.beatUnit === 0)) {
      const opt = el("option", { value: String(d) }, [`1/${d}`]) as HTMLOptionElement;
      if (d === m.division) opt.selected = true;
      divSel.appendChild(opt);
    }
    divSel.addEventListener("change", () => s.setDivision(parseInt(divSel.value, 10)));
    const division = el("div", { class: "drum-setup-item" }, [
      el("span", { class: "drum-setup-label" }, ["Note"]), divSel,
    ]);

    // Shift (translate) control: ◀ / ▶ / numeric + Go. With a track selected it
    // rotates THAT row alone — the label names it so the scope is never a guess.
    const shiftInput = el("input", { type: "text", value: "1", class: "drum-shift-input" }) as HTMLInputElement;
    shiftInput.addEventListener("input", () => {
      shiftInput.value = shiftInput.value.replace(/[^0-9-]/g, "").slice(0, 3);
    });
    const selInst = s.selectedInstrument();
    const shift = el("div", { class: "drum-setup-item" }, [
      el("span", { class: "drum-setup-label" }, [selInst ? `Shift · ${selInst.displayName}` : "Shift"]),
      stepButton("chevronLeft", "Shift left", () => s.translate(-1)),
      stepButton("chevronRight", "Shift right", () => s.translate(1)),
      shiftInput,
      btn("Go", () => { const n = parseInt(shiftInput.value, 10); if (!Number.isNaN(n)) s.translate(n); }),
    ]);

    return el("div", { class: "drum-setup-row" }, [bars, time, division, shift]);
  }

  /** Count row above a grid: "1 e & a  2 e & a …" aligned with the step cells
   *  (rendered as a non-interactive cells lane so it scroll-syncs with them). */
  private countRow(pat: PercussionPattern): HTMLElement {
    const { slotsPerBeat, slotsPerBar, beatsPerBar } = pat.meter;
    const perBeat = Math.max(slotsPerBeat, 1);
    const sub16 = ["", "e", "&", "a"];
    const lane = el("div", { class: "drum-cells count-lane" });
    for (let slot = 0; slot < pat.slots; slot++) {
      const pos = slot % perBeat;
      const label = pos === 0
        ? String((Math.floor(slot / perBeat) % beatsPerBar) + 1)
        : perBeat === 4 ? sub16[pos]
        : perBeat === 2 ? "&"
        : "·";
      lane.appendChild(el("div", { class: pos === 0 ? "drum-cell count beat" : "drum-cell count" }, [label]));
      if ((slot + 1) % slotsPerBeat === 0 && slot !== pat.slots - 1) {
        const isBar = (slot + 1) % slotsPerBar === 0;
        lane.appendChild(el("div", { class: isBar ? "drum-div bar" : "drum-div", style: "opacity:0" }));
      }
    }
    return el("div", { class: "drum-row count-row" }, [el("div", { class: "drum-label" }), lane]);
  }

  /** Instrument row of the given pattern section (loop or opening): name label
   *  (tap → select track / voice palette) + Mute/Solo + its step cells. Any
   *  interaction first makes its section the edit target. */
  private instrumentRow(inst: PercussionInstrument, index: number, pat: PercussionPattern, inOpening: boolean): HTMLElement {
    const s = this.samba;
    const audible = s.isAudible(inst);

    const selected = s.selectedTrackId === inst.id && s.editingOpening === inOpening;
    // A track with its own swing shows a ~N% badge (dim while global swing
    // overrides it — global > 0 wins).
    const tSwing = pat.trackSwingOf(inst.id);
    const swingBadge = tSwing > 0 ? ` ~${tSwing}%` : "";
    const name = el("span", { class: selected ? "name track-sel" : "name", title: "tap to select · drag to reorder · right-click for options" },
      [selected ? icon("check", 12) : null, inst.displayName]);
    if (swingBadge) {
      name.appendChild(el("span", {
        style: `font-size:10px;opacity:${s.swing > 0 ? 0.35 : 0.8}`,
        title: s.swing > 0 ? "track swing (overridden by the global swing)" : "track swing",
      }, [swingBadge]));
    }
    // Tap the name to select the track — opens the voice palette at the bottom.
    name.addEventListener("click", () => { this.openVoiceMenu = null; s.editOpening(inOpening); s.selectTrack(inst.id); });
    // Right-click the track name opens a small menu (Delete track) instead of
    // deleting it outright (item 6).
    name.addEventListener("contextmenu", (e) => {
      e.preventDefault();
      this.openVoiceMenu = null;
      this.cellMenu = null;
      this.trackMenu = { x: (e as MouseEvent).clientX, y: (e as MouseEvent).clientY, instId: inst.id, inOpening };
      this.rerender();
    });
    const labelInner = el("div", {}, [name]);
    if (this.openVoiceMenu === inst.id && s.editingOpening === inOpening) labelInner.appendChild(this.voicePopup(inst));

    const mTag = el("button", { class: s.muted.has(inst.id) ? "ms-tag on-m" : "ms-tag" }, ["M"]);
    mTag.addEventListener("click", () => { haptic("Tick"); s.toggleMute(inst); });
    const sTag = el("button", { class: s.soloed.has(inst.id) ? "ms-tag on-s" : "ms-tag" }, ["S"]);
    sTag.addEventListener("click", () => { haptic("Tick"); s.toggleSolo(inst); });
    // Mixer right next to M/S: opens this track's volume/swing popup directly.
    const mixTag = el("button", { class: this.openVoiceMenu === inst.id ? "ms-tag on-s" : "ms-tag", title: "Mixer (volumes + track swing)", "aria-label": "Mixer" }, [icon("tune", 14)]);
    mixTag.addEventListener("click", () => {
      s.editOpening(inOpening);
      this.openVoiceMenu = this.openVoiceMenu === inst.id ? null : inst.id;
      this.rerender();
    });
    const label = el("div", { class: audible ? "drum-label" : "drum-label dim", style: "position:relative;cursor:grab", draggable: "true" }, [
      labelInner,
      el("div", { class: "drum-ms" }, [mTag, sTag, mixTag]),
    ]);
    // Drag the label to reorder the track within its section. A press starting
    // inside the mixer popup (its sliders live in this draggable label) must
    // NOT become an HTML5 drag — that hijacked every mixer-slider drag.
    label.addEventListener("pointerdown", (e) => {
      label.draggable = !(e.target as HTMLElement).closest(".drum-voice-pop");
    });
    label.addEventListener("dragstart", (e) => { this.dragIndex = index; this.dragFromOpening = inOpening; e.dataTransfer?.setData("text/plain", String(index)); });
    label.addEventListener("dragend", () => { this.dragIndex = null; });

    // cells
    const slots = pat.slots;
    const { slotsPerBeat, slotsPerBar } = pat.meter;
    const cells = el("div", { class: audible ? "drum-cells" : "drum-cells dim" });
    const perBeat = Math.max(slotsPerBeat, 1);
    for (let slot = 0; slot < slots; slot++) {
      cells.appendChild(this.cell(inst, slot, Math.floor(slot / perBeat), slot % perBeat === 0, pat, inOpening, index));
      // Beat separators: a visible vertical rule after each beat (each group of four
      // 16ths), heavier at bar lines, so the quarter-note divisions read clearly.
      if ((slot + 1) % slotsPerBeat === 0 && slot !== slots - 1) {
        const isBar = (slot + 1) % slotsPerBar === 0;
        cells.appendChild(el("div", { class: isBar ? "drum-div bar" : "drum-div" }));
      }
    }

    const row = el("div", { class: "drum-row" }, [label, cells]);
    // Drop target: reorder the dragged track to this row's position (same section only).
    row.addEventListener("dragover", (e) => { if (this.dragIndex !== null && this.dragFromOpening === inOpening) e.preventDefault(); });
    row.addEventListener("drop", (e) => {
      e.preventDefault();
      if (this.dragIndex !== null && this.dragFromOpening === inOpening && this.dragIndex !== index) {
        s.editOpening(inOpening);
        s.reorderInstrument(this.dragIndex, index);
      }
      this.dragIndex = null;
    });
    return row;
  }

  /** Cell gesture logic (tap = the current tool; long-press/right-click
   *  = clear) — per-voice multicolor fill restored (voice 0/1/else ->
   *  primary/scaleTone/chordTone), the pre-Signal mapping. */
  private cell(inst: PercussionInstrument, slot: number, beatIndex: number, isBeatStart: boolean, pat: PercussionPattern, inOpening: boolean, trackIndex: number): HTMLElement {
    const s = this.samba;
    const voice = pat.voiceAt(inst, slot);
    const accented = pat.isAccented(inst, slot);
    // Playhead lights the section that's actually sounding: the opening rows
    // during the opening pass, the loop rows afterwards. Tracks with their own
    // swing carry their OWN playhead (they anticipate the master clock).
    const isPlayhead = s.isPlaying && s.playheadSlotFor(inst) === slot && s.playingOpening === inOpening;
    // Empty cells brightened (were near-invisible on black) and tinted per beat-group
    // so the quarter-note grouping reads at a glance: first 16th of each beat is
    // brightest; alternating beats step between two shades.
    const emptyFill = isBeatStart ? "rgba(120,128,144,0.55)"
      : beatIndex % 2 === 0 ? "rgba(120,128,144,0.42)"
      : "rgba(120,128,144,0.30)";
    const fill = voice === null ? emptyFill
      : voice === 0 ? Colors.primary
      : voice === 1 ? Colors.scaleTone
      : Colors.chordTone;
    // Per-slot dynamics: quieter hits render faded (Dyn tool cycles the level).
    const dynLevel = voice === null ? 0 : pat.dynLevelAt(inst, slot);
    const dynStyle = dynLevel > 0 ? `;opacity:${(1 - 0.22 * dynLevel).toFixed(2)}` : "";
    const r = this.selRect;
    const inSel = r !== null && r.inOpening === inOpening &&
      trackIndex >= r.t0 && trackIndex <= r.t1 && slot >= r.s0 && slot <= r.s1;
    const cls = "drum-cell" + (isPlayhead ? " playhead" : "") + (accented ? " accent" : "") + (inSel ? " sel" : "");
    const cellKey = `${inOpening ? "o" : "l"}:${inst.id}:${slot}`;
    const c = el("div", {
      class: cls,
      style: `background:${fill}${dynStyle}`,
      title: dynLevel > 0 ? `${100 - dynLevel * 25}%` : "",
      // Marquee-selectable element tags (see ui.ts setupMarquee).
      "data-sect": inOpening ? "o" : "l",
      "data-track": String(trackIndex),
      "data-slot": String(slot),
    }, [voice !== null ? voiceOf(inst, voice).glyph : ""]);
    if (this.pendingPop === cellKey) {
      this.pendingPop = null;
      if (voice !== null && !reducedMotion()) c.classList.add("fx-pop");
    }

    // tap = cycle/erase/accent; long-press = clear. The RIGHT button is handled
    // app-wide (ui.ts setupMarquee): drag = rectangle selection, plain click on a
    // cell = clear or (inside a selection) the Copy/Cut/Paste menu. LEFT button:
    // pressing INSIDE a selection starts a drag-move (item 2); a plain left click
    // otherwise dismisses the selection (item 3) and paints as usual.
    let longPressed = false;
    let timer: number | undefined;
    c.addEventListener("pointerdown", (e) => {
      if ((e as PointerEvent).button !== 0) return;
      // Grab-and-slide the selection: press on a selected cell begins a move.
      if (this.cellInSelection(trackIndex, slot, inOpening)) {
        s.editOpening(inOpening);
        this.moveDrag = { base: s.editPattern, rect: { ...this.selRect! }, startSlot: slot, delta: 0, moved: false };
        return;
      }
      // A left-click outside the selection dismisses it (then paints normally).
      if (this.selRect) { this.selRect = null; this.rerender(); }
      longPressed = false;
      timer = window.setTimeout(() => { longPressed = true; haptic("LongPress"); s.editOpening(inOpening); s.clearCell(inst, slot); }, LONG_PRESS_MS);
    });
    const cancel = () => { if (timer) { clearTimeout(timer); timer = undefined; } };
    c.addEventListener("pointerenter", () => {
      this.hoverCell = { track: trackIndex, slot, inOpening };
      // While dragging a selection, slide it to follow the cursor (clamped so the
      // whole block stays on the grid).
      const md = this.moveDrag;
      if (md) {
        const maxRight = s.editPattern.slots - 1 - md.rect.s1;
        const d = Math.max(-md.rect.s0, Math.min(maxRight, slot - md.startSlot));
        if (d !== md.delta) {
          md.delta = d;
          md.moved = true;
          s.previewSelectionMove(md.rect.inOpening, md.base, md.rect, d);
          this.selRect = { inOpening: md.rect.inOpening, t0: md.rect.t0, t1: md.rect.t1, s0: md.rect.s0 + d, s1: md.rect.s1 + d };
          this.rerender();
        }
      }
    });
    c.addEventListener("pointerup", (e) => {
      if ((e as PointerEvent).button !== 0) return;
      // Finish a selection drag: commit the move, or (no movement) deselect.
      if (this.moveDrag) { this.finishMoveDrag(); return; }
      cancel();
      if (longPressed) return;
      s.editOpening(inOpening);
      // Feedback (GUI_DESIGN.md §5): a tick, and the 90 ms pop when the re-rendered cell
      // holds a hit. User input only — the playhead pass never animates or buzzes.
      this.pendingPop = cellKey;
      haptic("Tick");
      s.tapCell(inst, slot);   // the current tool (Draw / Accent / Dynamics / Erase)
    });
    c.addEventListener("pointerleave", cancel);
    c.addEventListener("pointercancel", () => {
      cancel();
      const md = this.moveDrag;
      if (md) {
        this.moveDrag = null;
        s.previewSelectionMove(md.rect.inOpening, md.base, md.rect, 0);   // revert live preview
        this.selRect = { ...md.rect };
        this.rerender();
      }
    });
    return c;
  }

  // ---------- BLOCKS view ----------

  /** Short chip label for a phrase: drop the "Instrument — " prefix. */
  private phraseShort(p: PresetTrack): string {
    const i = p.label.indexOf("— ");
    return i < 0 ? p.label : p.label.substring(i + 2);
  }

  /** The Blocks phrase sequencer: block header (name / phrases / save / load /
   *  merge / + track), the tracks × phrase-columns grid (tap a cell to pick its
   *  phrase from the palette below), and the playing column highlight. */
  private blocksBody(): HTMLElement {
    const b = this.blocks;
    const blk = b.block;
    const wrap = el("div", {});

    // Header: phrase-count stepper, Merge with…, + Track. (The block name, Load / Save /
    // Rename live in the app-bar chip; Export / Import / Clear in ⋮; Click and Count-in
    // in the dock; Grid is the app-bar view toggle — GUI review §3.4.)
    const minus = btn("−", () => b.setPhraseCount(blk.phraseCount - 1));
    if (blk.phraseCount <= 1) minus.disabled = true;
    const plus = btn("+", () => b.setPhraseCount(blk.phraseCount + 1));
    if (blk.phraseCount >= 8) plus.disabled = true;

    // Load list, opened from the block-name chip in the app bar.
    const loadWrap = el("div", { style: "position:relative" });
    if (this.blockLoadOpen) {
      const pop = el("div", { class: "drum-load-pop" });
      // Built-in blocks first (not deletable), then the user's saved blocks.
      pop.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary);cursor:default;font-size:11px" }, ["Built-in"]));
      for (const { name, block } of b.builtinBlocks()) {
        const row = el("div", { class: "lrow" }, [icon("star", 14), name]);
        row.addEventListener("click", () => { b.loadBlock(block); this.blockLoadOpen = false; this.rerender(); });
        pop.appendChild(row);
      }
      pop.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary);cursor:default;font-size:11px" }, ["Saved"]));
      const saved = b.savedBlocks();
      for (const [name, blkSaved] of saved) {
        const del = rowAction("close", `Delete block ${name}`, () => { b.deleteSaved(name); this.rerender(); }, true);
        const row = el("div", { class: "lrow" }, [el("span", { style: "flex:1" }, [name]), del]);
        row.addEventListener("click", () => { b.loadBlock(blkSaved); this.blockLoadOpen = false; this.rerender(); });
        pop.appendChild(row);
      }
      if (saved.size === 0) pop.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary)" }, ["(no saved blocks yet)"]));
      const closeLoad = stepButton("close", "Close", () => { this.blockLoadOpen = false; this.rerender(); }, false, "btn text");
      pop.insertBefore(el("div", { class: "row", style: "justify-content:space-between" }, [
        el("b", { style: "font-size:12px" }, ["Load block"]), closeLoad,
      ]), pop.firstChild);
      loadWrap.appendChild(pop);
    }
    const mergeWrap = el("div", { style: "position:relative" });
    const toggleMerge = (): void => { this.blockMergeOpen = !this.blockMergeOpen; this.blockLoadOpen = false; this.blockAddOpen = false; this.rerender(); };
    mergeWrap.appendChild(this.blockMergeOpen ? iconTextButton("close", "Merge", toggleMerge, "btn", true) : btn("Merge with…", toggleMerge));
    if (this.blockMergeOpen) {
      const pop = el("div", { class: "drum-load-pop" });
      const candidates = b.mergeCandidates();
      for (const cand of candidates) {
        const row = el("div", { class: "lrow" }, [cand.name]);
        row.addEventListener("click", () => { b.mergeWith(cand.block); this.blockMergeOpen = false; this.rerender(); });
        pop.appendChild(row);
      }
      if (candidates.length === 0) pop.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary)" }, [`(no saved blocks with ${blk.phraseCount} phrases)`]));
      mergeWrap.appendChild(pop);
    }
    const addWrap = el("div", { style: "position:relative" });
    addWrap.appendChild(addPickerButton("Track", this.blockAddOpen, () => { this.blockAddOpen = !this.blockAddOpen; this.blockLoadOpen = false; this.blockMergeOpen = false; this.rerender(); }, "btn primary"));
    if (this.blockAddOpen) {
      const pop = el("div", { class: "drum-load-pop" });
      for (const inst of b.instrumentsToAdd()) {
        const row = el("div", { class: "lrow" }, [inst.displayName]);
        row.addEventListener("click", () => { b.addTrack(inst); this.blockAddOpen = false; this.rerender(); });
        pop.appendChild(row);
      }
      addWrap.appendChild(pop);
    }
    wrap.appendChild(loadWrap);
    wrap.appendChild(el("div", { class: "et-row-gap" }, [
      el("span", { class: "drum-setup-label" }, ["Phrases"]),
      minus, el("span", { class: "drum-setup-val" }, [String(blk.phraseCount)]), plus,
      mergeWrap, addWrap,
    ]));

    if (blk.tracks.length === 0) {
      wrap.appendChild(el("div", { class: "et-muted", style: "margin-top:14px" }, [
        "A block sequences phrases: add a track (instrument), then tap its cells to place phrases — e.g. entrada → variation → teleco-teco → variation. Each phrase plays with its own swing; the block loops.",
      ]));
      return wrap;
    }

    // Grid: one COLUMN per track (instrument), phrases stacked VERTICALLY —
    // time flows downward. Row ▶¹ = the opening (plays instead of phrase 1 on
    // the block's first pass only); rows 1..N = the looped phrases.
    const cellBtn = (ti: number, c: number): HTMLElement => {
      const t = blk.tracks[ti];
      const isOpening = c === -1;
      const phrase = isOpening ? (t.opening ?? null) : t.cells[c];
      const active = b.isPlaying && (isOpening
        ? b.openingPass && b.currentCol === 0 && !!t.opening
        : b.currentCol === c && !(c === 0 && b.openingPass && t.opening));
      const picking = this.blockPick?.track === ti && this.blockPick?.col === c;
      const cls = "block-cell" + (isOpening ? " opening" : "") + (active ? " playing" : "") + (picking ? " picking" : "") + (phrase ? "" : " empty");
      const badges = phrase?.swing ? ` ~${phrase.swing}%` : "";
      const text = phrase ? this.phraseShort(phrase) + badges + (phrase.note ? " ※" : "") : (isOpening ? "▶¹" : "＋");
      const content: (HTMLElement | string)[] = phrase && this.blockMiniGrid
        ? [el("div", { class: "mini-name" }, [text]), this.miniPhraseGrid(phrase, active ? b.currentSlot : -1)]
        : [text];
      const dragging = this.blockDrag?.track === ti && this.blockDrag?.col === c;
      const cell = el("button", {
        class: cls + (dragging ? " dragging" : ""),
        title: isOpening ? "Opening: plays instead of phrase 1 on the first pass only"
          : phrase ? (phrase.note ? phrase.note + " · " : "") + "drag to reorder" : "",
      }, content);
      cell.addEventListener("click", () => {
        this.blockPick = picking ? null : { track: ti, col: c };
        this.rerender();
      });
      // Drag to reorder a phrase within its OWN track (columns are per instrument).
      // The opening row (c === -1) and empty cells are not draggable; drop targets
      // are the phrase rows of the SAME track, inserting between two others.
      if (!isOpening && phrase) {
        cell.draggable = true;
        cell.addEventListener("dragstart", (e) => {
          this.blockDrag = { track: ti, col: c };
          e.dataTransfer?.setData("text/plain", `${ti}:${c}`);
          if (e.dataTransfer) e.dataTransfer.effectAllowed = "move";
        });
        cell.addEventListener("dragend", () => { this.blockDrag = null; this.rerender(); });
      }
      if (!isOpening) {
        cell.addEventListener("dragover", (e) => {
          if (this.blockDrag && this.blockDrag.track === ti && this.blockDrag.col !== c) {
            e.preventDefault();
            cell.classList.add("drop-into");
          }
        });
        cell.addEventListener("dragleave", () => cell.classList.remove("drop-into"));
        cell.addEventListener("drop", (e) => {
          e.preventDefault();
          const d = this.blockDrag;
          this.blockDrag = null;
          if (d && d.track === ti && d.col !== c) { b.moveCell(ti, d.col, c); this.blockPick = null; }
          this.rerender();
        });
      }
      return cell;
    };
    const headRow = el("div", { class: "block-grid-row" }, [el("div", { class: "block-rowlabel" }, [""])]);
    blk.tracks.forEach((t, ti) => {
      const rm = rowAction("close", `Remove ${t.instrument.displayName}`, () => { this.blockPick = null; b.removeTrack(ti); });
      headRow.appendChild(el("div", { class: "block-col-head" }, [
        el("span", { class: "block-track-label" }, [t.instrument.displayName]), rm,
      ]));
    });
    wrap.appendChild(headRow);
    for (let c = -1; c < blk.phraseCount; c++) {
      const row = el("div", { class: c === -1 ? "block-grid-row opening-row" : "block-grid-row" }, [
        el("div", { class: "block-rowlabel" }, [c === -1 ? "▶¹" : String(c + 1)]),
      ]);
      blk.tracks.forEach((_, ti) => row.appendChild(cellBtn(ti, c)));
      wrap.appendChild(row);
    }

    // Phrase palette for the picked cell (stays open so the swing can be tuned).
    const pick = this.blockPick;
    if (pick && pick.track < blk.tracks.length) {
      const track = blk.tracks[pick.track];
      const current = pick.col === -1 ? (track.opening ?? null) : track.cells[pick.col];
      const chips = el("div", { class: "pal-chips" });
      const noneChip = el("button", { class: current ? "pal-chip" : "pal-chip on" }, ["(empty)"]);
      noneChip.addEventListener("click", () => { b.setCell(pick.track, pick.col, null); this.rerender(); });
      chips.appendChild(noneChip);
      for (const p of b.phrasesFor(track.instrument)) {
        const sel = current?.label === p.label;
        const chip = el("button", { class: sel ? "pal-chip on" : "pal-chip", title: p.note ?? "" }, [this.phraseShort(p) + (p.swing ? ` ~${p.swing}%` : "")]);
        chip.addEventListener("click", () => { b.setCell(pick.track, pick.col, p); this.rerender(); });
        chips.appendChild(chip);
      }
      const close = el("button", { class: "pal-chip pal-tool", "aria-label": "Close", title: "Close" }, [icon("close", 14)]);
      close.addEventListener("click", () => { this.blockPick = null; this.rerender(); });
      wrap.appendChild(el("div", { class: "drum-palette", style: "margin-top:10px" }, [
        el("span", { class: "pal-name" }, [`${track.instrument.displayName} · ${pick.col === -1 ? "opening ▶¹" : `phrase ${pick.col + 1}`}`]),
        chips, close,
      ]));
      // Per-cell swing override: THIS phrase's own clock (0 = straight).
      if (current) {
        const cellVS = valueSlider((v) => `Swing of this phrase: ${Math.round(v)}%`,
          0, 100, current.swing ?? 0, (v) => b.setCellSwing(pick.track, pick.col, v));
        cellVS.label.className = "drum-setup-label";
        cellVS.label.style.flex = "0 0 auto";
        wrap.appendChild(el("div", { class: "row", style: "margin-top:6px;gap:10px;align-items:center" }, [
          cellVS.label, cellVS.input,
        ]));
      }
    }

    // Rule/notes of the phrases in use, shown under the grid.
    const noted = new Set<string>();
    for (const t of blk.tracks) for (const p of [...t.cells, t.opening ?? null]) {
      if (p?.note && !noted.has(p.label)) {
        noted.add(p.label);
        wrap.appendChild(el("div", { class: "et-muted", style: "font-size:12px;margin-top:6px" }, [`※ ${p.label}: ${p.note}`]));
      }
    }
    return wrap;
  }

  /** The ONE tool row (GUI review §3.4): a single radio `Draw | Accent | Dynamics |
   *  Erase`; with a track selected, its voice chips follow (↻ cycle + one chip per
   *  voice — tapping one also previews it and switches to Draw), then the track's
   *  Mixer / Dup / save-as-phrase / deselect chips (until the track context menu,
   *  review item 13, replaces them). Mirrors Kotlin ToolRow. */
  private toolRow(inst: PercussionInstrument | null): HTMLElement {
    const s = this.samba;
    const chip = (label: string, active: boolean, onTap: () => void, title = "", glyph: IconName | null = null): HTMLElement => {
      const b = el("button", { class: active ? "pal-chip on" : "pal-chip", title }, [glyph ? icon(glyph, 14) : null, label]);
      b.addEventListener("click", () => { haptic("Tick"); onTap(); });
      return b;
    };
    // Tools get their own full-width row so all four always fit; the selected track's
    // voices and track chips scroll beneath it (mirror of Android ToolRow).
    const stack = el("div", { class: "drum-tool-stack" });
    // Draw | Accent | Dynamics | Erase: pick 1 of 4 = the segmented control (GUI_DESIGN.md §4).
    const radio = segmented<DrumTool>(TOOLS.map((t) => ({ value: t.tool, label: t.label })), s.tool, (v) => s.setTool(v), true);
    radio.setAttribute("role", "radiogroup");
    radio.setAttribute("aria-label", "Cell tool");
    stack.appendChild(radio);
    if (!inst) return stack;

    const row = el("div", { class: "drum-palette drum-tool-row", role: "toolbar", "aria-label": "Track voices" });
    stack.appendChild(row);
    row.appendChild(el("span", { class: "pal-name" }, [inst.displayName]));
    const drawing = s.tool === "draw";
    const chips = el("div", { class: "pal-chips" });
    chips.appendChild(chip("Cycle", drawing && s.drawVoice === null, () => s.setDrawVoice(null), "tap steps through the voices (classic)", "refresh"));
    voicesFor(inst).forEach((v, idx) => {
      chips.appendChild(chip(`${v.glyph} ${v.displayName}`, drawing && s.drawVoice === idx, () => {
        s.setDrawVoice(idx);
        s.preview(inst, idx);   // hear what you're about to paint
      }, "tap a cell to place this voice · tap a same-voice cell to clear"));
    });

    const mixer = el("button", { class: "pal-chip pal-tool" }, ["Mixer"]);
    mixer.addEventListener("click", () => { this.openVoiceMenu = this.openVoiceMenu === inst.id ? null : inst.id; this.rerender(); });
    const dup = el("button", { class: "pal-chip pal-tool", title: "Duplicate this track (same sound + pattern)" }, [icon("copy", 14), "Dup"]);
    dup.addEventListener("click", () => s.duplicateTrack(inst));
    // Save this track's row as a named PHRASE (custom preset): joins the library
    // everywhere (+ Track, opening picker, beats list, Blocks palette). Using a
    // built-in's name REPLACES it (edit-and-resave of presaved tracks).
    const savePhrase = el("button", { class: "pal-chip pal-tool", title: "Save this track as a phrase / preset" }, [icon("save", 14), "Phrase"]);
    savePhrase.addEventListener("click", () => {
      const r = s.editPattern.grid.get(inst.id);
      if (!r) return;
      const suggested = `${inst.displayName.split(" ")[0]} — `;
      const name = window.prompt("Phrase name (same name as a preset replaces it):", suggested);
      if (name === null) return;
      if (!this.blocks.saveTrackAsPreset(inst, [...r], name)) {
        window.alert("Name can't be empty or contain = : , | @ ~ ^");
      }
    });
    const close = el("button", { class: "pal-chip pal-tool", "aria-label": "Deselect track", title: "Deselect track" }, [icon("close", 14)]);
    close.addEventListener("click", () => s.selectTrack(inst.id));
    chips.appendChild(mixer);
    chips.appendChild(dup);
    chips.appendChild(savePhrase);
    chips.appendChild(close);
    row.appendChild(chips);
    return stack;
  }

  /** Voice popup: overall instrument volume, per-voice volume (tap the label
   *  to audition), and a Remove action — opened from the palette's Mixer chip. */
  private voicePopup(inst: PercussionInstrument): HTMLElement {
    const s = this.samba;
    const vol = s.volumeOf(inst);
    const tSwing = s.editPattern.trackSwingOf(inst.id);
    // TRACK volume: saved WITH the beat (PercussionPattern.trackVolume).
    const volVS = valueSlider((v) => `Track volume: ${Math.round(v)}%`,
      0, 100, Math.round(vol * 100), (v) => s.setVolume(inst, v / 100));
    // Per-TRACK swing: this track's own clock. Only heard while the beat's
    // global swing is 0 — a nonzero global swing overrides every track.
    const swingVS = valueSlider(
      (v) => `Track swing: ${Math.round(v)}%` + (s.swing > 0 ? " (overridden by global swing)" : ""),
      0, 100, tSwing, (v) => s.setTrackSwing(inst, v));
    // Per-track swing MODEL (default V2), toggled here; drives this track's own swing.
    const tModel = segmented<SwingModel>(SWING_MODEL_OPTIONS, s.effectiveTrackSwingModel(inst.id),
      (m) => { s.setTrackSwingModel(inst.id, m); this.rerender(); });
    const pop = el("div", { class: "drum-voice-pop" }, [
      el("div", { style: "font-weight:600;font-size:13px" }, [volVS.label]),
      volVS.input,
      el("div", { class: "divider-line" }),
      el("div", { style: "font-weight:600;font-size:13px" }, [swingVS.label]),
      swingVS.input,
      el("div", { class: "ans-label", style: "margin-top:6px" }, ["Track swing model"]),
      tModel,
      el("div", { class: "mono", style: "font-size:11px;opacity:0.85" }, [SWING_MODEL_FORMULA[s.effectiveTrackSwingModel(inst.id)]]),
      el("div", { class: "divider-line" }),
      el("div", { class: "ans-label" }, ["Per-voice volume (tap name to audition)"]),
    ]);
    voicesFor(inst).forEach((v, idx) => {
      const src = s.usesSample(inst, idx) ? "sample" : "synth";
      const vvol = s.voiceVolumeOf(inst, idx);
      const vvolVS = valueSlider((x) => `${v.glyph}   ${v.displayName}   ·   ${Math.round(x)}%`,
        0, 100, Math.round(vvol * 100), (x) => s.setVoiceVolume(inst, idx, x / 100));
      vvolVS.label.style.flex = "1";
      const row = el("div", { class: "vrow", style: "display:flex;align-items:center;gap:8px" }, [
        vvolVS.label,
        el("span", { style: `font-size:10px;color:${s.usesSample(inst, idx) ? Colors.primary : Colors.textSecondary}` }, [src]),
      ]);
      vvolVS.label.addEventListener("click", (e) => { e.stopPropagation(); s.preview(inst, idx); });
      pop.appendChild(row);
      pop.appendChild(vvolVS.input);
    });
    // Duplicate / Remove this track.
    pop.appendChild(el("div", { class: "divider-line" }));
    const dup = el("div", { class: "vrow" }, [icon("copy", 14), ` Duplicate ${inst.displayName}`]);
    dup.addEventListener("click", (e) => { e.stopPropagation(); this.openVoiceMenu = null; s.duplicateTrack(inst); this.rerender(); });
    pop.appendChild(dup);
    const remove = el("div", { class: "vrow", style: `color:${Colors.textSecondary}` }, [`Remove ${inst.displayName}`]);
    remove.addEventListener("click", (e) => { e.stopPropagation(); haptic("Reject"); this.openVoiceMenu = null; s.removeInstrument(inst); this.rerender(); });
    pop.appendChild(remove);
    return pop;
  }

  /** "+ Track ⌄" button + dropdown of catalog instruments not yet in the kit. */
  private addInstrumentControl(): HTMLElement {
    const s = this.samba;
    const wrap = el("div", { style: "position:relative" });
    wrap.appendChild(addPickerButton("Track", this.addMenuOpen, () => {
      this.addMenuOpen = !this.addMenuOpen; this.rerender();
    }));
    if (this.addMenuOpen) {
      const pop = el("div", { class: "drum-load-pop" });
      // One-press preset tracks first (instrument + a filled row in one go).
      pop.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary);cursor:default;font-size:11px" }, ["Track presets"]));
      for (const p of this.blocks.allPresets()) {
        const row = el("div", { class: "lrow" }, [icon("star", 14), p.label]);
        row.addEventListener("click", () => { s.addPresetTrack(p); this.addMenuOpen = false; this.rerender(); });
        pop.appendChild(row);
      }
      pop.appendChild(el("div", { class: "divider-line", style: "margin:4px 0" }));
      const toAdd = s.instrumentsToAdd();
      if (toAdd.length === 0) {
        pop.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary)" }, ["(all instruments added)"]));
      }
      for (const inst of toAdd) {
        const row = el("div", { class: "lrow" }, [inst.displayName]);
        row.addEventListener("click", () => { s.addInstrument(inst); this.addMenuOpen = false; this.rerender(); });
        pop.appendChild(row);
      }
      wrap.appendChild(pop);
    }
    return wrap;
  }

  /** Track presets / Compound grooves side-panel sections: folded until tapped open. */
  private presetsOpen = false;
  private groovesOpen = false;

  /** Constantly-open, scrollable beats side panel: Track presets / Compound grooves / Saved.
   *  Replaces the old Load… popup; the loaded beat's row is highlighted. */
  private beatSidebar(): HTMLElement {
    const s = this.samba;
    const side = el("div", { class: "drum-side" });
    side.addEventListener("scroll", () => { this.sideScrollTop = side.scrollTop; });
    const header = (t: string) => side.appendChild(el("div", { class: "drum-side-head" }, [t]));
    // A header that folds/unfolds its section (chevron icon: right = folded, down = open);
    // both start folded.
    const foldHeader = (t: string, open: boolean, toggle: () => void) => {
      const h = el("div", { class: "drum-side-head", style: "cursor:pointer;display:flex;align-items:center;gap:4px" },
        [icon(open ? "chevronDown" : "chevronRight", 14), t]);
      h.addEventListener("click", () => { toggle(); this.rerender(); });
      side.appendChild(h);
    };
    const beatRow = (b: BuiltinPattern): void => {
      const cls = s.loadedName === b.name ? "lrow sel" : "lrow";
      const row = el("div", { class: cls }, [icon("star", 14), b.name + (b.opening ? " ▶¹" : "")]);
      row.addEventListener("click", () => { s.loadPattern(b.pattern, b.name, b.bpm ?? null, null, b.opening ?? null); this.rerender(); });
      side.appendChild(row);
    };
    // Track presets: tap to ADD the chunk as a track to the current beat.
    // User-defined phrases (person badge) can be deleted; save one via the palette's Save.
    foldHeader("Track presets", this.presetsOpen, () => { this.presetsOpen = !this.presetsOpen; });
    const customs = this.blocks.customLabels();
    if (this.presetsOpen) for (const p of this.blocks.allPresets()) {
      const isCustom = customs.has(p.label);
      const label = p.label + (p.swing ? ` ~${p.swing}%` : "");
      const row = el("div", { class: "lrow", title: p.note ?? "tap to add this track to the current beat" },
        [icon("star", 14), el("span", { style: "flex:1" }, [label, isCustom ? icon("user", 12) : null])]);
      // Loop the phrase ALONE: replaces the whole beat with just this track (Undo
      // brings the previous beat back).
      row.appendChild(rowAction("loop", "Loop this phrase alone (replaces the current beat; Undo restores it)",
        () => { s.loadPresetAsBeat(p); this.rerender(); }));
      if (isCustom) {
        // Export the phrase as a .chorect-phrase.json (Import reads it back).
        row.appendChild(rowAction("download", "Export this phrase", () => this.exportPhrase(p)));
        row.appendChild(rowAction("close", `Delete ${p.label}`, () => { this.blocks.deleteTrackPreset(p.label); this.rerender(); }, true));
      }
      row.addEventListener("click", () => { s.addPresetTrack(p); this.rerender(); });
      side.appendChild(row);
    }
    foldHeader("Compound grooves", this.groovesOpen, () => { this.groovesOpen = !this.groovesOpen; });
    if (this.groovesOpen) for (const b of [...BUILTIN_PATTERNS, ...STUDY_PATTERNS]) beatRow(b);
    header("Saved");
    const saved = s.savedPatterns();
    for (const [name, beat] of saved) {
      const del = rowAction("close", `Delete ${name}`, () => { s.deleteSaved(name); this.rerender(); }, true);
      const cls = s.loadedName === name ? "lrow sel" : "lrow";
      const row = el("div", { class: cls }, [
        el("span", { style: "flex:1" }, [name + (beat.opening ? " ▶¹" : ""), beat.notes ? icon("fileText", 12) : null]),
        del,
      ]);
      row.addEventListener("click", () => { s.loadPattern(beat.main, name, null, null, beat.opening, beat.notes); this.rerender(); });
      side.appendChild(row);
    }
    if (saved.size === 0) side.appendChild(el("div", { class: "lrow", style: "color:var(--text-secondary);cursor:default" }, ["(no saved beats yet)"]));
    return side;
  }

  /**
   * "Export audio" — renders the loop to a WAV per track, or as the full mix.
   *
   * An offline RENDER, not a recording of playback (see renderPercussion), so it takes a
   * few milliseconds regardless of loop length and the file is identical every time. The
   * sheet stays open after each download so you can pull several stems in a row.
   */
  private openWavExport(): void {
    const s = this.samba;
    const card = el("div", {
      class: "et-card",
      style: "background:var(--surface);margin:auto;max-width:420px;width:100%;max-height:88vh;overflow:auto;padding:16px",
    });
    const scrim = el("div", {
      style: "position:fixed;inset:0;background:rgba(0,0,0,0.6);display:flex;padding:16px;z-index:60",
    }, [card]);
    // Only a click on the backdrop itself closes — not one that bubbles up from the card.
    scrim.addEventListener("click", (e) => { if (e.target === scrim) scrim.remove(); });

    const status = el("div", { class: "et-muted", style: "margin-top:10px;white-space:pre-line" });

    const build = () => {
      card.replaceChildren();
      card.appendChild(el("div", { style: "font-weight:600;margin-bottom:8px" }, ["Export audio"]));

      card.appendChild(labelSm("Length"));
      card.appendChild(segmented<string>(["1", "2", "4", "8"].map((n) => ({ value: n, label: n === "1" ? "1 cycle" : `${n} cycles` })),
        String(s.exportCycles), (v) => { s.exportCycles = Number(v); build(); }));

      card.appendChild(el("div", { class: "v-gap-8" }));
      card.appendChild(switchRow("Seamless loop",
        s.exportLoopExact
          ? `Exactly ${s.exportCycles} cycle(s); a ring-out past the end wraps to the start`
          : "Ends one-shot — the last hit is allowed to ring out past the loop",
        s.exportLoopExact, (v) => { s.exportLoopExact = v; build(); }));

      card.appendChild(el("div", { class: "divider-line" }));
      card.appendChild(labelSm("Tap what to render — one file each"));

      const audible = s.pattern.instruments.filter((i) => s.isAudible(i)).length;
      card.appendChild(btn(`Full mix (${audible} track(s))`, () => void run(null, "Full mix"), "btn primary"));
      for (const inst of s.pattern.instruments) {
        // A muted track still exports as a stem — you asked for it by name.
        const suffix = s.isAudible(inst) ? "" : "  (muted in the mix)";
        card.appendChild(el("div", { class: "v-gap-8" }));
        card.appendChild(btn(inst.displayName + suffix, () => void run(inst.id, inst.displayName)));
      }
      card.appendChild(status);
      card.appendChild(el("div", { class: "row", style: "justify-content:flex-end;margin-top:12px" }, [
        btn("Done", () => scrim.remove()),
      ]));
    };

    const run = async (onlyTrack: string | null, label: string) => {
      status.textContent = `Rendering ${label}…`;
      try {
        const wav = await s.exportWav(onlyTrack);
        if (wav.result.hits === 0) { status.textContent = `${label} had no hits to render — nothing to export.`; return; }
        this.downloadBytesInternal(wav.bytes, wav.fileName);
        let msg = `Downloaded ${wav.fileName}  (${wav.result.durationSec.toFixed(1)} s)`;
        if (wav.result.safetyGain < 1) msg += "\nMix was hot — turned down to fit the file.";
        if (wav.result.missingVoices.length) {
          msg += `\nNo sound for ${wav.result.missingVoices.join(", ")} — those hits were skipped.`;
        }
        status.textContent = msg;
      } catch (e) {
        status.textContent = `Couldn't render ${label}: ${e instanceof Error ? e.message : String(e)}`;
      }
    };

    build();
    document.body.appendChild(scrim);
  }

  /** Hand the browser a file to save. Binary sibling of the JSON exports below. */
  private downloadBytesInternal(bytes: ArrayBuffer, fileName: string): void {
    const blob = new Blob([bytes], { type: "audio/wav" });
    const url = URL.createObjectURL(blob);
    const a = el("a", { href: url, download: fileName }) as HTMLAnchorElement;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  /** Download the current beat as a Chorect beat file (JSON: name + bpm + swing + pattern). */
  private exportBeat(): void {
    const s = this.samba;
    const name = (s.loadedName ?? "beat").trim() || "beat";
    const json = encodeBeatFile(name, s.bpm, s.swing, s.pattern, s.opening, s.beatNotes);
    const blob = new Blob([json], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = el("a", { href: url, download: `${name.replace(/[^\w-]+/g, "_")}.chorect.json` }) as HTMLAnchorElement;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  /** Mini 16-step strip of a phrase's template (the Blocks "Grid" toggle):
   *  a filled tick per onset — accents taller/teal, dyn levels dimmer, a small
   *  gap at each quarter. `ph` (0-15) rings the slot the playhead is on. */
  private miniPhraseGrid(p: PresetTrack, ph = -1): HTMLElement {
    const g = el("div", { class: "mini-grid" });
    p.template.forEach((raw, i) => {
      const on = raw !== null && raw !== undefined;
      const v = on ? ((raw as number) % 100) : -1;                       // voice index
      const acc = on && Math.floor((raw as number) / 100) % 10 === 1;    // accent flag
      const dyn = on ? Math.floor((raw as number) / 1000) : 0;           // dyn level 0..3
      // Same per-voice palette as the beat grid (voice 0/1/other).
      const fill = !on ? "" : v === 0 ? Colors.primary : v === 1 ? Colors.scaleTone : Colors.chordTone;
      const glyph = on ? voiceOf(p.instrument, v).glyph : "";
      const c = el("div", {
        class: "mini-cell" + (acc ? " acc" : "") + (i % 4 === 0 && i > 0 ? " beat" : "") + (i === ph ? " ph" : ""),
        style: on ? `background:${fill}` + (dyn > 0 ? `;opacity:${(1 - 0.25 * dyn).toFixed(2)}` : "") : "",
      }, [glyph]);
      g.appendChild(c);
    });
    return g;
  }

  /** Download the current block as a Chorect block file (embeds the custom
   *  phrases it references, so it's portable to another device). */
  private exportBlock(): void {
    const name = this.blocks.block.name.trim() || "block";
    const json = this.blocks.exportBlockFile();
    const blob = new Blob([json], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = el("a", { href: url, download: `${name.replace(/[^\w-]+/g, "_")}.chorect-block.json` }) as HTMLAnchorElement;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  /** Download a phrase as a Chorect phrase file (Import reads it back). */
  private exportPhrase(p: PresetTrack): void {
    const json = encodePhraseFile(p);
    const blob = new Blob([json], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = el("a", { href: url, download: `${p.label.replace(/[^\w-]+/g, "_")}.chorect-phrase.json` }) as HTMLAnchorElement;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  /** Pick a Chorect file and load it: a BEAT file loads into the editor; a
   *  BLOCK file loads into the Blocks view (its embedded phrases join the
   *  library); a PHRASE file joins the track-preset library (dispatch on
   *  "format"). */
  private importBeat(): void {
    const input = el("input", { type: "file", accept: ".json,application/json", style: "display:none" }) as HTMLInputElement;
    input.addEventListener("change", () => {
      const file = input.files?.[0];
      if (!file) return;
      const reader = new FileReader();
      reader.onload = () => {
        const text = String(reader.result ?? "");
        const beat = decodeBeatFile(text);
        if (beat) {
          this.samba.loadPattern(beat.pattern, beat.name, beat.bpm, beat.swing, beat.opening, beat.notes);
          this.rerender();
          return;
        }
        if (this.blocks.importBlockFile(text)) {
          this.viewMode = "blocks";
          this.rerender();
          return;
        }
        const phrase = decodePhraseFile(text);
        if (phrase && this.blocks.savePhrase(phrase)) {
          window.alert(`Phrase "${phrase.label}" imported into Track presets.`);
          this.rerender();
          return;
        }
        window.alert("Not a valid Chorect beat, block, or phrase file.");
      };
      reader.readAsText(file);
    });
    input.click();
  }
}
