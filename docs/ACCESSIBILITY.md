# Accessibility

What the app does for TalkBack, large text, touch and motion (design section 8), what keeps each part from
regressing, and what was checked on the emulator (polish4, 25 Dec 2026).

## Covered

| Area | What the app does | Kept by |
| --- | --- | --- |
| Touch targets | Every clickable, selectable or toggleable element is at least 48 dp. Fixed in polish4: "Add name" and the person's name in People, the markup colour dots. | `TouchTargetLintTest` |
| Text size | The app's text scale applies on top of the phone's. The combined scale stops at 200% and is never smaller than the phone's own setting (`effectiveFontScale` in `Theme.kt`). Large text wraps or drops decoration instead of overlapping: a tool card's status wraps to two lines, and above 150% an empty collection card hides its icon. | `TextScaleTest` |
| Names | Every icon-only button has a label. Rail and docked-bar items say their name when their label is hidden (labels "selected only" or "never"). | `IconButtonLabelLintTest` (icon buttons), code (bar items) |
| Dot style | `DotText` and `DotCounter` draw dots or mono capitals, but TalkBack hears the spoken form, for example a full date or "3 selected". Decorative Dot rows are cleared from the tree. | code |
| Headings | Tab and pushed-screen titles (Material and Dot), section and group headers, empty-state titles, the info sheet date, the person's name, and sheet and dialog titles. | code |
| State | Header menu choices report "selected". Floating-bar items are tabs in a selectable group. The selection count is a polite live region ("Selection mode, 1 selected", then "n selected"). | code |
| Order | The viewer's top bar is read first. The bottom bar and toolbars (`BarHost`) are read last, even though they draw on top. | code |
| Grid | Each tile has custom actions: Select or Deselect, Select range to here, Share, Move to Trash, and Add to or Remove from Favorites. The grid itself has Zoom in and Zoom out (`MediaGrid.kt`). Pinch, drag-select, the scroller, crop and markup all have TalkBack alternatives. | code |
| Reduced motion | `MotionTokens.reduced` turns on with the phone's "Remove animations" or the app's Motion setting. It snaps movement and shortens fades to 100 ms. Dot's shutter, ratchet and stepped counters follow it. polish4 gated the empty-state breathing and the People review card's spring. | `DotMotionTest`, code |
| Contrast | Every accent's colour scheme, and Dot's, meets the design's contrast ratios for text and for non-text parts. | `SchemeContrastTest`, `DotSchemeContrastTest` |
| Rail | On any width but compact, top bars skip the start cutout the rail already covers, so titles line up with the content. | `TopBarInsetsLintTest` |

## Checked on the emulator

AVD `stax_test`: 1080 x 2400 px at 420 dpi, a 15,000-item synthetic library. The phone's settings were restored
after each pass.

- **Font scale.**
  - At 100%: Photos, Library, Search, Settings, Privacy, About and Open source licences.
  - At 150% and 200%: Photos, Library, Search, Settings, the viewer and the info sheet, plus Open source licences at
    200%.
  - At 200% two problems were fixed: the Favorites empty card's label overlapped its heart, and the Vault tool card's
    status was cut off.
  - At 150% and up, memory and collection card titles shorten with "..." on their one line, as designed.
- **uiautomator dumps.** No clickable element on screen was under 48 dp; the only ones flagged were partly scrolled
  off. No clickable element was left without a name.
- **Landscape** (914 x 411 dp, with the rail).
  - Library and Settings titles sat 52 dp too far right, beside the rail. Fixed.
  - The Photos grid shows 9 columns, as designed for expanded widths.
  - Unselected rail items had no name in the accessibility tree. Fixed.

## Not checked

- TalkBack itself: spoken order, live regions and custom actions are checked from code only. uiautomator shows the
  names but not the traversal order.
- Switch Access, and keyboard or D-pad focus.
- The docked bar (`navBarStyle = DOCKED`): its labels were never on screen.
- Landscape turned the other way (ROTATION_270), with the cutout on the end side. The screens use no end inset, so the
  last grid column may sit under the cutout. A fix belongs in the shell or the grid, not in these files.
- Windows 600 to 839 dp wide: no such AVD. The column logic is covered by unit tests (`LookTokensTest`).
- Real phones.
