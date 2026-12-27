# QRevy PWA User Guide

English | [Japanese](USER_GUIDE.ja.md)

QRevy PWA (Progressive Web App, a web app that can be installed from a browser) recovers damaged QR codes from images or from cell values you enter. It supports QR Code Model 2, versions 1–40.

Each small square in a QR code is called a **cell** in this guide; the QR specification calls it a module. Some controls in the English interface also use "module".

A recovered candidate is not guaranteed to match the original content. Independently verify important information before using it.

## 1. Open the app

Open the app's HTTPS address in a browser on iPhone, Android, or a desktop computer. Installation is optional. To launch the app from your home screen or app list, install it as follows.

| Device and browser | Installation |
| --- | --- |
| iPhone, Safari | Choose **Share → Add to Home Screen**. |
| Android, Chrome | Choose the installation option in the browser menu and follow the prompts. |
| Desktop, Chrome | Use the install icon in the address bar, or **Cast, save, and share → Install page as app** in the browser menu. |

Menu names and installation support vary by browser. See Google's instructions for [Android](https://support.google.com/chrome/answer/9658361?hl=en&co=GENIE.Platform%3DAndroid) and [desktop](https://support.google.com/chrome/answer/9658361?hl=en&co=GENIE.Platform%3DDesktop). On a desktop computer, read "tap" in this guide as "click".

Loading the app for the first time and receiving updates require a connection. Before going offline, open **Menu → Help** and check that **Offline ready** is shown.

| Control | Purpose |
| --- | --- |
| Language button at the top | Switches between English and Japanese. |
| **Menu → Help** | Version information, licenses and privacy, and **Appearance (next launch)** for choosing Classic or Modern. |

## 2. Choose an input

Choose **Menu → Home** to open an image or workspace. Your current work is kept; **Return to current workspace** takes you back to it. To resume saved work, choose **Open a saved workspace**.

| Input | Action |
| --- | --- |
| Photo or scan | Choose **Select image**, then a file of up to 32 MiB. |
| Camera | Choose **Take photo**. Camera availability and the capture screen depend on your device and browser. |
| Text matrix | Choose a text file with **TXT matrix**, or open **Paste a text matrix**, paste the text, and choose **Import text matrix**. |
| Saved workspace | Choose **Workspace** and open a `.qrpwa` or `.qrr` file. |

Use an image that shows the whole code and its surrounding white margin, with individual cells distinguishable. On the crop screen, the selection first frames the content that stands out from the background, or the whole image. When a single QR code is then detected, the selection moves to it with a four-cell margin and **Detected frame** appears; the app does not move a selection you have started changing by dragging, entering numbers, or **Select all**. Drag a corner or edge to resize the selection, or drag inside it to move it, then choose **Crop and analyze**. Reduction for analysis depends only on your final selection and the first content frame, not on the detected frame. There you can also rotate the image with **Right 90°** and adjust brightness, contrast, and black/white inversion; **Before** shows the original tones for comparison without undoing your adjustments.

The initial selection surrounds the detected code with a margin, or covers the whole image if no code is detected. Narrowing the selection does not lower the analysis resolution below that of the initial selection.

A text matrix uses one character per cell: `0`, `1`, `?`, or `*`. It has as many rows as characters per row: 21 × 21 for version 1, 25 × 25 for version 2, and so on. Do not include spaces or separators. The [text matrix templates](../../templates/text-matrices/README.md) have the correct size for each version.

To adjust a text matrix as an image, choose **Adjust as an image (new workspace)**. This creates an image from the matrix and carries over your cell edits. The original workspace remains available from **Open a saved workspace**.

### Quick automatic repair

**Quick automatic repair** on the input screen is enabled by default. The setting is kept across launches and applies to later image, camera, and text matrix imports.

For images and camera input, the app first tries ordinary QR reading. If the original image cannot be read, it also tries the standard readers on copies with local contrast correction, brightness adjustment, edge sharpening, or reduction, for up to about 1.5 seconds. The copies are never shown or saved, and the reader name notes the copy that was read. If it succeeds, the decoded text is shown with **Copy content**, **Detailed analysis**, and **Close**; this text is not a repair candidate. **Ordinary reading result** shows it again while the workspace is open. If ordinary reading fails, the app tries a short automatic repair. If Quick automatic repair is disabled, an unreadable input opens in the repair settings instead.

Quick automatic repair of an image turns on **Treat large uniform 0/1 regions as unknown (?)** (see [Tones and reading](#tones-and-reading)). If no grid yields a candidate, it also tries a reading with **Estimate cells that change with position as 0/1 from their center brightness** on. If a grid corrected for a curved surface cannot be decoded, it combines this with local contrast correction and a single threshold, so that every cell is read as `0` or `1`.

To stop automatic repair and adjust the grid or cells yourself, choose **Detailed analysis** during processing. If loading is still in progress, the screen changes when it finishes.

| Result | Next action |
| --- | --- |
| One candidate remains | Review its content and conditions. Continue to detailed analysis if needed. |
| Repair failed | Review the reason, then check the grid or cells in detailed analysis. |
| A time or work limit was reached | Choose **Retry with more time (20 seconds)**. |
| The 20-second retry also ran out of time | Choose **Retry without time limits**. No further retry is offered. |

A retry starts again from the same input and settings as the import. If the grid could not be estimated during import, the retry estimates it again; later retries reuse an estimated grid. Even without time limits, a retry can stop, for example when memory runs out.

Candidates found by automatic repair remain available under **Repair result** even when no single result is selected. Choosing another candidate there changes only what is displayed.

When exactly one candidate is confirmed, detailed analysis takes over the settings that succeeded: the error limits and other search conditions and, for images, the grid, orientation, black/white interpretation, cell reading, and thresholds. Otherwise, the settings tried by automatic repair are not carried over, and it starts from the grid, thresholds, and Finder roles estimated during import, or from the grid estimated during a retry. If no Finder role was assigned automatically, assign one before repairing (see [Finder roles and orientation](#finder-roles-and-orientation)).

The history records the conditions under which each candidate was found, and reopening that history entry recalculates candidates under those conditions. Repairing after changing detailed settings uses the new settings.

To record diagnostics for a bug report, enable **Record quick automatic repair diagnostics** before importing. Then open **Quick automatic repair diagnostics** in the repair result and choose **Copy diagnostics**.

## 3. Adjust the image and grid

The repair settings are grouped under **Grid and orientation**, **Assign Finder centers and logical roles**, **Grid correction**, and **Module sampling**, followed by **Additional image adjustments** and **Detailed recovery settings**.

### Version and corners

1. Select **Image** above the preview, then check **QR version**. Version 1 has 21 cells per side, and each higher version adds 4.
2. Drag the orange corner points to the **centers of the outermost cells**, not to the outer edge of the code or its margin.
3. For fine adjustment, choose **Adjust corners with magnifier**, select a corner and a step size, move it with the arrows, and choose **Apply**. Cancel discards the changes made in that dialog.
4. Select **Modules** and check that the grid matches the image.

Use **＋** / **−** to zoom, **Pan/zoom** to move the image, and **Fit** to show the whole image. On a touch screen, you can also pinch and drag with two fingers.

**Estimate grid automatically** estimates the grid again from the image. Check its result against the image. While **Prefer Finder outlines** below the button is on, which is the default, the grid from the outlines is tried first, and Finder roles are assigned with it. When the outlines give no grid, the same methods are used as when it is off. When it is off, the grid from the QR code's outer boundary is tried first, and the outlines are used if the other methods settle no grid. If the grid does not fit, switch the option and estimate again.

**Changing the version clears cell edits**, so check it before editing cells. To choose a version manually, compare the overlaid Finder and timing-pattern guides with the image. Finder patterns are the three large squares near the corners; timing patterns are the rows of alternating black and white cells between them. When parts of the image are missing, the guides alone may not identify the version.

For a code photographed at an angle, align the four corners and choose **Rectify selection to a square**. **Remove perspective correction** undoes it. Finder assignments and cell edits are kept.

### Finder roles and orientation

A Finder role tells the app which corner of the upright QR code a Finder belongs to. This can differ from its position in the photo. Recovery requires a confirmed orientation, set by automatic estimation or by at least one Finder role. If **Assign a Finder role.** is shown, assign one.

- **Assign a role:** under **Assign Finder centers and logical roles**, choose **Top left**, **Top right**, or **Bottom left**, then tap the center of that Finder. If the app asks for confirmation, check the message; Cancel keeps the previous state.
- **No detectable center:** if an estimated or adjusted grid is available, the role is assigned without a measured center, and the corners stay movable.
- **Remove a role:** choose **Clear**, then tap the green Finder marker. A role assigned without a center is removed with **Clear role without a center**, which appears between the **Assign Finder centers and logical roles** heading and the role buttons.
- **Mirror image:** enable **Treat input image as mirrored** under **Grid and orientation**.

Corners with a measured Finder center are green and cannot be dragged; orange corners can. Green does not indicate reading confidence.

**Classification**, directly below the preview, shows the current counts of `1`, `0`, `?`, and `*`.

### Tones and reading

Thresholds separate black, white, and unknown readings. **Set thresholds automatically** under **Module sampling** is on by default. To set them yourself, use the sliders or number fields for **Black maximum** and **White minimum**. Values are image brightness from 0 to 255; brightness between the two values is read as unknown. For example, 96 and 160 make intermediate tones unknown. Changing a value turns automatic thresholds off. Under inverted polarity, QR black has the higher brightness value, so the numbers change in the opposite direction to the sliders.

Readings update while you drag a threshold slider, and releasing it records one history step. Number fields apply when you confirm the value. Manual cell edits always take precedence over image readings.

| Option | Use it when |
| --- | --- |
| **Treat detected color clusters as unknown (?)** | Colored damage was detected and those areas should be unknown. Available only when color clusters are detected. |
| **Treat large uniform 0/1 regions as unknown (?)** | Paper, glare, ink, or another object covers an area that reads as all `0` or all `1`. Areas of at least 5×5 cells, including covered Finder, timing, and alignment patterns, become `?`. If that area is clearly darker or lighter than ordinary cells, narrower connected parts and separate groups of at least 3 cells with the same brightness also become `?`. Other small or narrow damage may not be detected; mark it by hand if needed. Fixed edits stay protected. It starts off for new inputs. If quick automatic repair of an image confirms exactly one candidate, it is also on in detailed analysis. See [Detecting large uniform regions](../../docs/RECOVERY_STRATEGY.en.md#detecting-large-uniform-regions) for the detection rules. |
| **Estimate cells that change with position as 0/1 from their center brightness** | Many cells are `?` because blur or a slightly offset grid changes their reading when the reading position moves slightly. Such cells are estimated from the brightness at the cell center and treated as low confidence. Cells whose center brightness lies between the two thresholds stay `?`. To read those as `0` or `1` too, note the automatic values and set the black maximum and white minimum to neighboring values midway between them. |
| **Read cells from a locally contrast-adjusted image** | Uneven lighting, shadows, or glare make light and dark cells very different in brightness from place to place. Cells are read and the grid is corrected on a copy normalized to the surrounding brightness; the displayed and saved image does not change. If quick automatic repair confirms a candidate with this reading, the setting is also on in detailed analysis. |
| **Read cells from blur-corrected module darkness** | Defocus or camera shake leaves many gray or misread cells. Estimates the blur from known patterns and reads corrected module darkness. Automatic thresholds are 64 and 191. Assumes uniform blur; rotation during exposure, curved surfaces, and occlusions are not handled well. OFF by default; if quick automatic repair confirms a candidate with this reading, detailed analysis retains the setting and thresholds. |
| **Automatically fine-tune sampling position** (under **Sampling options**) | The grid is roughly aligned but readings may miss cell centers. Repair also tries small position changes, which takes longer. |

**Additional image adjustments** contains **Invert**, **Brightness**, **Contrast**, and **Thresholding**. For a code with reversed black and white, choose **Thresholding → Inverted**; when Finder patterns establish the polarity, that takes precedence. Under **Image rotation and perspective**, enter an angle in **Image rotation** and choose **Rotate**; perspective correction is kept. **Reset rotation** returns only the angle to zero. **Save debug input PNG** saves the image used for reading, not a recovered QR code.

### Grid correction

| Option | Purpose |
| --- | --- |
| **Correct grid using LM** | Refines the grid position with the Levenberg–Marquardt (LM) method. On for new work. Check the corrected grid against the image. |
| **Correct grid for curved surfaces** | Fits the grid to curved paper or labels. Confirm the orientation first; if several candidates appear, choose the one that fits the image. |

With LM correction on, correction pauses while you move a corner and is recalculated after the move or a change to the version or mirror setting. The adjusted corner positions are saved as the new reference before recalculation. If the bottom-right corner drifts after correction, place it on the center of the bottom-right cell: LM and curved-surface correction then use that position as a reference point until the grid is estimated again. The other corners follow their Finders, so a position you set there is used as a reference point only when that Finder is too damaged to measure. While you move a corner step by step with the arrows, LM correction follows each step, and curved-surface correction is recalculated once you pause. Turning both LM and curved-surface correction off restores that reference grid. Assigning a Finder again aligns the grid to all assigned Finder centers, even with LM off. Editing cell values keeps the correction. LM and curved-surface correction can be combined, and saved work restores the selected correction.

## 4. Edit cells

Open **Edit cells**, select a cell, and choose its value.

| Value | Meaning |
| --- | --- |
| `0` | White under normal polarity |
| `1` | Black under normal polarity |
| `?` | Unknown. Use it where damage prevents a reliable reading. |
| `*` | Unknown, with both `0` and `1` tried first during repair |

| Tool | Operation |
| --- | --- |
| **Select a rectangular range** | Drag to select an area, then choose a value. |
| **0 brush**, **1 brush**, **? brush 1**, **? brush 3** | Drag across cells to set the value. **? brush 3** marks a 3-cell-wide path. |
| **? 3×3**, **? 5×5**, **? 7×7** | Tap to mark the area around that cell as unknown. |
| **1 cell** | Return to selecting one cell at a time. |
| Arrows, **Undo** / **Redo** | Move to a neighboring cell; undo or redo an edit. |

Choose how an entered value is treated:

| Edit type | Effect |
| --- | --- |
| **From image** | Removes the manual edit and uses the image reading. |
| **Tentative (correctable)** | Uses your value but allows repair to correct it. |
| **Fixed (no correction)** | By default, excludes candidates that conflict with the entered `0` or `1`. Use it for values you are sure of. `?` and `*` cannot be fixed. |

**Highlight edited cells** shows your edits. **Codewords** colors data codewords blue, error-correction codewords orange, and unclassified codewords purple. Zoom in to see the boundaries of each eight-bit codeword, and farther to see their order. Selecting a cell shows its block, codeword number, and bit position.

**Data** in the cell editor shows the current data in a large view; **Unmask** and **Partial info** update it immediately. **Close** returns to editing.

### Priority search with `*`

After the orientation is confirmed, `*` can be assigned to data and error-correction (ECC) cells. **Change priority limit** sets **Priority search cell limit** between 4 and 14; the default is 4. Each additional `*` doubles the combinations to try: 4 cells give 16 combinations and 14 give 16,384, so mark only the cells that matter. If you lower the limit below the number already marked, remove marks before repairing.

| Situation | Number of `*` cells allowed |
| --- | --- |
| Text matrix import and automatic repair, with Quick automatic repair on | No limit; time and memory limits still apply |
| Text matrix import with Quick automatic repair off | 14 |
| Repair in detailed analysis | The selected limit, including marks imported from a text matrix |

## 5. Repair and inspect results

Choose **Repair**. To stop, choose **Interrupt repair**. If the app shows that pressing it again terminates the operation, you can press it again to stop immediately. Validated candidates found before the interruption appear in the results, marked as from an incomplete search; after an immediate stop, candidates found since the last automatic checkpoint can be lost. Edits are kept, and if no new candidate was found, the previous result remains.

In detailed analysis, list decoding (a search beyond the usual error-correction range) has a cumulative limit of 10 minutes per repair. Other search time is not included, so a repair can take longer.

Choose a candidate under **Repair result**. **Candidates** lets you search the complete text and browse 20 candidates per page. At most 256 candidates are displayed, which can be fewer than the number found.

| Item | What it shows |
| --- | --- |
| **QR code content** | The complete decoded text, its content type, a recovery summary, and notices about character encoding or disagreements with manual edits. **Copy content** copies only the complete decoded text. **Save PNG** saves the candidate as a PNG (Portable Network Graphics) image. To compare candidates, use **Choose a candidate to compare**. |
| **Candidate validation** | The number of known bits compared and of mismatches, separately for format information and for data/ECC. Comparisons use the known `0`/`1` values at the start of repair, including image readings and manual edits. If a region has no known bits, the app states that agreement cannot be checked. |
| **View** (above the preview) | Switch between **After**, **Before**, and **Compare** (side by side). **Unmask** changes the display only; saved PNG images keep the normal QR mask. **Show same codeword** highlights the cells of the selected cell's codeword. |
| **Recovery evidence** | Tap a cell to see why it was filled or corrected. **Colors and symbols** explains cell values and border colors. |
| **Data** | Data and ECC codewords in hexadecimal (HEX) and binary. Unknown bits appear as `?`. |
| **Search diagnostics** | The conditions tried and why repair failed. Assessment scores are not probabilities of correctness. The selected candidate's trial can be complete while another condition timed out. |

**Data** initially shows **After constraints/RS** with **Unmask** on and **Partial info** off after a successful repair, or **Before constraints/RS** with **Unmask** and **Partial info** on after a failed one. Your choices are kept while you view the same result. Partial information is unvalidated diagnostic data, not a decoding result. **Data** is also available before repair.

If there is no candidate, check the version, orientation, corners, and any incorrect fixed values. **Adjust image and grid**, **Edit modules**, and **Review recovery settings** take you to the relevant settings.

**Analyze additional segments after terminator** inspects data after the normal end of the content. For raw data, choose whether the display starts immediately after the terminator, at the next byte, or at a specified bit. These interpretations are not validated candidates.

See [Understanding repair results](../../docs/RECOVERY_RESULT_FIELDS.en.md) for the fields in results and diagnostics.

## 6. Choose detailed settings

Open **Detailed recovery settings**, between **Additional image adjustments** and **Repair**. Start with the defaults and change only what you need. Open sections and scroll positions are kept while you move between views of the same workspace.

| Setting | Purpose and default |
| --- | --- |
| **ECC level** / **Mask** | Choose them if known; otherwise leave **Auto**. |
| **Allow recovery candidates that conflict with fixed 0/1 values (as for tentative cells)** | Lets repair correct fixed cells. Off by default. |
| **Format-information error limit** | Limits disagreements with the cells that record the ECC level and mask. Default: 6 bits. |
| **Known data/ECC bit error limit** | Limits disagreements with known data and ECC cells. Default: 5% of all data/ECC bits, rounded up. |
| **Partial-bit search / dimension limit** | A per-RS-block limit (default 12 bits). It applies both to the number of unknown bits given trial values and to the degrees of freedom left after the RS conditions narrow the possibilities (the number of bits that can be chosen independently while satisfying the conditions). For example, 60 unknown bits with 4 remaining degrees of freedom need only 2⁴ = 16 combinations. Choosing 13 or 14 bits widens the search, but each extra bit doubles the maximum number of combinations. |
| **Known-bit error search** | Also searches for up to 1 or 2 wrong known bits. Off by default. |
| **Extra errors beyond conventional RS** | Extends the Reed–Solomon (RS) search by up to +1, +2, or +3 codewords per block, or turns it off. Default: +1. A higher value takes longer and may not find more candidates. |
| **Assume UTF-8 text in Byte mode** | Keeps only candidates whose Byte data without a declared encoding is valid UTF-8 text. Leave it off if other encodings or binary data are possible. Off by default. |
| **Force single-segment terminator and padding** | For data stored as one segment (a run of numeric, alphanumeric, byte, or Kanji data) whose type and length are known or can be tried with `*`. Do not use it for multiple segments. Off by default. |

Both error limits offer **Default**, **Exact match (0 bits)**, **Strict**, **Relaxed**, **Manual**, and **Unlimited**. Each choice shows its effective number of bits.

| Choice | Format information | Data/ECC (rounded up) |
| --- | --- | --- |
| **Default** | 6 bits | 5% of all data/ECC bits |
| **Strict** | 6 bits | 0.875% |
| **Relaxed** | 9 bits | 10% |
| **Exact match (0 bits)** | 0 bits | 0 bits |

Exact match allows no disagreement with known cells; **Unlimited** removes the limit, but fixed cells and explicit ECC level and mask selections still apply. Relaxing a limit can increase processing time and the number of candidates.

If no candidate can be decoded and the single-segment assumption looks promising, the app offers **Retry this time only**. It applies the assumption to that run only and does not change the setting.

## 7. Save, resume, and export

Changes are saved automatically in this browser. Use **Menu → Open a saved workspace** to resume or delete work. Up to 20 analyzed workspaces are kept, each with up to 40 history states. Imported images with no editing or repair history yet are kept separately, up to 20. When a limit is exceeded, the oldest entries in that group are deleted.

**Menu → Current workspace** contains the following:

| Item | Purpose |
| --- | --- |
| **Save** / **Restore saved checkpoint** | Record a checkpoint, and return to it after further edits. |
| **Operation history** | Return to an earlier state. Reopening an automatic repair result keeps the conditions used for that result. |
| **Export backup** (`.qrpwa`) | Saves the workspace, settings, history, and source image, for backups or transfer to another device. Files up to 32 MiB (mebibytes, about 34 MB) can be imported. |
| **Export Android-compatible QRR** (`.qrr`) | Saves in QRR, the saved-work format of QRevy for Android, without the source image. The app reads QRR versions 23–45 and writes version 45. The Android app's standard screens do not import or export QRR files. |
| **Save pre-repair TXT matrix** (`.txt`) | Saves the input cell values as a text matrix, without the image, edit types, or history. |

**Save PNG** in the repair result saves the selected candidate as a QR image; it cannot be reopened as a workspace.

If a `.qrr` file has no image, choose **Attach QRR source image**, select the matching image, and check the corners and orientation. Make sure you attach the correct image.

**Menu → Exit** saves your work and then tries to close the app. If the browser does not allow this, follow the message to return to the home screen or close the tab; **Return to app** continues working. If saving fails, use **Export backup**.

Workspaces are not synchronized between devices, browsers, or site addresses; transfer them with `.qrpwa` files. Clearing browser data or a shortage of storage space can delete saved work, so also export important work to a file. See [Privacy](../PRIVACY.md) for how data is stored.
