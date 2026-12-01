# Kamal design language

Source of truth: the approved mock-ups (10 phone screens, 390 x 844). Values marked **(mock)** were read from them;
**(derived)** values were not drawn and are this document's call. Implement derived values as written and do not
invent new ones. Mock CSS px map 1:1 to dp, and text px to sp.

## 1. Principles

1. **Minimal.** One job per screen, at most one ink-filled control. No dividers under headers, no section boxes, no "You"/"Agent" labels.
2. **Compact.** List rows are 48dp, body text 15sp. A status is one short word ("Approve", "Running"), not a sentence.
3. **Soft, Material-You-like shapes.** 20 to 28dp corners on floating surfaces, pills on controls. No square corners, no outline buttons. Fixed palette (warm paper and ink by day, near-black by night); **dynamic wallpaper colour is off.**
4. **Red means "needs you" or "destroys".** Exactly three uses: the 7dp attention dot (#E61919); destructive text and its container (Delete); the Close glyph on a failed tool call, always next to the word "failed". Never for headings, accents, links, focus or selection.
5. **Nothing shifts.** A status change never changes a row's height or title width. Reserve slots up front.
6. **Ink is the action.** Primary = ink fill (Send, Allow, +). Secondary = warm grey fill. Tertiary = plain text.
7. **Elevation is rare.** Only the + button and menus cast shadows. Cards use a 1dp hairline ring in light mode and nothing in dark mode.

## 2. Colour tokens

| Token | Light | Dark | Use |
|---|---|---|---|
| `background` | #F4F4F0 (mock) | #0A0A0A (mock) | Screen, swipe row face, model chip fill |
| `ink` | #111111 (mock) | #EAEAEA (mock) | Text, filled buttons, focus ring, caret |
| `onInk` | #F4F4F0 (mock) | #0A0A0A (mock) | Text and icons on ink |
| `muted` | #66665F (mock) | #A3A3A3 (mock) | Meta, subtitles, placeholders, secondary icons |
| `raised` | #FAFAF7 (mock) | #141414 (mock) | Menus, approval card, tool card, bottom sheet, dialogs |
| `inset` | #EFEDE8 (mock) | #1C1C1C (derived) | Preview/diff block and tool output inside a raised card |
| `chip` | #ECEAE5 (mock) | #141414 (derived) | Tool-call chip; divider inside the tool card |
| `fill` | #E6E4DE (mock) | #1C1C1C (mock) | User bubble, composer, secondary button, selected row, held row, inline code, open options button |
| `fillHigh` | #D9D6CE (mock) | #2A2A2A (derived) | Swipe "Rename" pill |
| `fillStrong` | #D0CEC8 (mock) | #2A2A2A (mock) | Stop button, sheet drag handle, disabled Send |
| `hairline` | #E4E2DC (mock) | #1F1F1F (mock) | 1dp ring on raised cards (light); 1dp menu border (dark) |
| `attention` | #E61919 (mock) | #E61919 (mock) | The attention dot only. Never text. |
| `destructive` | #B3261E (mock) | #FF6B6B (mock) | Delete labels, failed-tool glyph |
| `destructiveContainer` | #F6D3D3 (mock) | #3B1717 (derived) | Swipe "Delete" pill |
| `onDestructiveContainer` | #8C1010 (mock) | #F2B8B5 (derived) | Swipe "Delete" label |
| `scrimWash` | #F4F4F0 @ 65% (mock: 60 to 70%) | #0A0A0A @ 70% (derived) | Behind menus: dims without darkening |
| `scrimDark` | #111111 @ 50% (mock) | #000000 @ 60% (derived) | Behind bottom sheets and dialogs |
| menu shadow | #111111 @ 18%, blur 28, y 8 (mock) | none; `hairline` border | Menus |

**Measured contrast (WCAG 2.x).**
- Light: ink/background 17.1; muted/background 5.25; muted/raised 5.53; muted/chip 4.81; muted/fill **4.55 (floor)**; destructive/raised 6.25; onDestructiveContainer/container 6.91; onInk/ink 17.1.
- Dark: ink/background 16.5; muted/background 7.85; muted/fill 6.76; muted/raised 7.3; destructive/raised 6.64; ink/fillStrong 11.9.
- Consequences: never put `muted` text on `fillHigh` or `fillStrong`. `attention` is 4.22 on paper and 4.26 on black: fine for a non-text mark (3:1), too weak for small text, so it stays a dot. The disabled composer at 60% alpha is exempt as disabled; nothing enabled may be drawn at reduced alpha.

## 3. Typography

**Inter, bundled** in `res/font` (`inter_regular`, `inter_medium`, `inter_semibold`, `inter_bold`; static TTFs, OFL),
with `FontFamily.SansSerif` as fallback. Do not use downloadable fonts: they need `ui-text-google-fonts`, cert arrays
and Play Services, fail silently on de-Googled phones and never load under Robolectric. Code uses
`FontFamily.Monospace`. Letter spacing is 0 unless listed.

| Slot | Size / line (sp) | Weight | Used for |
|---|---|---|---|
| `headlineSmall` | 24 / 30, spacing -0.48 | 700 | Screen title ("Threads", "Settings") |
| `titleLarge` | 18 / 24 | 700 | Sheet and dialog title ("Model") |
| `titleMedium` | 16 / 22 | 600 | Chat header title |
| `titleSmall` | 16 / 22 | 500 | Thread row title, model name in sheet |
| `bodyLarge` | 15 / 23 | 400 | Assistant message |
| `bodyMedium` | 15 / 22 | 400 | User bubble, composer text and placeholder |
| `bodySmall` | 13 / 18 | 400 | Tool chip, tool rows, sheet helper |
| `labelLarge` | 15 / 20 | 600 | Allow/Deny, primary buttons, approval title |
| `labelMedium` | 14 / 20 | 600 | Stop, swipe pills, tool card header |
| `labelSmall` | 12 / 16 | 400 | Row status/age, header subtitle, model note, tool row meta |
| menu item | 15 / 20 | 500 | `labelLarge.copy(fontWeight = Medium)` |
| model chip | 13 / 18 | 600 | `bodySmall.copy(fontWeight = SemiBold)` |
| `KamalType.code` | 13 / 18 mono | 400 | Inline code |
| `KamalType.codeBlock` | 12 / 18 mono | 400 | Diff preview, tool output, code blocks, logs |

Screen code never sets `fontSize`/`fontFamily` directly; it uses `MaterialTheme.typography.*` or `KamalType.*`.

## 4. Shape, spacing, elevation

- **Radii (dp):** 6 inline code and bubble tail; 14 menu-item highlight, preview/code block; 16 held row, text fields; 20 menu, tool card, FAB, sheet rows, banners; 28 composer, approval card, sheet top, dialogs. Every button, chip and swipe action is a pill (height/2); Send is a 44dp circle.
- **Spacing (dp):** 4, 8, 12, 16, 20, 24, 28. Component internals may also use 1, 6, 10, 14, 18 exactly where §6 says so. Screen gutter is 24 (rows, messages, titles); floating controls (composer, approval card, menus) sit 12 from the edge.
- **Elevation:** FAB 6dp shadow; menu 8dp shadow (light) or 1dp `hairline` border (dark); held row and sheets no shadow. Tonal elevation 0 everywhere (`surfaceTint = Transparent`).

## 5. Icons

Material **Rounded** only, from `androidx.compose.material:material-icons-extended` (add to `libs.versions.toml` and
app deps; BOM-managed; R8 strips unused). The complete set:

| Icon | Where | Size |
|---|---|---|
| `Icons.Rounded.ChevronLeft` | Back | 24 |
| `Icons.Rounded.ChevronRight` | Tool chip trailing | 14 |
| `Icons.Rounded.MoreHoriz` | Chat options | 22 |
| `Icons.Rounded.Add` | New-thread FAB | 28 |
| `Icons.Rounded.ArrowUpward` | Send | 20 |
| `Icons.Rounded.Check` | Done tool (14/16), selected model (20) | 14 to 20 |
| `Icons.Rounded.Close` | Failed tool, error row | 14 to 16 |
| `Icons.Rounded.ExpandLess` | Collapse tool card | 18 |
| `Icons.Rounded.ExpandMore` | Model chip | 14 |
| `Icons.Rounded.Settings` | Threads header, end (**derived**: the mocks drop the gear, but Settings needs an entry point) | 22 |

- Spinner: `CircularProgressIndicator(strokeWidth = 2.dp)` at 14 to 16dp in `muted` (20dp for screen loading).
- Icons are `muted` unless they are the main action (ink) or a failure (`destructive`).
- RTL: flip the chevrons with `Modifier.graphicsLayer { scaleX = -1f }`.
- No emoji or text glyphs as icons: the current `▸ ▾ ✓ ✕ ●` all go.

## 6. Components

### 6.1 Headers
- **List screen** (Threads, Settings, setup screens): title `headlineSmall`, padding start 24, top 28, bottom 12. No subtitle, no divider. Optional trailing 44dp icon button at end 12. Sub-screens put a 44dp ChevronLeft at start 12 before the title (title then starts 4 after it).
- **Chat:** row padding top 20, start 12, end 12, gap 4. Back = 44dp IconButton, ChevronLeft 24, `ink`. Title column: `titleMedium` 1 line ellipsis, subtitle `labelSmall` `muted` 1dp below. Options = 44dp IconButton, MoreHoriz 22, `muted`; while its menu is open it gets a `fill` circle and turns `ink`.
- **Chat subtitle rule (derived):** `"{model} · {workspace}"`, plus `" · running"` while a run is going and `" · always allow"` when that setting is on (a safety state; keep it visible).
- Tapping the chat title does nothing. The pencil icon goes; Rename lives in the options menu.

### 6.2 Thread row (fixed slots)
- `Row`, `heightIn(min = 48)`, horizontal padding 24, gap 12, vertically centred. No background, border or card.
- Slots: (1) title, `titleSmall`, `weight(1f)`, 1 line ellipsis; (2) status word, `labelSmall` `muted`, no shrink; (3) **dot slot, always a 7dp circle**: `attention` when the thread needs the person, else `Color.Transparent`. Never remove the slot.

| `ThreadStatus` | Word | Dot |
|---|---|---|
| NeedsApproval | Approve | red |
| NewReply | New reply | red |
| Running / Failed / Stopped / Interrupted | Running / Failed / Stopped / Interrupted | none |
| none | relative age: now, 5m, 3h, 1d, Mar 4 | none |

- Model and workspace leave the row; they live in the chat header.
- Semantics: one merged node; `contentDescription = "{title}. {spelled-out status: Needs your approval / New reply / Running / … / Updated 3 hours ago}"`; `onLongClickLabel = "Options"`; `customActions = [Rename, Delete]`. The dot is `clearAndSetSemantics {}`.

### 6.3 New-thread FAB
- 60 x 60, radius 20, `ink` fill, Add 28 in `onInk`, 6dp shadow. End 20, bottom 28 plus the nav-bar inset. `contentDescription = "New thread"`.
- Thread list bottom content padding 104dp so the last row clears the FAB. The full-width "New thread" button goes.

### 6.4 Long-press menu (thread)
- Long press with `HapticFeedbackType.LongPress`.
- Held row: `fill` background, radius 16, inset 8 horizontally (inner start padding 16 so the title stays at x = 24), drawn above the scrim.
- Scrim: `scrimWash` over the whole screen including the FAB; tap dismisses.
- Menu: width 200, radius 20, inner padding 6, `raised`, menu shadow. Anchored at start 24 directly below the held row; opens above it if there is no room.
- Items: `heightIn(min = 48)`, horizontal padding 14, press highlight `fill` with radius 14, menu-item type, start-aligned. Thread menu: **Rename**, **Delete** (`destructive`).
- Rename swaps the row for the inline `RenameField` (keep it inline: `Components.kt` documents that dialog text fields never finished measuring in UI tests). Delete opens the confirm dialog (§6.12); it removes files, so no instant delete.

### 6.5 Swipe actions (thread)
- Drag the row face left to reveal actions underneath. Two anchors: 0 and -190dp. A fling or a past-half drag opens; opening another row, scrolling or tapping the face closes. Swipe right does nothing.
- Actions: end-aligned 12 from the end, vertically inset 4, gap 6. Each pill: height 40, horizontal padding 16, radius 20, `labelMedium`. **Rename**: `fillHigh` + `ink`. **Delete**: `destructiveContainer` + `onDestructiveContainer`. Touch target is the full 48dp row height.
- The face keeps the `background` fill so it covers the actions.

### 6.6 Messages
- List padding horizontal 24, top 12; **gap 16** between rows (the chip sits 12 above the text that follows it). Auto-scroll to the end on new items or streamed text unless the user has scrolled up more than one screen.
- **User bubble:** end-aligned, `widthIn(max = 80%)`, `fill`, padding 10 vertical / 14 horizontal, `bodyMedium`. Corners: top-start 20, top-end 20, bottom-end **6**, bottom-start 20.
- **Assistant:** no bubble, no fill. `bodyLarge`, start-aligned, `widthIn(max = 92%)`, inside `SelectionContainer`.
- Screen readers: prefix each message's `contentDescription` with "You said: " or "Kamal said: " (replaces the removed visible labels).
- Inline code: text in single backticks becomes an `AnnotatedString` span with `KamalType.code` and background `fill`. A span cannot carry the mock's 6 radius and padding; the square span is accepted.
- Code block: a triple-backtick fence renders as a block, `inset` fill, radius 14, padding 10/12, `codeBlock`, horizontal scroll. No other markdown.

### 6.7 Tool-call chip that expands into a card
A `ChatRow.ToolGroup` renders in one of two forms.
- **Chip:** start-aligned, `heightIn(min = 36)`, horizontal padding 12, pill (radius 18), `chip` fill, gap 8: leading 14dp status icon, summary in `bodySmall` `ink`, trailing ChevronRight 14 `muted`. The leading icon is Check (`muted`) when all calls succeeded, Close (`destructive`) when any failed, or a 14dp spinner while one runs. Touch target grows to 48 via `minimumInteractiveComponentSize()`.
- **Card:** full width, `raised`, radius 20, padding 14 vertical / 16 horizontal, 1dp `hairline` ring (light only).
  - Header: `heightIn(min = 28)`, label `labelMedium`, ExpandLess 18 `muted` at the end. Tapping it collapses to the chip.
  - 1dp divider in `chip`, 6 below the header.
  - Call rows: padding 8 vertical, gap 10, `bodySmall`: 16dp icon slot (Check `muted` / Close `destructive` / spinner), label 1 line ellipsis, trailing `labelSmall` `muted` meta ("failed" on error, else empty).
  - Tapping a call row toggles its output below it: `inset`, radius 14, padding 10/12, `codeBlock`, max 20 lines then scroll, selectable.
- **Which form:** a group with a running call shows as the **card** headed "Working…". When it finishes it collapses to the **chip** unless the user opened it by hand. Animate with `animateContentSize(tween(200))`, cross-fading fill and radius.
- Semantics: chip has `Role.Button`, `stateDescription` "Collapsed"/"Expanded", `contentDescription = "Tool calls: {summary}"`.

**Wording (derived).** Built from `ChatItem.ToolCall.name` and its main argument (parsed from `summary`'s `k=v`); paths show basename only.

| Tool | Running row | Done row | Chip part |
|---|---|---|---|
| `read_file` | Reading `<path>` | Read `<path>` | Read N file(s) |
| `list_dir` | Listing `<path>` | Listed `<path>` | listed N folder(s) |
| `grep` | Searching "`<pattern>`" | Searched "`<pattern>`" | searched N time(s) |
| `edit_file` / `write_file` | Editing / Writing `<path>` | Edited / Wrote `<path>` | edited N |
| `run_command` | Running `<command>` | Ran `<command>` | ran N command(s) |
| `remember` / `forget` | Saving / Removing note | Saved / Removed note | updated notes |
| other | `<name>` | `<name>` | N tool call(s) |

Join chip parts with " · " in order of first appearance, capitalise the first word, and append " · N failed" when any failed ("Read 2 files · edited 1").

### 6.8 Approval card
- Docked above the composer, not in the list. Margin start/end 12, bottom 8. `raised`, radius 28, padding top 18 / sides 18 / bottom 14, 1dp `hairline` ring (light only).
- Title row: 7dp `attention` dot, gap 8, "Allow {toolName}?" in `labelLarge`.
- Preview: 10 below the title, `inset`, radius 14, padding 10/12, `codeBlock` in `ink`, max 12 lines then scroll. Monochrome: the `-`/`+` prefixes carry meaning; **no red/green diff colours.**
- Buttons: 12 below, gap 8, each `weight(1f)`, `heightIn(min = 48)`, radius 24, `labelLarge`. **Deny** `fill` + `ink`; **Allow** `ink` + `onInk`.
- While the card shows, the composer is drawn at 60% alpha and **disabled** (new rule; today you can type). The card takes focus and announces "Approval needed: {tool}" via `liveRegion = Polite`.

### 6.9 Composer
- Margin start/end 12, bottom 20, plus `imePadding()` and the nav-bar inset. `fill`, radius 28. Built from `BasicTextField` + `decorationBox`, never `OutlinedTextField`.
- **Collapsed** (unfocused and empty): one row, padding top/end/bottom 6, start 18, gap 8: placeholder "Message" (`bodyMedium` `muted`), then the trailing control.
- **Expanded** (focused or non-empty): padding top 14, end 8, bottom 8, start 18; 2dp `ink` border. Column: text `bodyMedium`, `heightIn(min = 44)`, grows to 6 lines then scrolls, `ink` caret; then 4 below, a `SpaceBetween` row with the **model chip** and the trailing control. `animateContentSize(tween(200))`.
- **Model chip:** `heightIn(min = 40)`, horizontal padding 14, radius 20, `background` fill, model-chip type, label = model name + ExpandMore 14 `muted`, gap 6. `contentDescription = "Choose model, now {model}"`. Opens §6.10.
- **Trailing control:** Send = 44dp circle, `ink`, ArrowUpward 20 `onInk`, `contentDescription = "Send"`; with blank text it is disabled, `fillStrong` fill, icon `muted`. While running, **Stop** replaces Send: `heightIn(min = 44)`, horizontal padding 20, radius 22, `fillStrong`, `labelMedium` `ink`.

### 6.10 Bottom sheet (model picker; reused)
- `ModalBottomSheet`, scrim `scrimDark`, container `raised`, top radius 28, content padding top 12, horizontal 12, bottom 24 plus nav inset.
- Drag handle 36 x 4, radius 2, `fillStrong`, 12 above the title. Title "Model" `titleLarge`, padding top 4 / horizontal 12 / bottom 8. Helper "Used for your next messages in this thread." `bodySmall` `muted`, padding horizontal 12 / bottom 8.
- Rows: `heightIn(min = 56)`, horizontal padding 12, radius 20, gap 12; selected row `fill`. Name `titleSmall`; note `labelSmall` `muted`, 1 below. Trailing 20dp slot: Check `ink` when selected, empty otherwise.
- Note line (derived): `ModelInfo` only has `name` and `size`, so the note is the human size ("65 GB"), with " · current" on the selected model; omit when unknown. Do not invent descriptions.
- Loading: 3 placeholder 56dp rows in `chip`. Empty/error: one `bodySmall` `muted` line plus a "Retry" text button.
- Reused (derived) as `KamalSheet` for: **new-thread model choice**, **workspace choice** ("Where should it work?": "This phone" / "Files only. No shell."; each machine / "Files and a shell on your machine.") and **Notes**. These replace today's AlertDialogs.

### 6.11 Chat options menu
- Same scrim, size, shape and items as §6.4, anchored under the options button (top 72, end 12).
- Items: **Notes**, **Rename**, **Delete** (`destructive`). Notes shows a trailing `labelSmall` `muted` "Saved" when the thread has notes (replaces "Notes ●").
- Notes opens a `KamalSheet` titled "Notes" with the selectable notes or the existing empty copy, and a `destructive` "Clear" text button when notes exist. Rename shows `RenameField` inline under the header. Delete confirms, deletes, then closes the chat.

### 6.12 Buttons, dialogs, fields, settings (extrapolated; not mocked)
- **Primary button:** `ink` + `onInk`, `heightIn(min = 48)`, pill, `labelLarge`, horizontal padding 24. **Secondary:** `fill` + `ink`, same metrics. **Text:** no fill, `ink` (or `destructive`), 44dp min target. No `OutlinedButton` anywhere.
- **Confirm dialog:** `AlertDialog`, `raised`, radius 28, title `titleLarge`, body `bodyMedium` `muted`; confirm is a `destructive` text button ("Delete"), dismiss "Cancel" in `ink`.
- **Text field** (Settings, setup, RenameField): `fill` container, radius 16, no outline, 2dp `ink` ring when focused, `heightIn(min = 52)`. Label above in `labelSmall` `muted`; error below in `labelSmall` `destructive` as a sentence.
- **Section label:** `labelSmall` weight 600, `muted`, sentence case, 24 above its section. Replaces `[ SECTION ]`.
- **Switch row:** `heightIn(min = 56)`, title `titleSmall`, helper `labelSmall` `muted`. Checked track `ink`, thumb `onInk`; unchecked track `fillStrong`.
- **Banners** (crash, needs key): `raised`, radius 20, `hairline` ring, padding 16, secondary buttons. Crash text in `codeBlock` on `inset`.

## 7. States

- **Empty threads:** centred in the list area, `bodyMedium` `muted`, max width 280: "No threads yet. Tap + to start one." FAB stays.
- **Empty chat:** the existing explanatory copy, `bodyLarge` `muted`, top of the list. Composer starts expanded and focused.
- **Loading:** 20dp centred spinner for screens; placeholder rows in sheets; no skeletons for the thread list (it loads from disk).
- **Running:** subtitle " · running"; current tool group is an open card ("Working…"); Stop replaces Send; row says "Running". No full-screen progress.
- **Error:** an inline row at the end of the chat list (or above the threads): 16dp Close `destructive` + `bodySmall` `ink` text + "Retry" text button where retry applies. No red backgrounds, no red body text.
- **Needs approval:** approval card in the chat; red dot + "Approve" on the row.
- **Failed/interrupted tool:** Close + "failed" in the card; " · N failed" on the chip.

## 8. Accessibility

- **Targets ≥ 44dp.** Keep visual sizes; widen with `minimumInteractiveComponentSize()` (36dp chip, 40dp model chip, 40dp swipe pills). The dot is not interactive.
- **Content descriptions** on every icon-only control: "Back", "Thread options", "New thread", "Send", "Settings", "Choose model, now {model}". Icons beside text get `null`.
- **Never colour alone:** the dot always pairs with a word; destructive items say "Delete"; failure says "failed"; selection = Check + fill.
- **Every gesture has an alternative:** long-press and swipe actions are also `customActions` and menu items.
- **Text scaling:** all type in sp; rows use `heightIn(min = …)`, never fixed heights, so 200% font wraps rather than clips. Titles keep 1-line ellipsis.
- **Focus:** the approval card takes focus on appear; closing a menu or sheet returns focus to its anchor.
- **Motion:** ≤ 200ms; snap when the system animator scale is 0.

## 9. Compose mapping

**Theme.kt** — replace the "Swiss industrial" palette, `Hazard`, `mono(...)`, `Square` shapes and `secondary = Hazard`.
- `lightColorScheme`/`darkColorScheme` set **every** role so nothing falls back to baseline purple:
  - `primary` ink, `onPrimary` onInk; `primaryContainer`, `secondary`, `secondaryContainer`, `tertiary`, `tertiaryContainer` = fill, their `on*` = ink.
  - `background`/`surface` = background; `onBackground`/`onSurface` = ink; `surfaceVariant` = fill; `onSurfaceVariant` = muted; `surfaceTint` = Transparent.
  - `surfaceContainerLowest` raised, `surfaceContainerLow` inset, `surfaceContainer` chip, `surfaceContainerHigh` fill, `surfaceContainerHighest` fillHigh, `surfaceBright` raised, `surfaceDim` fill.
  - `inverseSurface` ink, `inverseOnSurface` onInk, `inversePrimary` muted; `outline` fillStrong, `outlineVariant` hairline.
  - `error` destructive, `onError` onInk, `errorContainer` destructiveContainer, `onErrorContainer` onDestructiveContainer; `scrim` scrimDark.
- `@Immutable data class KamalColors(attention, raised, inset, chip, fill, fillHigh, fillStrong, hairline, scrimWash, scrimDark, destructive, destructiveContainer, onDestructiveContainer)` provided through `staticCompositionLocalOf` and read as `KamalTheme.colors.*`. Screen code uses these names, not M3 role names.
- `Typography(...)` from §3 with `val Inter = FontFamily(Font(R.font.inter_regular, W400), Font(…medium, W500), Font(…semibold, W600), Font(…bold, W700))`; `object KamalType { val code; val codeBlock }`.
- `Shapes(extraSmall = 6, small = 14, medium = 16, large = 20, extraLarge = 28)` so `AlertDialog` and `ModalBottomSheet` defaults land on 28.
- `KamalTheme(darkTheme = isSystemInDarkTheme())`, no dynamic colour. Edge-to-edge; dark system-bar icons in light mode. `res/values*/themes.xml` already use #F4F4F0 / #0A0A0A.
- **Wrappers pass containers explicitly** rather than relying on role defaults. material3 1.3.1 (BOM 2024.12.01) `DropdownMenu` takes `shape`, `containerColor`, `tonalElevation`, `shadowElevation`, `border`; `ModalBottomSheet` and `AlertDialog` take `containerColor` and `shape`.

**Components.kt** — delete `Rounded = RectangleShape`, the bracketed `SectionLabel` and the `Header` divider; add:

| Composable | Spec |
|---|---|
| `ScreenHeader(title, onBack: (() -> Unit)?, trailing)` | §6.1 |
| `ChatHeader(title, subtitle, onBack, onOptions, optionsOpen)` | §6.1 |
| `AttentionDot(visible)` | always 7dp; transparent when off |
| `ThreadRow(title, statusWord, a11yStatus, attention, held, onClick, onLongClick, onRename, onDelete)` | §6.2 with semantics; wraps `SwipeReveal` |
| `SwipeReveal(state: AnchoredDraggableState, actions, content)` | §6.5. Not `SwipeToDismissBox`, which dismisses instead of revealing |
| `NewThreadFab(onClick)` | §6.3 (`FloatingActionButton`, explicit 60dp size and 20dp shape) |
| `ScrimMenu(expanded, onDismiss, entries: List<MenuEntry(label, destructive, trailing, onClick)>)` | §6.4/§6.11: full-screen `scrimWash` Box + `DropdownMenu` with §6.4 shape/colour |
| `UserBubble(text)`, `AssistantText(text)`, `codeAnnotated(text)` | §6.6 |
| `ToolGroup(group, openByUser, onToggle)`, `ToolCallRow(call)` | §6.7 |
| `describeTool(call): String`, `summarizeGroup(group): String` | §6.7 wording, pure functions, unit-tested |
| `ApprovalCard(pending, onAllow, onDeny)` | §6.8 |
| `Composer(text, onText, model, running, enabled, onSend, onStop, onPickModel)` | §6.9 |
| `KamalSheet(title, helper, onDismiss, content)`, `SheetOptionRow(title, note, selected, onClick)` | §6.10 |
| `PrimaryButton`, `SecondaryButton`, `KamalTextButton(destructive)` | §6.12 |
| `KamalTextField(label, value, onValue, error)`; `RenameField` built on it | §6.12 |
| `SectionLabel(text)` | §6.12 |

## 10. Current app vs target

**Global**
- Mono type, square corners, 2dp ink rules, hazard red as `secondary` → Inter, rounded shapes, no rules, red only per §1.4.
- Only `material-icons-core` is a dependency → add `material-icons-extended`; move `Icons.Default.*` to `Icons.Rounded.*`.
- `Header` draws a 2dp divider and a text "Back" → `ScreenHeader`/`ChatHeader` with icon Back.
- `SectionLabel` is "[ UPPERCASE ]" → sentence case, weight 600.
- Hard-coded `fontSize`/`FontFamily.Monospace` throughout → typography tokens.

**Threads (ThreadListScreen.kt)**
- Bordered 3-line cards (title, "● status", model · machine · date) with text "Rename"/"Delete" → 48dp single-line row, status word, fixed dot slot; Rename/Delete via long press and swipe.
- Full-width "New thread" button at top → FAB, bottom end.
- Server-URL subtitle and "Recent" label → removed.
- Attention = darker card border → red dot + word.
- Workspace and model pickers are AlertDialogs → `KamalSheet` + `SheetOptionRow`.
- Delete confirm AlertDialog → stays, restyled (§6.12). Crash and needs-key cards → banners (§6.12).
- Settings gear (`Icons.Default.Settings`) → `Icons.Rounded.Settings` in `ScreenHeader` (derived, not in mocks).

**Chat (ChatScreen.kt)**
- Header text "Notes"/"Notes ●" and "Back"; tap title to rename → ChevronLeft + MoreHoriz menu (Notes, Rename, Delete). Delete from chat is new: `deleteThread` + `closeChat`.
- "YOU"/"AGENT" labels, square bordered bubbles → user `fill` bubble with 6dp tail; assistant text without a bubble.
- `ToolGroupRow` mono "▸ n tool calls" + bordered `ToolCard`s → chip/card (§6.7), wording table, auto-open while running.
- `ApprovalBar` flat under a 2dp rule, outlined Deny → floating `ApprovalCard`; composer disabled while it shows.
- `OutlinedTextField` + text "Send"/outlined "Stop" → pill composer that expands on focus, ArrowUpward Send, fill Stop, model chip.
- **New feature:** changing an open thread's model. Needs `AppActions.setThreadModel(threadId, model)`, a `ChatState.model`/`ThreadMeta` update and persistence; applies from the next message.
- Notes AlertDialog → `KamalSheet`. Plain grey error text → §7 error row.

**Settings, RemoteSetup, DigitalOceanSetup (not mocked)**
- Text "Back" → ChevronLeft. Outlined fields → `KamalTextField`. `OutlinedButton` → `SecondaryButton`. Text-link actions ("Test", "Remove", "Delete now") → `KamalTextButton` (destructive ones in `destructive`). Setup log → `codeBlock` on `inset`. Host-key and machine-delete dialogs → §6.12.

**Tests (app/src/test/java/com/barelyhuman/kamal/ui/ScreensTest.kt)**
- These finders break; keep the strings reachable:
  - `onNodeWithText("Send")` → `onNodeWithContentDescription("Send")` (icon button). "Stop" stays visible text.
  - `onNodeWithText("New thread")` → `onNodeWithContentDescription("New thread")` (FAB).
  - `"Rename"` (3 uses) and `"Delete"` (4 uses) on rows → long press the row (`performTouchInput { longClick() }`) then click the menu item, or run the row's `customActions`.
  - `"Notes"` / `"Notes ●"` → open the options menu first; "Notes ●" becomes the "Notes" item with trailing "Saved".
  - `onNodeWithContentDescription("Settings")` keeps working.
- Add unit tests for `describeTool`/`summarizeGroup`, and a UI test that a row's title width is identical across all statuses (the dot slot).

---

# Implementation plan (binding for workers)

Authors: design language by Opus, Compose mapping by Sonnet, merged and reconciled here. Where §1-§10 above and this
section disagree, **this section wins**.

## Decisions

1. **Settings entry stays**: a muted 44dp `Icons.Rounded.Settings` button (`contentDescription = "Settings"`) at the end of the Threads header.
2. **Delete from inside a chat is in scope** (options menu → confirm dialog → delete → close chat).
3. **Per-thread model change is in scope**: persisted to `ThreadMeta.model`, applied from the next message, `ChatState.model` updated.
4. **Thread rows drop model/machine/date**: the machine goes in the chat subtitle (`{model} · {workspace}`) and the row's content description.
5. **Model picker is an in-composition overlay, not `ModalBottomSheet`** (Robolectric window risk, per the repo's earlier dialog-measuring problem). Same look as §6.10.
6. **Fonts**: bundle Inter as static TTFs in `res/font` (Latin subset). No downloadable fonts. If the TTFs cannot be obtained, fall back to `FontFamily.SansSerif`, keep the `Inter` symbol so it can be swapped, and say so in the PR.
7. **Icons**: add `androidx.compose.material:material-icons-extended` (BOM-managed). Release minify is off today, so log the APK-size follow-up (enable R8 or vendor the nine vectors) in the PR; do not do it in this change.
8. **Tool-group wording** follows the §6.7 table via pure, unit-tested functions.
9. **Release**: this change ships as `0.1.0-beta.3` after CI is green on main; nothing here changes versioning code.

## Frozen interfaces (do not change signatures) Interfaces frozen across workers (do not change signatures)

```kotlin
// ThreadRow.kt, SwipeReveal.kt (worker 2)
@Composable fun ThreadRow(title: String, stateText: String, stateDescription: String?, attention: Boolean,
    held: Boolean, dimmed: Boolean, onClick: () -> Unit, onLongClick: () -> Unit,
    modifier: Modifier = Modifier, menu: @Composable () -> Unit = {})          // menu is placed inside the row's anchor Box
@Composable fun SwipeRevealRow(revealed: Boolean, onRevealedChange: (Boolean) -> Unit,
    onRename: () -> Unit, onDelete: () -> Unit, content: @Composable () -> Unit)
fun threadStateText(status: ThreadStatus?, updatedAt: Long, now: Long = System.currentTimeMillis()): String   // RelativeAge.kt
fun relativeAge(updatedAt: Long, now: Long): String      // "now", "5m", "3h", "1d", "2w"
// NewThreadFab.kt (worker 3)
@Composable fun NewThreadFab(onClick: () -> Unit, modifier: Modifier = Modifier)
// Bubble.kt, ToolGroup.kt, ApprovalCard.kt (worker 4)
@Composable fun Bubble(text: String, mine: Boolean)
@Composable fun ToolGroup(group: ChatRow.ToolGroup)
@Composable fun ApprovalCard(pending: PendingApproval, onAllow: () -> Unit, onDeny: () -> Unit)
fun toolSummary(calls: List<ChatItem.ToolCall>): String  // ToolSummary.kt, pure: "Read 2 files · edited 1"
// Composer.kt, ModelSheet.kt (worker 5)
@Composable fun Composer(value: String, onValueChange: (String) -> Unit, onSend: () -> Unit, onStop: () -> Unit,
    running: Boolean, locked: Boolean, model: String, onModelClick: () -> Unit, modifier: Modifier = Modifier)
@Composable fun ModelSheet(visible: Boolean, models: List<ModelInfo>, loading: Boolean, current: String?,
    error: String?, onPick: (String) -> Unit, onDismiss: () -> Unit)
// ChatOptionsMenu.kt (worker 6)
@Composable fun ChatOptionsMenu(expanded: Boolean, onDismiss: () -> Unit, hasNotes: Boolean,
    onNotes: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit)
```
New default-bodied `AppActions` members (worker 6, only addition allowed in that interface):
`fun chooseThreadModel(model: String) {}` (applies to next messages, persists in ThreadMeta.model, updates ChatState.model),
`fun loadModels() {}` (fills `state.models` / `loadingModels` for the sheet without opening the new-thread dialog),
`fun deleteOpenThread() {}` (or reuse `deleteThread(id)` then `closeChat()` if the VM already handles an open thread; check).
`MainActivity` uses `object : AppActions by vm`, so nothing there changes.


## Dependencies: Dependency changes

1. `gradle/libs.versions.toml`: `compose-material-icons-extended = { module = "androidx.compose.material:material-icons-extended" }` (BOM-managed, 1.7.6).
   `app/build.gradle.kts`: `implementation(libs.compose.material.icons.extended)` (keep `icons.core`; extended depends on it).
   Needed because `ChevronLeft`, `ChevronRight`, `MoreHoriz`, `ArrowUpward`, `ExpandLess`, `ExpandMore` are extended-only (`Add`, `Check`, `Close`, `Settings` are core).
   Cost: release has `isMinifyEnabled = false`, so the whole extended set (~10 MB of dex) ships. Either turn on R8 for release (needs keep-rules
   check for the `:agent`/`:bootstrap` modules and kotlinx.serialization) or, cheaper and risk free, vendor the nine `Icons.Rounded` vectors as one
   `ui/KamalIcons.kt` of `ImageVector`s and skip the dependency. Recommendation: add the dependency as the mocks specify, and log the APK-size follow-up.
2. Inter font. Options:
   - Downloadable (`androidx.compose.ui:ui-text-google-fonts`): needs Google Play services and network at first use, falls back silently, and makes
     screenshot/unit tests nondeterministic. Reject.
   - System fallback only (`FontFamily.SansSerif` = Roboto): zero cost but not the approved look.
   - Bundle (recommended): `app/src/main/res/font/inter_regular.ttf`, `inter_medium.ttf`, `inter_semibold.ttf`, `inter_bold.ttf` (lowercase, underscores;
     static instances from the Inter 4.x release, subset to Latin + punctuation with `pyftsubset --unicodes=U+0020-007E,U+00A0-00FF,U+2010-2026 --layout-features='*'`,
     roughly 25-60 KB each; OFL licence text in `app/src/main/assets/licenses/Inter-OFL.txt` or `docs/`). No network, works offline, and
     `isIncludeAndroidResources = true` is already set, so `R.font.*` resolves in Robolectric.
   Fallback guard: define `Inter` as above; do not wrap in `runCatching` (font load is lazy and failures surface at draw). In case a test
   environment proves unable to load the fonts, make `Inter` an `internal var` default `FontFamily.SansSerif` set by `MainActivity`; only do this if actually hit.
   Mono: keep `FontFamily.Monospace` (the mocks use ui-monospace/SF Mono, which Android maps to Droid Sans Mono).

## Work split: Work split (disjoint files)

Order: Worker 1 first (about 20 minutes: build files + Theme tokens + Components + fonts). Workers 2-6 can start in parallel on their own files
immediately, coding to the frozen signatures in 1.2, but cannot compile until worker 1's commit (it provides `Icons` dependency, `MaterialTheme.kamal`,
`RowShape`, `bubbleShape`, `KamalMenuItem`, `Inter`). Rebase on it before the first build. Nobody else edits the files in another worker's list.

| # | Worker | Owns (only these) | Must not change |
|---|--------|-------------------|-----------------|
| 1 | Foundation | `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/res/font/*`, font licence file, `ui/Theme.kt`, `ui/Components.kt` (Header, SectionLabel, RenameField, `Rounded`, new `KamalMenuItem`), new `ui/ThemeTokensTest.kt` | `KamalTheme(content)` call shape, `Header(...)` signature, `Rounded`, `RenameField(current,onSave,onCancel,modifier)` and its `rename-field` tag, `Hazard` |
| 2 | Thread row | new `ui/ThreadRow.kt`, `ui/SwipeReveal.kt`, `ui/RelativeAge.kt`; new `ui/RelativeAgeTest.kt`, `ui/ThreadRowTest.kt`. Phase 2 (after 3-6 merge): **owns `ScreensTest.kt`** | signatures in 1.2 |
| 3 | Thread list | `ui/ThreadListScreen.kt`, new `ui/NewThreadFab.kt` | `ThreadListScreen(state, actions)`; texts of the crash card, key banner, empty state, "Where should it work?" dialog ("This phone", "Files only. No shell.", "Files and a shell on your machine."), "Delete thread?" dialog |
| 4 | Chat content | new `ui/Bubble.kt`, `ui/ToolGroup.kt`, `ui/ToolSummary.kt`, `ui/ApprovalCard.kt`; new `ui/ToolSummaryTest.kt` | `ChatRow`/`ChatItem`/`groupItems` in `:agent` (read-only); `PendingApproval` |
| 5 | Composer + model sheet | new `ui/Composer.kt`, `ui/ModelSheet.kt`; new `ui/ComposerTest.kt` | signatures in 1.2 |
| 6 | Chat screen + state | `ui/ChatScreen.kt`, new `ui/ChatOptionsMenu.kt`, `ui/AppActions.kt` (add only), `ui/AppViewModel.kt` (model change, load models, delete open thread), `ui/UiState.kt` if needed, `AppViewModelTest.kt` additions | existing `AppActions` members and their behaviour; `ChatState` field names |

Untouched on purpose: `SettingsScreen.kt`, `RemoteSetupScreen.kt`, `DigitalOceanSetupScreen.kt`, `MainActivity.kt` (re-skinned via theme +
`Rounded` + `Header`). One check for worker 1: the DigitalOcean/Settings Robolectric layout tests (equal-width stacked dialog buttons at h640) must still pass
after the Header height and `Rounded` change; run `ScreensTest` filtered to those before pushing.

## Existing tests that will break: Existing tests that will break (all in `ScreensTest.kt`; `AppViewModelTest.kt` has no UI assertions)

`AppViewModelTest` stays green as long as no existing action changes; add tests for `chooseThreadModel`, `loadModels`, delete-open-thread.
Update plan for `ScreensTest` (worker 2, phase 2). Pattern: tests use `onNodeWithText` for things that become icons; switch to `onNodeWithContentDescription`.

| Test | Breaks because | Fix |
|------|----------------|-----|
| `thread list shows threads and a key banner` | "New thread" is now an icon FAB | `onNodeWithContentDescription("New thread")`; keep banner text and `open:t1` click |
| `chat shows tool cards and the approval bar...` | `▸ write_file`, `[ ALLOW WRITE_FILE? ]` no longer exist; Allow/Deny same | folded chip text = `toolSummary` ("Wrote 1 file"), click it; then `Allow write_file?`; `Allow`/`Deny` stay; `Stop` unchanged. A pending approval keeps the group open if it has a running call, so assert "write_file" row text accordingly |
| `runs of tool calls fold into one line...` | `▸ 3 tool calls · 1 failed` / `▾ ...` | new chip text from `toolSummary` + " · 1 failed"; click to open; header shows the summary and rows show `run_command`; `finished` output now needs a click on its row |
| `typing a message sends it` | Send is an icon | `onNodeWithContentDescription("Send")`; `hasSetTextAction()` still works with `BasicTextField` |
| `notes are visible per thread`, `empty notes say so` | `Notes ●` / `Notes` moved into the options menu | click `Thread options`, then `Notes ●` (or `Notes`) menu item; then same assertions |
| `each thread in the list says in words...` | text now "Approve", "Running", "New reply", "Failed", "Stopped" (no bullet); only 2 dots | assert short labels; keep `Status: Needs your approval` contentDescription; replace `onAllNodesWithText("●")` count 5 with `onAllNodesWithTag("attention-dot")` count 2 (Approve, New reply) |
| `threads on a machine say so in the list` | row no longer shows model, machine or date | drop, or assert the machine name only in the row's contentDescription (if worker 3 adds it) and assert model/machine in the chat header instead; decide with worker 3 |
| `a thread on the list can be renamed in place`, `while renaming...`, `a blank name...`, `very long name...` | "Rename" inline link gone | open via long-press: `onNodeWithText("Fix the typo").performTouchInput { longClick() }` then `onNodeWithText("Rename").performClick()`; rest unchanged. `onAllNodesWithText("Rename")[0]` becomes the single menu item |
| `tapping the title inside a chat renames that thread in place` | title not clickable, no "Rename thread" icon | click `Thread options` > `Rename`; keep `rename-field` assertions |
| `other screens have no rename icon in their header` | still valid | leave |
| `the cog opens settings` | no cog in the mock | passes only if Settings icon is kept (recommended: keep a 44dp muted `Icons.Default.Settings`, `contentDescription = "Settings"`, at the header's trailing end) |
| Settings / RemoteSetup / DigitalOcean tests | no text changes | should stay green; watch layout assertions (`the delete machine dialog stacks...`, h640/h700 variants) |

New tests to add: long press shows Rename/Delete and dims others; swipe (`performTouchInput { swipeLeft() }`) reveals pills and Delete opens the confirm;
sheet lists models, current has a check, picking calls `chooseThreadModel`; composer chip appears only when focused (click the field first), `locked` disables Send;
`toolSummary` and `relativeAge` as plain JVM tests (no Robolectric).

## Risks: Risks and mitigations

- Robolectric and windows: `DropdownMenu` and `AlertDialog` open popup/dialog windows. The repo already hit a text-field-in-dialog measuring problem at 360/411dp.
  Menus here contain no text fields, so they are fine; the ModelSheet is deliberately in-composition. Do not use `ModalBottomSheet` without a spike test.
- Fonts under Robolectric: `Font(R.font.x)` resolves via `ResourcesCompat`; the default legacy graphics mode only needs the files to be valid TTF.
  Add a smoke test (`KamalTheme { Text("x") }` renders) in `ThemeTokensTest`. Keep ttf sizes small; the 2 GB test heap is already tight.
- Dark theme in tests: `isSystemInDarkTheme()` follows qualifiers; use the `dark` parameter of `KamalTheme` rather than `+night` so the same test config applies.
- Swipe: `draggable` + `Animatable` under the compose test clock; call `rule.waitForIdle()` after `swipeLeft()` (it advances the manual clock). The swipe must start at a
  point inside the row bounds; the 411dp width makes `swipeLeft()` default travel enough (190dp reveal). Vertical `LazyColumn` scrolling and horizontal `draggable` do not conflict.
  Ship `customActions` as the accessible alternative and test both.
- Long press: `performTouchInput { longClick() }` works with `combinedClickable`; `onLongClickLabel` also gives TalkBack its "Options" hint. `combinedClickable` is
  `@ExperimentalFoundationApi` on some 1.7.x builds; the `@OptIn` is harmless if it is already stable.
- A single `onNodeWithText("Delete")` can now match menu items in two places (settings screens have their own "Delete"); each screen is composed alone in tests, so no clash, but never compose the swipe pills and a menu together.
- Contrast: muted text 66665F on F4F4F0 is 5.0:1 and A3A3A3 on 0A0A0A is 8.3:1 (pass); red dot is never the only signal because the state text is always present.
- Real-device checks the unit suite cannot cover: edge-to-edge insets under the FAB and composer (`navigationBarsPadding` + `imePadding`), font weights actually resolving, DropdownMenu offset under the held row, swipe feel.
- Placeholder data: the mock's model notes ("Best for long tasks") and the `devbox` label are invented; `ModelInfo` fields decide what the second line shows.

