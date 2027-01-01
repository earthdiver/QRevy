# QRevy User Guide

English | [Japanese](USER_GUIDE.ja.md)

This guide explains how to import, adjust, repair, and save a QR code in the Android app. Each small square of a QR code is called a **cell** in the app (a module in the QR code standard).

A repaired result is not guaranteed to match the original content. Verify important information by other means before using it.

## 1. Choose an input

| Input | How to open it |
| --- | --- |
| Image file | Choose **Import image** or **Select image**, then select a photo or scan. The orientation recorded in the image is applied automatically. |
| Camera | Choose **Camera** or **Take photo**, allow camera access, and capture the code. Adjust the crop, then choose **Crop and analyze**. |
| Text matrix | Choose **Import text matrix** or **TXT matrix**. Each character stands for one cell: `0`, `1`, `?`, or `*`. Start from a [text matrix template](../templates/text-matrices/README.md) to get the format and size right. |

Use an image that shows the whole QR code and the white margin around it, with cell centers clearly visible. Transparent areas are treated as white.

Each import is saved automatically (see [Save, resume, and export](#5-save-resume-and-export)).

### Quick automatic repair

If the original image cannot be read, ordinary reading also tries the standard readers on darker and brighter copies and on copies reduced to 75% and 50%. The copies are never shown or saved. When ordinary reading fails, the app first tries a short automatic repair. Turn this on or off with **Menu → Quick automatic repair**. It is ON by default, and the choice is kept for later imports. For images, if repair fails at the original size, it also tries a copy reduced to 50%.

- While it runs, choose **Detailed analysis** to stop it and adjust the grid, cells, and settings yourself.
- If ordinary reading succeeds, the content is shown. Choose **Repair** on that screen to open detailed analysis.
- When quick automatic repair is OFF, an input that cannot be read opens directly in detailed analysis.

For images, quick automatic repair turns on **Treat large uniform 0/1 regions as unknown (?)**. If no grid yields a candidate, it also tries a reading with **Estimate cells that change with position as 0/1 from their center brightness** on. If a grid corrected for a curved surface cannot be decoded, it combines this with local contrast correction and a single threshold, so that every cell is read as `0` or `1`. For text matrices, it tries both `0` and `1` for cells marked `*`, with no limit on the number of marks.

### Automatic results and retries

| Result | Next step |
| --- | --- |
| One candidate remains | Check the content and the conditions used. **Analyze in detail** continues with the settings that succeeded: the error limits and other search conditions and, for images, the grid, cell reading, and thresholds. With a blurred image, detailed analysis may not find the same candidate. Choose **Done** to keep the result. |
| Repair failed | Read the reason, then choose **Detailed analysis** to continue. The settings tried by automatic repair are not carried over; the grid is estimated again when detailed analysis opens. You can skip that estimate. |
| A time or work limit was reached, or kept the retry on an adjusted or reduced image from finishing | Choose **Retry with more time (20 seconds)**. In the second case, the original failure reason is shown as well. |
| The 20-second retry also timed out, or did not finish an adjusted or reduced image | Choose **Retry without time limits**. This is the last retry offered; it tries a copy reduced to 50%, then the original size, then an image adjusted for uneven brightness. |

A retry starts again from the same input and reuses the grid if one was found. Even without time limits, a retry can stop, for example when memory runs out. Choose **Detailed analysis** to stop a retry.

The conditions shown with an automatic result stay attached to that result; changing detailed-analysis settings does not change them. See [Understanding repair results](RECOVERY_RESULT_FIELDS.en.md) and [How quick automatic repair works](RECOVERY_STRATEGY.en.md#10-quick-automatic-repair).

## 2. Adjust the image and grid

In Classic, choose **Repair** to open the repair settings. In Modern, use **01 Repair settings**.

1. Rotate and crop the image if needed. **Rotate** turns the image by 90° or fine steps, and **Enter angle…** sets the angle directly, from −360° to 360°. The crop first frames the content that stands out from the background, or the whole image. When a single QR code is then detected, the crop moves to it with a four-cell margin and **Detected frame** appears; the app does not move a crop you have started adjusting. Drag a corner or edge to resize the crop, or drag inside it to move it. Images larger than 2600 pixels on the longer side are shown reduced. A crop that covers at most 1800 pixels of the original image on its longer side is cut from the original at full resolution, so a small code in a large photo keeps its detail; its edges are rounded inward to whole pixels. On Android, formats that cannot be read in parts, such as GIF and BMP, are cropped from the reduced image. A larger crop is reduced for analysis according to your final crop and the first content frame only, not the detected frame.
2. Use **Image adjustment** to change **Contrast** and **Brightness**, or **Invert** to swap black and white. Each item's menu offers numeric entry and reset. Tap **Before** to compare with the original tones; analysis still uses the adjusted image. **Done** closes the slider.
3. Check **QR Version**, then drag the orange corner handles to the centers of the outermost cells. Version 1 has 21 cells per side, and each higher version adds 4.
4. Check the cell values in the preview. If damaged areas are read as definite `0` or `1`, adjust the thresholds that separate white, unknown, and black.

Changing the version clears all cell edits after confirmation.

If only an outline appears, select **QR Version** again, even if the value is already correct, to show the grid. Until a Finder role is assigned, dashed provisional guides appear at all four corners.

For a code photographed at an angle, align the four corners and tap **Rectify selection to a square**. **Remove perspective correction** undoes this, and **Reset rotation** undoes only the rotation. **Detailed settings** rotates the image by 90° or fine steps, and its **Enter angle…** sets the angle directly, from −360° to 360°.

### Thresholds and unknown cells

**Set thresholds automatically** is on for image imports and recalculates the thresholds whenever the grid changes. To set a threshold yourself, move its slider or tap **Enter value** beside it, enter a value, and tap **Apply**. This turns automatic thresholds off and keeps your values until you turn the option on again. Saved work keeps both the setting and the values.

Cells whose readings are unstable also become `?`. Manual cell edits always take precedence over image readings.

- **Treat detected color clusters as unknown (?)**: Turn on when colored damage, such as ink or stickers, should be treated as unknown. Available only when color clusters are detected. OFF by default.
- **Treat large uniform 0/1 regions as unknown (?)**: Turn on when paper, glare, ink, or another object covers part of the code and that area reads as all `0` or all `1`. Areas of at least 5×5 cells, together with connected parts at least 3 cells wide, become `?`, including any finder, timing, or alignment patterns they cover. If that area is clearly darker or lighter than ordinary cells, narrower connected parts and separate groups of at least 3 cells with the same brightness also become `?`. Other small or narrow damage may not be detected; mark it as `?` yourself if needed. OFF for new work. If quick automatic repair of an image confirms exactly one candidate, it is also ON in detailed analysis. See [Detecting large uniform regions](RECOVERY_STRATEGY.en.md#detecting-large-uniform-regions) for the exact conditions.
- **Estimate cells that change with position as 0/1 from their center brightness**: A cell whose reading changes when the reading position moves slightly, because of blur or a slightly offset grid, normally becomes `?`. When this is ON, such cells are estimated as `0` or `1` from the brightness at the cell center. Estimated cells are not certain image readings, so they are treated as low confidence with a margin of 0. Try this when too many `?` cells prevent repair. Cells whose center brightness lies between the two thresholds stay `?`. To read those as `0` or `1` too, note the values from **Set thresholds automatically** and set the black and white thresholds to neighboring values midway between them. OFF by default.
- **Read cells from a locally contrast-adjusted image**: Turn on when uneven lighting, shadows, or glare make light and dark cells very different in brightness from place to place. Cells are read and the grid is corrected on a copy of the image normalized to the surrounding brightness. The displayed and saved image does not change. If quick automatic repair confirms a candidate with this reading, the setting is also on in detailed analysis. OFF by default.
- **Read cells from blur-corrected module darkness**: Turn on when defocus or camera shake makes small cells gray, leaving many `?` cells or misreadings. The app estimates the blur shape (Gaussian or a straight shake) and strength from how cells with known values, such as Finder patterns, appear, and reads each cell's darkness with the blur undone. The thresholds apply to this darkness on a scale from 0 (black) to 255 (white). With **Set thresholds automatically**, they are 64 and 191.
  - The same blur is assumed across the image. Blur from rotation or forward movement during the exposure, curved surfaces, and occlusions are not handled well. Readings are estimates from the image.
  - If quick automatic repair confirms a candidate with this reading, the setting is also on in detailed analysis, with the thresholds used. OFF by default.

### Check Finder roles

The three large squares near the corners of a QR code are **finder patterns**, shown as **Finder** in the app. A Finder role (**Top left**, **Top right**, or **Bottom left**) is its position when the code is upright, which can differ from its position in the photo.

**Repair needs at least one assigned Finder role.** Imports may assign roles automatically; check the green Finder markers.

- **Estimate grid automatically** estimates the grid and orientation again from the current image. Cell edits and their undo history carry over to the new grid. If no grid is found, the edits cannot be carried over, or the new grid conflicts with Fixed cells, the current grid and edits are kept. Check the result against the image.
  - **Prefer Finder outlines** affects only this button. The automatic estimate that opens detailed analysis works as when it is ON. The grid from the outlines is tried first, and Finder roles are assigned with it. When the outlines give no grid, the same methods are used as when it is OFF. When it is OFF, the grid from the QR code's outer boundary is tried first, followed by the Finder positions, the timing patterns, and similar evidence; the outlines are used if these settle no grid. It is ON by default. Which grid fits better depends on the photo, so if the grid does not fit, switch the option and estimate again.
- For a mirror image, turn on **Treat input image as mirrored** in the basic settings.
- To assign a role, choose **Top left**, **Top right**, or **Bottom left**, then tap that Finder. The app finds its center and asks for confirmation if the tap is outside the pattern or the pattern is only partly detected. If no Finder can be detected, the role is assigned to the nearest Finder guide without moving the grid.
- To remove a Finder, choose **Clear** and tap its green marker. To remove a role assigned without a detected center, use **Clear role without a center**. Removing all roles clears the orientation but keeps the corners and cell edits.
- You do not need to assign a hidden Finder. A wrong role can prevent recovery, so assign only roles you can identify.

When the Finders show whether black and white are reversed, that takes precedence over the **Auto**, **Normal**, and **Inverted** setting. Manually entered cell values do not change.

### Grid correction

- **Correct grid using LM** fits the grid to the patterns in the image with the Levenberg–Marquardt (LM) method. It is ON for new work. After the corners, version, and orientation are set, check the corrected grid. Correction pauses while you move a corner and is recalculated after the move or a change to the version or mirror setting. The adjusted corner positions are saved as the new reference before recalculation. If the bottom-right corner drifts after correction, place it on the center of the bottom-right cell: LM and curved-surface correction then use that position as a reference point until the grid is estimated again. The other corners follow their Finders, so a position you set there is used as a reference point only when that Finder is too damaged to measure. While you move a corner step by step with the arrows, LM correction follows each step, and curved-surface correction is recalculated once you pause. Turning both LM and curved-surface correction OFF restores that reference grid and keeps cell edits.
- **Correct grid for curved surfaces** bends the grid to follow curved paper or labels. It is OFF by default. If several corrections are found, choose one under **Distortion: candidate**. On a bent symbol with one hidden Finder, estimate the corners first, for example with **Estimate grid automatically**, and then turn this on: a grid that followed the bending from the other two Finders may then be among the candidates. Moving a corner removes it. If the repair still fails, turning on **Treat large uniform 0/1 regions as unknown (?)** or **Read cells from a locally contrast-adjusted image**, or turning **Correct grid using LM** off, may help. Repair uses the grid shown in the preview. If no correction can be made, a message appears and the straight grid is used. It can be combined with LM correction. See [Distortion correction](RECOVERY_STRATEGY.en.md#distortion-correction) for how candidates are chosen.

## 3. Edit cells

In Classic, long-press **Edit cells (long press)**. In Modern, choose **Edit cells** or **02 Cells**. Tap a cell and choose a value; the arrow buttons move to the neighboring cell. **Open large editor** gives a larger editing area with more tools, such as **? brush 3**, **? 3×3**, **? 7×7**, and **Codewords**, which shows codeword boundaries.

| Value | Meaning |
| --- | --- |
| `0` | White (with normal black and white) |
| `1` | Black (with normal black and white) |
| `?` | Unknown: the cell cannot be read reliably |
| `*` | Unknown, and both `0` and `1` are tried first during repair ([priority search](#priority-search-with-)) |

| Tool | Use |
| --- | --- |
| **▱** | Drag to select a rectangle, then set a value or an edit type for all selected cells. |
| **0 brush**, **1 brush**, **? brush** | Drag across cells to set that value. |
| **? 5×5** | Tap to mark a 5×5 area as unknown. |
| **1 cell** | Go back to selecting one cell at a time. |
| **Undo**, **Redo** | Undo or redo an edit. |

Each edited cell has an edit type:

| Edit type | Effect |
| --- | --- |
| **From image** | Removes the edit and uses the value read from the image. |
| **Tentative (correctable)** | Uses your value but lets repair correct it. |
| **Fixed (no correction)** | Rejects candidates that conflict with your `0` or `1`. |

Changing an image-derived value to a different `0` or `1`, or changing `?` or `*` to `0` or `1`, makes it Fixed. For a value you are unsure of, enter it and then choose **Tentative (correctable)**. Editing an existing tentative `0` or `1` keeps it tentative. To fix a value read from the image, select the cell and choose **Fixed (no correction)**. `?` and `*` cannot be Fixed. To remove an edit, choose **From image**; entering the image's value again does not remove it.

Cyan solid squares mark fixed cells, dashed squares mark tentative cells, and yellow circles mark selected cells. **Highlight edited cells** changes only the display. Edits are kept when thresholds change and when work is saved and reopened.

To let repair correct fixed cells as well, turn on **Allow recovery candidates that conflict with fixed 0/1 values (as for tentative cells)** in **Details** (OFF by default). The cells stay marked as Fixed.

### Priority search with `*`

Mark an unknown cell with `*` when you want repair to try both `0` and `1` for it first. You can mark only data and error-correction cells, after the corners and orientation are set. If a selection includes a cell that cannot be marked, no cell in that selection changes.

**Priority search cell limit** in **Details** can be set from 4 to 14 cells (default 4). Each additional mark doubles the number of combinations to try, so repair can take much longer. If more cells are marked than the limit allows, remove marks or raise the limit before repairing.

| Situation | Limit on `*` marks |
| --- | --- |
| Text matrix import and quick automatic repair, with quick automatic repair ON | No limit (time and memory limits still apply) |
| Text matrix import with quick automatic repair OFF | 14 |
| Repair in detailed analysis | The **Priority search cell limit** setting |

Changing the orientation removes `*` marks from cells that are no longer data or error-correction cells; those cells stay `?`.

## 4. Repair and check results

Choose **Save & repair** in Classic or **Repair** in Modern to save the work and start repair. **Save** saves without repairing.

The progress dialog shows the elapsed time and the number of candidates found. **Interrupt repair** stops the repair and keeps the candidates found so far. List decoding (a search beyond the usual error-correction range) can use up to 10 minutes per repair in total; other searches add to this time. Candidates found before a timeout or a memory shortage are also kept.

A **validated candidate** has passed the QR structure checks and your input conditions. Its content may still fail to decode.

1. Read the recovered content. If several candidates remain, open **Candidate contents** to compare their full text, and tap one to select it.
2. Check the conditions and how the search ended in the result summary. **Show diagnostics** shows disagreements with your input and records of other trials. A single candidate or a completed search does not prove that the result is correct.
3. Open **Show detailed results** and tap a cell to see its value and why it was repaired. **Show same codeword** highlights the other cells in the same codeword (a group of 8 bits). **Data** shows the bits and hexadecimal (HEX) values.

**Data** first shows **After constraints/RS**, **After unmasking**, and **Hex / Binary** for a successful repair, or **Before constraints/RS**, **After unmasking**, and **Partial info** for a failed one. Partial information is not validated.

**Unmask** changes only the display, not the saved QR image. If no mask could be confirmed, the display may not change.

The highlighted **Analyze additional segments after terminator** action appears near the result content when a candidate has noncanonical padding or an eligible attempt failed payload validation. It lets you examine data after the end marker. Choose a proposed starting position to compare interpretations. **Show/hide raw tail bits and HEX** shows the raw bits from the end marker, the next byte, or a bit position you enter. These interpretations are not validated results.

See [Understanding repair results](RECOVERY_RESULT_FIELDS.en.md) for what the results, fields, and cell colors mean, and [QRevy recovery strategy](RECOVERY_STRATEGY.en.md) for how candidates are searched.

## 5. Save, resume, and export

Work is saved automatically when you import and when you start repair. Up to **20** saved works are kept; when there are more, the least recently saved work and its source image are deleted.

Tap an entry in **Saved work** (Modern) or **Recent work** (Classic) to resume it. Touch and hold an entry to delete it, or use **Delete all**. If you delete the work that is open on the screen, you can keep working; saving it again creates a new entry.

**Operation history** keeps up to **40** states of a work; memory and file-size limits can reduce this. When you reopen a state saved after repair, its candidates are calculated again. If the previously selected candidate is not found again, no result is selected and the reason is shown. Results of quick automatic repair are recalculated with the conditions saved with them.

### Export and privacy

- **Save pre-repair TXT matrix** at the bottom of **Details** saves the current cell values, including unsaved edits and `*` marks, as a `0/1/?/*` text file that you can import with **TXT matrix**. Edit types, history, and settings are not saved in the file.
- **Copy content** copies the complete recovered text to the clipboard.
- **Save PNG** saves the selected validated candidate as a PNG (Portable Network Graphics) image. A failed attempt cannot be saved as a repaired QR code.

Saved work stays in app-private storage and is excluded from Android backup and device transfer. It is not encrypted. Exported images and text matrices are saved outside the app, so check the sharing and backup settings of the destination. See [Privacy](../PRIVACY.md) and [Security](../SECURITY.md).

## 6. Choose advanced settings

Open **Details**. Start with the default values, and change a setting only when the preview or the results give a reason.

QR codes use **Reed–Solomon (RS)** error correction. Codewords (groups of 8 bits, also called symbols) are corrected in groups called **RS blocks**.

If you know the error-correction level or the mask, select it under **ECC: Auto** or **Mask: Auto** in the repair settings. Otherwise leave **Auto** selected.

| Setting | Default | When to use it |
| --- | --- | --- |
| **Automatically fine-tune sampling position** | OFF | The corners are close but cells may be read off-center. Nearby positions are also tried, with the same version and orientation. Repair takes longer. |
| **Partial-bit search / dimension limit** | 12 bits | A per-RS-block limit. It applies both to the number of unknown bits given trial values and to the degrees of freedom left after the RS conditions narrow the possibilities (the number of bits that can be chosen independently while satisfying the conditions). For example, 60 unknown bits with 4 remaining degrees of freedom need only 2⁴ = 16 combinations. Choosing 13 or 14 bits widens the search, but each extra bit doubles the maximum number of combinations. |
| **Known-bit error search** | OFF | Some readable cells may be wrong as well as others being unknown. After ordinary repair, up to 1 or 2 wrong bits are searched for across the whole QR code. |
| **List-decoding extension (symbols)** | +1 | Searches beyond the usual error-correction range. Under **Extra errors beyond conventional RS**, choose OFF or +1, +2, or +3 codewords per RS block. Higher values can take much longer and do not always find more candidates. |

Searches also have time and memory limits, so raising a setting does not guarantee that every combination is checked. See [Search completion and omissions](RECOVERY_RESULT_FIELDS.en.md#search-completion-and-omissions) and [QRevy recovery strategy](RECOVERY_STRATEGY.en.md).

### Error limits

**Format-information error limit** limits disagreements with the known cells that record the error-correction level and mask. **Known data/ECC bit error limit** limits disagreements with known data and error-correction cells. Unknown cells are not counted. For example, with a 3-bit limit, a candidate that differs from four or more known cells is rejected. A lower limit is stricter but can reject the correct result if some cells were misread.

Both settings offer **Default**, **Exact match (0 bits)**, **Strict**, **Relaxed**, **Manual**, and **Unlimited**, and show the resulting number of bits. Editing the number or using ± selects **Manual**; choose **Apply** to confirm.

| Choice | Format information | Data/ECC (rounded up) |
| --- | --- | --- |
| **Default** | 6 bits | 5% of all data/ECC bits |
| **Strict** | 6 bits | 0.875% |
| **Relaxed** | 9 bits | 10% |

Presets are recalculated when the version changes; **Manual** keeps your number. Even with **Unlimited**, fixed cells stay protected and explicitly selected QR settings still apply. See [Input agreement and QR settings](RECOVERY_RESULT_FIELDS.en.md#input-agreement-and-qr-settings) for the cells that are not compared.

List decoding also allows at most 5% of the data/ECC bits to disagree, or the data/ECC limit if that is lower. A data/ECC limit of 0 bits turns list decoding off.

### Assume UTF-8 text in Byte mode

UTF-8 is a common Unicode text encoding. Turn this on when the code is known to contain UTF-8 text in Byte mode without a declared encoding. Candidates that are not valid UTF-8 are excluded, and the rest are read as UTF-8. An encoding declared in the QR code takes precedence. Leave it OFF (the default) if other encodings or binary data are possible.

### Force single-segment terminator and padding

A **segment** is a part of the QR data written in one encoding mode (Numeric, Alphanumeric, Byte, or Kanji). After the data, a QR code has a **terminator** (end marker) followed by **padding** that fills the remaining space.

Turn on **Force single-segment terminator and padding** only when you know the data is a single segment. The app then fills and corrects the terminator and padding from the segment's mode and length, which must be readable or covered by `*` marks. Do not use it for data with several segments, a message split across several QR codes (Structured Append), or data with extra headers such as ECI or FNC1. Leave it OFF if you are unsure.

Even when it is OFF, errors in the terminator and padding can be corrected within the data/ECC error limit. In detailed repair, when it is OFF, a candidate with a valid, nonempty payload can also be retained when its post-terminator data differs from canonical padding, but only if conventional RS can correct the entered cells directly. Other searches require canonical padding. The result displays a note, and canonical-padding candidates rank higher when content-decoding status is equal. Post-terminator data remains available through **Analyze additional segments after terminator** and is not added to the main content.

Quick automatic repair requires canonical post-terminator padding during both search and final validation. Use detailed repair to inspect candidates with noncanonical padding.

If no candidate can be decoded and forcing looks likely to help, the app offers **Retry this time only**. This runs the repair once with forcing without changing the setting; the condition is saved in the history. The offer is not repeated for the same input and settings, and is not shown after you interrupt a search.

## 7. Appearance and diagnostic information

- **Menu → Language** switches between Japanese and English. Until you choose, the app uses Japanese if the device language is Japanese, and English otherwise.
- **Menu → Appearance (next launch)** switches between Classic (default) and Modern. The change takes effect the next time the app starts.
- Modern has three tabs: **01 Repair settings**, **02 Cells**, and **03 Result**. **03 Result** is available once a result exists and shows that result until the next repair.

Switching tabs and rotating the screen keep unsaved settings, cell edits, and Undo/Redo history. Choose **Save** or run repair to save them. If you leave the settings with unsaved changes, the app asks before discarding them.

### Copy diagnostic information

Debug builds (such as the one built from the [README](../README.md) instructions) have **Menu → Developer menu → Quick automatic repair diagnostics**. Choose **Copy diagnostics** to copy the processing record for a bug report. Copy it before rotating the screen, reopening work, or closing the app.

## 8. Saved-work compatibility

The app saves work in its own format (QRR). This version writes format version **46** and opens versions **23–46**; other versions cannot be opened. When you open work saved in an older format, settings that the older format did not record are set as follows.

| Format versions | Item | Value when opened |
| --- | --- | --- |
| 23 | Partial-bit search / dimension limit | 12 bits |
| 23–24 | Treat input image as mirrored | OFF |
| 23–25 | List-decoding extension | +1 |
| 23–26 | **Retry this time only** | Not recorded; the saved setting of **Force single-segment terminator and padding** applies |
| 23–27 | Known-bit error search | OFF |
| 23–29 | Correct grid for curved surfaces | OFF |
| 23–30 | Selected preview grid | Not recorded |
| 23–31 | Assume UTF-8 text in Byte mode | OFF |
| 23–32 | Image sampling margins used for temporary erasures | Not recorded |
| 23–33 | Correct grid using LM | OFF |
| 34 | Correct grid using LM | ON only if a selected LM grid was saved |
| 23–35 | Conditions of quick automatic repair | Not recorded separately; the saved advanced settings apply |
| 36 | Quick automatic repair trial that assumes the read data/ECC bits are correct | Not recorded |
| 36–37 | Quick automatic repair trial that combines the UTF-8 and single-segment assumptions | Not recorded |
| 36–38 | List-decoding extension used by quick automatic repair | +1 |
| 23–39 | More than 14 `*` marks from a text matrix import, and the mark positions used by quick automatic repair | Not recorded |
| 23–40 | **Default** data/ECC error limit | Opened as **Manual** with the bit count that applied when the work was saved |
| 23–42 | Treat large uniform 0/1 regions as unknown (?) | OFF |
| 23–43 | Estimate cells that change with position as 0/1 from their center brightness | OFF |
| 23–43 | Read cells from a locally contrast-adjusted image | OFF |
| 23–44 | Corners placed by hand, used as correction reference points | Not recorded; move the corner again to use it |
| 23–45 | Read cells from blur-corrected module darkness | OFF |

For work from format 23–40, selecting **Default** again applies the current 5% limit.
