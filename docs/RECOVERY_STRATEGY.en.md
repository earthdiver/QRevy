# QRevy recovery strategy

English | [Japanese](RECOVERY_STRATEGY.ja.md)

QRevy combines image readings, QR structure, and error correction to find recovery candidates for damaged Model 2 QR codes. This document explains how candidates are produced and which conditions cause them to be rejected.

The processing flow is:

`Establish a grid → Read cells → Select a format → Repair codewords → Combine blocks → Validate the complete QR code`

![Six steps from left to right: grid, cells, format, codewords, blocks and whole QR code, with the sections that describe them](diagrams/repair-overview.svg)

For operations, see the [User Guide](USER_GUIDE.en.md). For diagnostic fields and cell explanations, see [Understanding repair results](RECOVERY_RESULT_FIELDS.en.md).

## Scope of the two repair modes

Both modes use a common recovery core and candidate-validation rules. Each mode selects its own grids, assumptions, and search methods.

| Mode | Grid and decoding conditions | Search and results |
| --- | --- | --- |
| Detailed analysis | Uses the selected grid, version, orientation, manual edits, and settings. Optional fine-tuning explores nearby grids without changing the selected version or orientation. | Follows the search order in section 4. Retains validated candidates even when the search is unfinished. |
| Quick automatic repair | After ordinary reading fails, automatically tries image orientations, corrected grids, and applicable assumptions. Its execution conditions are recorded separately from detailed-analysis settings. | Uses the methods, time allowances, and success conditions in section 10. Reports success only after a trial leaves one candidate and completes the required checks. |

Sections 1–3 describe input evidence, geometry, and format handling; grid selection and fine-tuning on the settings screen belong to detailed analysis. Section 4 gives the detailed-analysis search order. Sections 5–8 explain the available calculation and validation methods, section 9 explains outcomes and limits, and section 10 specifies which methods quick automatic repair uses and how it runs them.

## 1. Readings and assumptions used in calculation

A cell (module) is one square in a QR code. Cell values are stored as `0 / 1 / ?`, where `?` means unknown. Values read from the image may still contain errors.

The image reading or imported matrix with manual edits applied is kept as the input before any values inferred from structure or temporary search assignments are added. Results are compared against this state, called the **starting input**.

A `*` mark prioritizes trying `0 / 1` combinations for the marked unknown cells. Their input values remain `?`; values tried during calculation are excluded from input-agreement comparisons.

### Value sources, fixed cells, and comparison inputs

For each cell, the app distinguishes the input value, intermediate filling and correction, and the final value.

For example, if structure fills a cell with `0` and error correction then changes it to `1`, the record preserves that sequence: “filled with `0` from structure,” then “changed to `1` by error correction.”

A candidate whose value differs from a fixed `0 / 1` cell is rejected unless correction of fixed values is enabled. Tentative edits and image readings can be corrected within the error limits. When correction of fixed values is enabled, the input still records the original values and their Fixed designation.

An **error-correction code (ECC)** provides information for detecting and correcting errors in the data. For data and ECC bits, the app compares candidate values with the starting input.

| Value | Included in comparison? | Reason |
| --- | --- | --- |
| Known data/ECC bits in the starting input | Yes | They are input values obtained from image readings or manual edits. |
| Starting `?` or `*` | No | The input value is unknown. |
| Values filled from structure | No | They are inferred values, not values in the starting input. |
| Values tried during search | No | They are temporary assignments used to test combinations. |

If a known starting value is changed during calculation, the comparison still uses the original value. For example, if a starting `0` is changed to `1` to fit the structure and the final result is `1`, that counts as one mismatched bit. If the starting value is `?`, the cell is excluded from comparison even if it is filled with `0` and ends up as `1`.

Raising an error limit alone does not permit correction of fixed values. To include fixed values among those that may be corrected, enable the setting that allows correction of fixed values.

## 2. Establishing the grid and reading cells

When an image is imported, the app estimates the version, which determines the grid size, and the positions of the QR code's four corners in the image.

In detailed analysis, the user selects the grid to read before repair. When automatic fine-tuning is enabled, repair explores sampling positions around the selected reference grid. The selected version and the assignment of the QR code's top-left, top-right, and bottom-left corners, called its logical orientation, stay unchanged. Quick automatic repair selects grids and orientations as described in [Image correction and trial order](#image-correction-and-trial-order).

Recovery requires at least one finder pattern (**Finder**) to be assigned a top-left, top-right, or bottom-left role. Recovery can be attempted even when only one Finder is visible.

The app samples near each cell's center, shifting the sampling position slightly. If the readings consistently classify as black or white, the cell becomes `0 / 1`. If the classification changes or black and white cannot be distinguished, the cell becomes unknown (`?`).

For a manually edited cell, the entered `0 / 1 / ?` replaces the value sampled from the image.

### Initial grid estimation and sampling refinements

The **initial grid** is the grid from which repair starts. The app estimates it from the image and determines:

- **the version and the four corners**
- **the orientation**: which corner is the top left, and the polarity. It stays open when the image does not show it.
- **the estimation method** that found the grid, which is kept in the diagnostic record.

This section uses the following terms. The QR Code standard fixes where each of these patterns and margins lies.

| Term | Meaning |
| --- | --- |
| Separator | The white border around a Finder |
| Timing pattern | Alternating black and white cells that indicate the cell spacing |
| Alignment pattern | A small pattern of 5 by 5 cells, at the lower right and elsewhere, from version 2 |
| Quiet zone | The white margin around the entire QR code |

#### Estimation methods

Each method uses different evidence and has its own condition for accepting a grid.

| Estimation method | Condition | Orientation |
| --- | --- | --- |
| Outer boundary | Mismatch of at most 25% on average for the Finders, 25% for the timing patterns, and 50% for the separator of every Finder | Established if the patterns match almost perfectly |
| Three Finders | As for the boundary, but at most 20% for the Finders and the timing patterns | Established if the patterns match almost perfectly |
| Cell period | Cell borders lie at a regular spacing, and the outer edge shows both black and white cells. Finders are normally not compared, so that the method also works without them | Open |
| Two Finders | The timing patterns or the alignment pattern match clearly better than for every other candidate | Established for two intact diagonal Finders |
| Finder outlines | Patterns such as the timing patterns match when they are read along a **bent grid** through three outlines, or through [two](#only-two-outlines) | Established |
| Parts of Finder rings | The remaining parts of the rings and the lower-right alignment pattern match | Open |
| Grids that fail only on the timing patterns | Mismatch of at most 35%, or 45% if strong blur explains it | Open |

- "Almost perfectly" means a mismatch of at most 2 of the 49 cells in every Finder, 5% in the timing patterns, and 1 of the 15 cells in every separator, with a sufficient lead over the next candidate. Cells must be at least 2 pixels wide, and the Finders must still match when the reading positions move by 0.25 cells.
- When only the boundary was looked for again on a brightness-corrected image, the orientation stays open. When the original image gave no grid and the whole estimate was repeated on a corrected or reduced image, the orientation is established if the same conditions hold there.
- With an established orientation, quick automatic repair tries that orientation first, and detailed analysis can run LM and curvature correction at once.
- With an open one, quick automatic repair tries all orientations in the order in which they fit the patterns. In detailed analysis, confirm the orientation before repairing.

#### Order of the estimation methods

The methods are always the same. Only their order depends on the purpose. As a rule, the search ends with the first grid that meets the condition of its method.

![Quick automatic repair tries Finder outlines after the outer boundary. Opening detailed analysis and Estimate grid automatically try them first. With Prefer Finder outlines off, they come after the boundary, the cell period, and the Finders](diagrams/initial-grid-order.svg)

| Purpose | Reason for the order |
| --- | --- |
| **Quick automatic repair** | Fast methods come first. Slow searches such as the cell period come later. |
| **Opening detailed analysis** | Finder outlines come first, because they follow bent symbols and show the orientation. This equals **Estimate grid automatically** in the settings while **Prefer Finder outlines** is ON, its default. |
| **Estimate grid automatically with that option OFF** | Grids from the boundary, the cell period, and the Finders come first. Use it as an alternative when the grid of detailed analysis does not fit. |

Some details of the order:

- Only when no boundary is found does the app also look for one on locally brightness-corrected and binarized copies. Parts of Finder rings are also tried only in this case.
- When quick automatic repair finds no boundary, it first examines three Finders in the original image for about 120 ms. If the time runs out, a later search examines them again.
- A grid from only two outlines is tried after those from three Finders and from parts of Finder rings. It still comes before slow searches such as the cell period, except with the option OFF. In detailed analysis with the option ON, it replaces a grid found earlier whose orientation is still open, provided that it followed the bending.
- The cell-period and Finder searches use the whole image and also a window around its dark content.
- With the option OFF and one boundary found, a grid that fails only on the timing patterns is used before the outlines.

With any method, the app may decline a grid, for example when it finds the boundary of another QR code or when normal and inverted readings give conflicting estimates.

The automatic crop frame uses only the first four methods in the list. No repair confirms a crop frame, so grids from outlines or from weaker evidence are left out.

#### The grid that opens detailed analysis

Detailed analysis starts from a grid that depends on what came before.

| Before | Starting grid |
| --- | --- |
| Quick automatic repair confirmed a single candidate | The grid and the reading conditions of that success carry over |
| Quick automatic repair confirmed none, or you switched during it | Estimated anew; the settings of quick automatic repair do not carry over |
| Ordinary reading succeeded | Estimated anew |
| Quick automatic repair is turned off | Estimated anew |

The estimate runs once, when detailed analysis first opens. If the original image gives no grid, or only one made from the cell period, the grid is searched for again on a locally contrast-adjusted image and then on a 50% copy. Quick automatic repair examines the same images in its retries, so the grids found there are also available without it. Adjustment or reduction can make one of several QR codes disappear, so a grid is accepted only when it contains every boundary detected on the original image. The same applies to the retries of quick automatic repair. The additional images take more time. If no grid is found there either, you can place the four corners by hand.

The app does not repeat the same computation on the same image. Boundary detection, the searches for outlines and for the cell period, the estimated thresholds, and other work that quick automatic repair has finished are reused, including the result that nothing was found. A retry with more time and the estimate of detailed analysis also reuse the computations on the corrected and reduced copies that quick automatic repair makes of the image. Only results of computations are reused: the order and the accepted grid are the same as when everything is computed from scratch. The app computes again:

- what was stopped before it finished, although the search for the cell period reuses each finished part: one per image area and polarity
- after the image was changed, for example rotated or brightened
- after the app was closed or saved work was reopened

#### Grids from the outer boundary

The QR detection library ZXing-C++ looks for the outer boundary; if it finds none, ZXing Java does. Text decoded by a detection library is not used as the repair result.

The app builds grids for every version and four orientations from the boundary and checks them with the limits in the table above. Separators are included to exclude wrong versions. A wrong version can match the Finders and a short timing pattern on average, but its cell centers fall on the Finder rings, so its separators read black.

ZXing-C++ can report one symbol several times. The app first uses the Finders in the image to group several boundaries into one symbol. If that fails, they still count as one symbol when both conditions hold:

- Every boundary is a convex quadrilateral with its corners in order, which rules out self-intersecting shapes.
- Every pair has similar sizes (within 1.25 times) and centers within a quarter side.

A grid among them that meets the limits is used if all such grids agree on version and polarity and place the three corners that have Finders within one cell of each other. The lower-right corner, which has no Finder, may differ, as on curved or blurred prints. Without such a grid, the search continues as for a single boundary.

#### Grids from the cell period

This method uses the regular spacing of the cell borders and estimates the grid from their spacing, slope, and extent. It does not need Finders, so it also works when they are missing. It does not establish the orientation.

- **Uniform outer edge**: the grid may include the margin, so the timing patterns must support it.
- **Conflict between normal and inverted readings**: each grid is checked against three Finders, their separators, and the timing patterns, and is used if it alone passes. This helps when an inverted quiet zone was mistaken for a larger grid. If both or neither pass, no grid is used.
- **Missing dark cells along an outer edge**: for nearly frontal symbols from version 2, a remaining Finder can anchor the missing part. That Finder and its separator must match, and at least one timing pattern needs enough known cells without contradictions. Gray unknown cells do not count as evidence. The grid must contain all of the dark area and keep the centers of all outer cells inside the image. If different grids are supported, none is used.

#### Grids from three Finders

The grid is built from the centers of three Finders. Part of the ring of one of them may be covered, for example by a label, but two must be complete. Because this method tries many versions and orientations, its mismatch limit is 20%, stricter than for the boundary.

If strong perspective makes the grid fail, the outer corners of each Finder are measured in the image, and a grid from a projective transform fitted to those twelve points goes through the same checks. If candidates with different versions or corners pass, none is used.

#### Grids from two Finders

Two Finders do not determine a single grid, so the app builds and compares candidates for each version, side, and orientation. This applies from version 2.

| Position of the two | Condition | Orientation |
| --- | --- | --- |
| Diagonal | Sufficient evidence in both timing patterns, with intact Finders and separators | Established |
| Adjacent | The timing pattern between them and the one toward the missing Finder both match, clearly better than for every other candidate | Not established |
| Neither of the above | Intact Finders and a matching lower-right alignment pattern | Not established |

In the adjacent case, the mirrored side can be excluded even when the alignment pattern is lost. If one Finder is complete, the ring of the other may be partly damaged, or only its core may be detected.

#### Bent grids from Finder outlines

This helps with photos of curved or strongly tilted codes, where the patterns match no flat grid.

1. Search for nested black, white, and black squares under several binarizations, and measure their outer corners again on the original image.
2. For each arrangement of three squares, build a bent grid through their twelve corners and read the timing patterns along it. Only arrangements in which black and white clearly alternate are used. From version 7, two agreeing version information blocks are also sufficient evidence.
3. If no arrangement is reliable, assume that blur has shifted the outlines: fit the brightness of a blurred Finder to the image and solve for its position, shape, and blur together. If this confirms only two Finders, search for the third among rounder outlines as well.
4. Use the alignment patterns, when found, to settle the four corners.

The grid is not used when a different grid scores similarly, or when the outlines or the boundary of another QR code, including one with inverted colors, lie elsewhere. Boundaries are also looked for on locally brightness-corrected images.

#### Only two outlines

Even when one Finder is completely hidden, a grid can sometimes follow a bent symbol from version 2.

1. The size and distance of the two outlines suggest versions and arrangements. When the two are adjacent, only candidates whose timing pattern between them clearly alternates between black and white are kept.
2. For each candidate, cells are [followed one by one](#cell-tracked-grid) from the two Finders into the symbol. The place of the hidden Finder is not used as evidence. The grid is rebuilt from the cells that were reached, and this repeats until it reaches no further.
3. Both timing patterns and the lower-right alignment pattern are checked along the resulting grid. A wrong version or arrangement can still follow many cells, but hardly ever matches all of these. Without a readable alignment pattern, both timing patterns must match almost perfectly and at least 90% of the cells outside the Finders must have been reached.

The grid is not used when a different candidate scores similarly or another QR code is found elsewhere.

The four corners alone cannot describe the bending, so the bent grid is kept with the estimate. Quick automatic repair reads it first. In detailed analysis, turn on **Correct grid for curved surfaces**, and it is one of the candidates. This does not depend on quick automatic repair: the estimate that opens detailed analysis and **Estimate grid automatically** find the same grid themselves. The bent grid is no longer offered after the corners or the version were changed, and may be missing after saved work was reopened. Estimate the grid again to get it back. Following the cells does not show whether the symbol is mirrored, so quick automatic repair also reads the grid with rows and columns exchanged. In detailed analysis, **Treat input image as mirrored** makes that grid the candidate.

#### Grids from weaker evidence

These are used when the other methods settle no grid.

- **Parts of Finder rings**: a grid that matches the remaining parts of three Finder rings and the lower-right alignment pattern.
- **Grids that fail only on the timing patterns**: a boundary or three-Finder grid with a mismatch of at most 35%. If there is none, a two-Finder grid supported by its timing patterns and by the alignment pattern or the separators is considered. None is used when different grids score similarly or when several boundaries cannot be grouped into one symbol.
- **Grids explained by strong blur**: the last resort when there is exactly one ZXing-C++ boundary and only its timing patterns fail (mismatch of at most 45%), because blur turns alternating cells gray. The blur must be Gaussian with σ of at least 0.4 cells or a shake of at least 1.0 cell, and must explain the appearance of the Finders, separators, and timing patterns well (residual ratio below 0.75; see [Blur correction](#blur-correction)). This grid is used only when there is no other candidate, and does not resolve ambiguity between candidates.

#### After estimation

- A projective transform from the four corners gives the position of each cell. It models a flat surface viewed at an angle. With curvature correction, candidates with additional local displacement for curved surfaces are also tried.
- The first cell reading uses the original image. If quick automatic repair confirms no single candidate, it spends the remaining time (unlimited in the retry without time limits) estimating a grid and reading cells again on a locally contrast-corrected image (see [Image correction and trial order](#image-correction-and-trial-order)). This does not change the editable image or use a separate extension. A manual extension starts from the original image and the saved settings.
- The record distinguishes the estimation method, the library that detected the boundary, and the image correction.

### Selecting a corrected grid before repair

In detailed analysis, grid correction using the Levenberg–Marquardt (LM) method is enabled by default for new work. When no curved grid is already selected, it uses the confirmed four-corner grid, version, and logical orientation as a single starting grid. Enabling LM with a selected curved grid uses that grid for joint optimization, as described below. The image must provide enough independent pattern evidence for the fit.

The app projects the black and white patterns of the Finders, their white separators, and the alignment patterns onto the image. An **alignment pattern** is a small pattern used to align the grid. The LM method adjusts all eight parameters of the projective transform together to match these patterns to observed brightness. For QR Code version 1, the fit uses only Finders and their separators. Timing patterns are excluded from the LM objective. A fit is accepted only when the objective improves and the image measurements constrain all eight parameters.

If you place the bottom-right corner by hand, its position also joins the fit as a reference point. No Finder marks this corner, so the reference limits drift when the alignment patterns are missing, damaged, or hidden by glare. It supplements the image evidence and does not replace it: without enough Finder and alignment evidence, no correction is adopted. Estimated corners that you have not moved are not used as references.

Each of the other three corners has a Finder, which normally measures the corner better than manual placement. A manually placed position there becomes a reference only when its Finder cannot be measured: no position within about four cells matches the Finder's black and white pattern well enough. If the Finder is readable, the correction follows the Finder even when the corner was placed elsewhere.

The original corners remain available separately from the selected correction. Switching correction off restores that reference, without changing manual cell values or fixed-cell constraints. Geometry edits invalidate previous correction results and pending calculations. With LM enabled, calculation pauses during corner manipulation, then retains the adjusted corners as the new reference before refitting. Version and mirror changes also trigger refitting with the new conditions. The selected mapping supplies the displayed grid and cell readings and is saved for recovery and session restoration.

### Automatic fine-tuning around the selected grid

In detailed analysis, with automatic fine-tuning off, repair uses the grid selected on the settings screen, with the exception of [original-grid verification](#image-correction-and-trial-order). With it on, repair generates and tries the neighborhood, alignment-correction, and LM-correction candidates described below, using that grid as the reference. The search reference is the selected LM-corrected grid when present, otherwise the specified four-corner grid.

The basic refinement candidates are:

| Transformation | Candidate count |
| --- | ---: |
| Specified grid | 1 |
| Horizontal, vertical, and diagonal translations | 8 |
| Expansion and contraction | 2 |
| Moving one corner inward or outward | 8 |
| Total | 19 |

The reference displacement is 0.6 cell widths. When exactly one Finder role is assigned, the app also tries small clockwise and counterclockwise rotations around the corresponding corner. These two additions give at most 21 grid candidates. Each translation, scaling, or rotation is applied separately to the specified grid.

For version 2 and above, an alignment pattern can add at most one corrected grid for each grid candidate. If its observed position differs from its predicted position by 0.1–1.25 cell widths, the nearest grid corner is moved. Corrections that substantially worsen agreement with the timing pattern are rejected. The app tries both the original grid and any accepted correction.

These steps yield at most 38 candidates per polarity. With exactly one assigned Finder role, rotations about the corresponding corner bring the maximum to 42.

Automatic fine-tuning also applies LM fitting using up to four starting grids selected from these candidates. Timing-pattern agreement helps select the starts. This search can still generate an LM candidate when the optional correction before repair is off.

If the fit improves and yields a grid distinct from the other candidates, the app adds that grid as one more candidate. The generated candidates per polarity therefore number **at most 39**, or **at most 43** with exactly one assigned Finder role. A separately selected preview grid may add one more attempt. Distortion correction has a separate candidate budget.

When fine-tuning is enabled, repair tries the selected preview grid first, if present, followed by the LM-fitted grid, the specified grid and its neighborhood/alignment corrections, and finally additional distortion-correction grids. Duplicate grids are tried only once.

### Distortion correction

Experimental distortion correction uses landmarks from all three Finders and other patterns to build grids that follow curvature. The orange dots below mark the landmarks. The left diagram shows one Finder; the right shows one alignment pattern.

![Four landmarks at the centers of the black corner cells in a 7 by 7 Finder, and one landmark at the center of the black central cell in a 5 by 5 alignment pattern](diagrams/distortion-landmarks.svg)

1. **Obtain twelve points from the Finders.** Search for nested dark/light/dark Finder outlines at multiple image sizes, with maximum side lengths of 384, 640, and 960 pixels. For each Finder, use **the centers of the black cells at the four corners of its 7×7 grid: four points per Finder, twelve across all three Finders**. Calculate these four cell-center positions in the image from the detected outline corners.
2. **Bend the grid using these twelve points.** First fit a projective transformation, then use a **thin-plate spline (TPS)** to smoothly interpolate the remaining displacement. This transformation determines where each cell is sampled.
3. **Refine using additional patterns.** For alignment patterns, use **the center of the black central cell in the 5×5 pattern: one point per pattern**. Match the pattern near its predicted position and add up to eight usable observations. V4 has one such point, giving thirteen points together with the twelve Finder landmarks. Then track the alternating black and white timing patterns, adding up to sixteen observations per axis. Timing observations receive softer constraints than the other landmarks.

The following diagram shows how the candidates described in this section are produced and in which order.

![From the reference grid, landmarks give up to 24 candidates, the tracked grid up to two for versions 1 to 14, and the cell-tracked grid up to four for every version. All are ranked by the number of unknown cells](diagrams/curve-candidates.svg)

#### Searching for the bottom-right corner

No Finder marks the bottom-right corner, so on strongly curved surfaces it can lie several cells from its predicted position. The app therefore searches for the center of the bottom-right cell automatically.

![Left: positions in half-cell steps around the corner that the Finders predict, which lies away from the corner of the bent symbol. Right: positions in eighth-cell steps around each of the three best](diagrams/corner-search.svg)

It tries positions at half-cell steps and estimates the number of unknown cells of the resulting curved grid over the whole symbol. It then searches at eighth-cell steps around each of the three best positions. The best position around each, at most three in all, is checked with the actual sampling settings, best first, until one meets the conditions below. A corner found this way is used like one placed by hand, as described below.

- **With the Finder landmarks (step 2):** search within four cells of the corner of the reference grid. If alignment patterns are available, measure them again from the grid with this corner. The result is used if it has fewer unknown cells than the grid without the corner.
- **After adding timing landmarks (step 3):** search again within two cells of the position given by all landmarks. This can add a corner or improve the one found in step 2.
- **Finishing (version 2 and later):** move each accepted corner by up to one cell, in half-, quarter- and then eighth-cell steps, while the number of unknown cells under the actual sampling settings falls. Large versions try fewer positions to limit the time. Version 1 skips this step: it has no alignment pattern, and on photographs a lower number often came with more wrong cells.

Grids with a searched corner are added after the grids obtained without it. They never replace those grids, and a time limit during the search does not lose them.

A wrong corner can also lower the number of unknown cells. A new corner is therefore used only if that number falls to half or less and at most 2% of the counted cells remain unknown (8% for version 1, which has no alignment pattern). An improved corner must lower the number and meet the same limit. If a corner from step 2 misses these conditions and no alignment pattern has been found, it only guides another search for alignment patterns. The patterns found are used without that corner, and only if they lower the number of unknown cells. The count covers the same cells as the candidate ranking described below. To save time, these comparisons compute the curved mapping only at the center and corners of each cell and interpolate the sampling positions in between; candidate ranking and cell reading use the exact mapping. The search is skipped when no cell is unknown or when the corner was placed by hand.

A bottom-right corner placed by hand is one more landmark, used from step 2 onward with the same strength as the Finder landmarks. The same applies to a corner placed by hand whose Finder cannot be measured. Local template matching normally needs all three Finders. With such a corner, if at least three local measurements of its Finder are usable, they are combined with the placed corner; otherwise they are discarded and the placed corner alone stands in for that Finder.

Retain candidates from each stage for comparison, and reject maps that fold over or have excessive displacement or local stretching. Local Finder-template matching also supplies candidates. The twelve points from the search for [Finder outlines](#initial-grid-estimation-and-sampling-refinements) give further candidates. Dirt or a fold can distort an outline, so its square is used only if it also shows the light and dark pattern of a Finder. If contour extraction reaches its memory limit, the app reports that part of correction search is unfinished and continues local pattern matching and ordinary repair.

#### Tracked grid

Between alignment patterns and toward the bottom-right corner, landmarks alone cannot measure fine bending. Up to two more grids, added after the candidates from landmarks, therefore follow the bending outward from the Finders and use the black and white cells of the whole image. For each reference grid:

![Three of the twelve stages. The orange area grows from the Finders to the bottom-right corner, and the blue grid, one smooth formula for the whole symbol, fits the bending better as the area grows](diagrams/tracked-grid.svg)

1. The twelve points of the three Finders give a gently bent grid. If the outlines do not provide them, each Finder is measured by local pattern matching. A Finder that cannot be measured, for example because it is covered, keeps the position that the reference grid predicts.
2. The current grid reads the cells, and an ideal symbol is drawn with those colors. Finders, separators, timing patterns, and alignment patterns use the colors that the standard defines.
3. The grid moves slightly to where the drawing best overlaps the brightness of the image. Cells that cannot be read clearly, and cells with almost no contrast around them, have less influence.
4. Steps 2 and 3 repeat while the area in use grows from the Finders in twelve stages. The bending may become more complex at the same time. The twelve points are always pulled back to these positions. One smooth formula drifts easily on a side without support, so the predicted position of a hidden Finder remains as support as well.

Tracking then runs once more from the curved candidate with the fewest unknown cells. It does so even if the first grid has none, because a grid that settled on neighboring cells may show no unknown cells. A start that is too far off settles on neighboring cells, so the second grid can fit a strongly bent symbol better. If both grids agree within 0.1 module everywhere, only one is kept.

A smooth polynomial of at most the fourth degree in each direction describes the shape. Only colors read from the image are used, never error-correction results, the payload, or manual edits. The shape is then converted to 7 × 7 landmarks, the same form as the other candidates.

When at least half of the cells with defined colors show no contrast, or more than 15% of the others are misread, the grid is considered to have lost the symbol and is not offered. This grid is also built when a corner was placed by hand. Placing a corner whose Finder cannot be measured moves the position that the reference grid predicts for this Finder. The bottom-right corner influences the start, but the grid then follows the image and need not pass through the placed corner. One smooth shape describes large symbols poorly, and the time is proportional to the number of cells, so this method covers versions up to 14. It is also skipped when it would exceed the working-memory limit, and the app then reports that part of correction search is unfinished.

#### Cell-tracked grid

One smooth shape cannot follow a fold, a small crease, or the many bends of a large symbol. As the last candidates, up to four grids therefore follow the image **cell by cell**, for every version. No common formula ties distant cells together: each cell depends only on its neighbors.

**Following one cell.** The image is first straightened along a starting grid. Blur, which mixes neighboring cells and pulls the best match aside, is estimated from the known pattern of the visible Finders and reduced by sharpening. Tracking then starts beside the visible Finders and repeats these steps:

![Four steps: predict a cell from its settled neighbors, move the 5 by 5 cells around it to where every cell shows one tone, stretch and shear them, and settle the cell with the highest agreement](diagrams/cell-tracking-steps.svg)

1. **Predict.** Cells that are already settled nearby give the expected position, stretch and slope of the next cell.
2. **Move.** The 5×5 cells around it are moved, by about 0.6 cell at most, to where each cell shows a single tone. Moving away from the prediction must bring a clear gain.
3. **Stretch and shear.** The same 5×5 cells are stretched and sheared for a better match, and the result improves the next predictions. The same bending distorts each cell of a large symbol less, so larger versions require clearer evidence.
4. **Settle.** Among all cells measured so far, the one with the highest agreement is settled first. This way, unclear areas are reached last and from several sides.

To save time, only every second to fourth row and column is followed, always including the last ones.

**Keeping count of the cells.** Data cells may be black or white, so a grid that has slipped by one whole cell can look just as good. Cells whose color is known prevent this: the light margin beyond the right and bottom edges, the timing patterns and the alignment patterns must show their defined color.

![Left: with the grid in place, the two columns beyond the edge are light. One cell off, dark cells appear there and lower the agreement. Right: next to a light edge the 5 by 5 cells have no contrast, so they are not moved, and their positions are interpolated from settled cells](diagrams/cell-tracking-edge.svg)

Where several light cells line up at an edge, a neighborhood shows no contrast at its predicted place. Moving it inward to darker cells would look like a clearer match but would shift the grid. Such a neighborhood is therefore not moved and not settled; its position follows from the settled cells around it. The same applies where the contrast is below 35% of that of the visible Finders, because noise alone can then look like cells.

**Hidden Finders.** Tracking starts only from the Finders that can be seen. If the top-right Finder is covered, for example, tracking grows from the two Finders on the left toward the right.

![Left: with three visible Finders, tracking grows from all of them. Right: with the top-right Finder covered, it grows from the other two and reaches the cells around the covered area from the left and from below](diagrams/cell-tracking-hidden-finder.svg)

A Finder counts as visible if the image along the starting grid matches the Finder pattern with a correlation of at least 0.6 and at least 70% of its 7×7 cells lie inside the image. The position of a hidden Finder is only an estimate, and starting from it would spread its error to the cells around it. Cells in the place of a hidden Finder are treated like all others. One visible Finder is enough, but the way to the opposite side is longer, so more cells remain out of reach. Without any visible Finder, cells are not tracked.

**Areas that cannot be counted.** Cells are followed only from the Finders. A bottom-right corner found by the search above shapes the starting grid, but tracking does not start from it: the corner may be off by one cell, and behind a wide covered band nothing would reveal the mistake. Areas that were not reached keep the positions that the reached cells suggest. Parts of the symbol outside the image are treated as unseen, and a margin that the image cuts off is not used as evidence.

**Building the grid.** At the end, every cell is measured again with neighbors on all sides, and cells that do not fit them are dropped. An even selection of up to 7×7 settled cells and the points of the visible Finders, up to four each, then define a new curved grid, in the same form as the other candidates. Only points measured in the image are used, because a predicted position could undo the correct one that the cells around the Finder have shown.

![Left: cells settled beside the Finders. Middle: cells settled up to the lifted and folded bottom-right corner. Right: the selected cells and the Finder points with the new grid](diagrams/cell-tracking-growth.svg)

Cells can also settle on an image that the grid does not fit at all, for example with a wrong version, and such a grid may show few unknown cells. The timing and alignment patterns reveal it: chance alone gets about half of their colors wrong. A grid with more than one third wrong, among the cells that contrast with their neighbors, is not offered.

Tracking starts from the candidate with the fewest unknown cells so far, including the tracked grids. If fewer than 90% of the cells outside the Finders were reached, it also starts from the Finder points alone, with predicted positions for hidden Finders. Each result is followed once more from the new grid, unless nothing changed by more than 0.1 cell. Grids that agree within 0.1 cell with an earlier candidate are not offered again.

**A bottom-right corner placed by hand.** Cells are followed in this case as well, and the placed corner shapes the starting grid. Where tracking reaches cells within about four cells of the corner, their positions in the image take precedence, and the new grid need not pass through the placed corner. Where it does not, for example because the area is covered, the placed corner remains a landmark, and the grid passes through it. A placed corner whose Finder cannot be measured always remains a landmark.

As with the tracked grid, error-correction results, the payload and manual edits are not used. If the working-memory limit would be exceeded, the app reports that part of correction search is unfinished.

#### Preview selection and detailed-analysis search

The settings screen computes up to 30 correction candidates from the selected reference grid and prioritizes them by the number of image-derived unknown cells in data/error-correction codewords, timing patterns, and format information. Finder patterns, separators, alignment patterns, version information, and remainder bits are excluded. Manual edits do not affect this count. Timing-pattern agreement and other image checks break ties. A bent grid [followed from two Finders](#only-two-outlines) is one more candidate and is ranked in the same way.

The reference is the selected LM-corrected grid, or the specified four-corner grid when LM correction is off. Grid lines, cell values, cell selection, and repair share the selected candidate. The corner handles edit the underlying grid before distortion correction; landmarks are measured again when the adjustment finishes. The selected candidate is also saved in the session.

With “Automatically fine-tune sampling position” enabled, repair attempts recovery in this order: the selected preview grid, the LM-fitted grid, and the specified grid with its neighborhood/alignment corrections. Grids that have not been selected or generated are skipped.

With distortion correction enabled, it selects up to four ordinary grids based on agreement with the timing pattern and other image checks. It applies correction first to the LM-fitted grid, if available, and then to each selected ordinary grid. Each grid serves as the reference for generating up to 30 correction candidates, for a total of at most 150 additional candidates per polarity (120 when no LM-fitted grid is available).

#### Joint LM and curvature optimization

When both LM correction and distortion correction are enabled, the selected distortion candidate is refined by jointly adjusting the projective transform and smooth curvature. If no distortion candidate is available, refinement starts from the LM grid. When candidates are generated, the LM grid is refined as well and listed first if it leaves fewer unknown cells than every distortion candidate. A result replaces the candidate only when all three conditions hold:

- The optimization converges.
- The sum of squared brightness residuals decreases on the same fine-scale observation points, excluding regularization.
- The image-derived unknown count does not increase in the cells used for candidate ranking.

With automatic thresholds, thresholds are estimated separately for the original and refined grids. Invalid or excessively deformed grids are rejected. If the acceptance conditions are not met, the original candidate remains.

The fit uses Finders, separators, and alignment patterns, plus corners placed by hand at the bottom right or where the Finder cannot be measured, without timing-pattern targets, payload bits, or manual cell edits. Automatic fine-tuning applies the same replacement to curvature searches starting from an LM fit or a selected LM reference.

| Operation | Starting grid for joint optimization |
| --- | --- |
| Curved correction ON, LM OFF → both ON | The currently selected curved grid; preserve its shape and candidate selection. |
| Curved correction OFF, LM ON → both ON | Generate curved candidates from the LM grid, rank by the unknown-cell count described above, and use the top candidate. |
| Select another curved candidate with both ON | The selected curved grid if it has not been evaluated; otherwise reuse its completed result. |

Refinement runs in the background. Only the top candidate is refined when candidates are generated; other candidates are refined when selected. Switching candidates or changing geometry invalidates pending results. Each candidate's completed refinement attempt is reused during the same preview, including when no acceptable improvement was found.

After refinement, candidates are stably sorted by the same image-derived unknown count. The selected grid and completed refinement attempts follow their candidates when the order changes. Manual cell edits and fixed-cell constraints remain unchanged.

### Measuring brightness and marking unknown cells

For each cell, brightness is measured at a 3×3 set of points offset by −0.16, 0, and +0.16 cells along each axis, and their mean is calculated. The entire set is then shifted by −0.1, 0, and +0.1 cells along each axis. The app examines the minimum and maximum of the means at these nine positions.

![Nine sampling points in a cell and their shifted copies. When the grid is in place, all nine means are black and the cell is 1. When the grid is off by 0.45 cell, six means are black and three are white, and the cell is unknown](diagrams/cell-reading.svg)

The maximum brightness classified as black and the minimum brightness classified as white are the two thresholds. A cell value is assigned only when the measured minimum and maximum both classify as black or both as white. Values between the thresholds, or classifications that change with small position shifts, produce `?`. A cell is also unknown if fewer than five of the nine points can be measured within the image at a sampling position.

Automatic thresholds use cells with known black or white values in Finders, their surrounding white separators, timing patterns, and alignment patterns. The app checks measurements against these patterns across multiple regions and determines two thresholds shared by the entire grid. A region whose clearly separated black and white cells still overlap after outlier removal, such as a Finder partly covered by a label, does not contribute to the thresholds. If too few pattern cells give consistent measurements, it instead estimates black and white levels from the brightness histogram of the image pixels at the grid's sampling points. When a distinct gray peak lies between them, it uses three groups (black, gray, and white) and treats the gray range as unknown (`?`). Original pixel values are used rather than per-cell averages, so a slightly displaced grid does not create artificial gray levels at black/white edges. If that also fails, it uses provisional values estimated from the whole image.

When thresholds are set manually, the same thresholds are used during grid refinement.

Enabling the option to treat colored areas as unknown marks cells belonging to automatically detected color groups as `?`. These groups are formed by clustering similar colors in the image.

### Detecting large uniform regions

**Treat large uniform 0/1 regions as unknown (?)** handles paper, glare, ink, or other objects that cover part of the code and are read as one value. Masked QR data rarely forms large uniform blocks, so the app marks a region as `?` when all of the following hold:

| Rule | Detail |
| --- | --- |
| Start | A uniform 5×5 block of `0` or of `1` starts a region. Smaller blocks, which ordinary data can produce, do not. |
| Growth | The region grows only through uniform 3×3 windows connected to it, so protrusions and links narrower than three cells are not included. |
| Function patterns | Finder, separator, timing, and alignment cells count as evidence only when they contradict their expected value, so intact patterns alone cannot create a region. Covered pattern cells become `?` and are restored by structural repair. Regions separated only by one or two intact pattern cells, such as a timing pattern, are joined. |
| Brightness | Each region is checked separately. If it is clearly darker or lighter than other cells read as the same value, its boundary follows that brightness: cells that look ordinary are excluded, and adjacent cells or separate groups of at least three cells with the region's brightness are added regardless of width. |
| Shadows | Each cell is compared with nearby ordinary cells, so shadows and uneven lighting that clearly differ from the covered area stay readable. A shadow with the same brightness as the covered area cannot be distinguished. |

Brightness is used only to decide which cells become `?`; thresholds and color groups are unchanged. Manual edits, including fixed cells, take precedence over these marks.

### Blur correction

**Read cells from blur-corrected module darkness** reads defocused or shaken photographs whose small cells look gray. Near the symbol, the image is modeled as an illumination plane plus a blurred map of module darkness that includes a light margin of two modules. The image is reduced to at most 6 pixels per module and at most 160,000 working pixels.

| Step | Detail |
| --- | --- |
| Blur shape | Six Gaussian blurs (σ 0.15–1.0 modules) and 60 motion blurs (0.75–3.25 modules, every 15°) are compared at 3 pixels per module, using only pixels determined by fixed cells (Finder, separator, timing and alignment patterns; the dark module is left out so that the cells are symmetric under transposition). All compared shapes and their local refinements use one common pixel set, excluding pixels affected by unknown cells under any of their footprints. The sharp baseline uses that same set. The best shape and its neighbors are compared again at working resolution. |
| Darkness | Damped least squares (CGLS, damping 0.03, 40 iterations) solves each cell's darkness and the illumination plane. Fixed cells calibrate darkness so that light cells are 0 and dark cells are 1. |
| Refinement (twice) | The 0/1 estimate is blurred again and compared with the image. The four grid corners are adjusted by Gauss–Newton (at most 1.5 modules in total), the blur among nearby shapes, and darkness is solved again from the previous solution. |

Darkness d is reported as brightness 255(1−d) and classified with the ordinary thresholds; automatic thresholds are 64 and 191. When the model cannot be applied, for example when the working-pixel limit would leave fewer than 2.5 pixels per module, all cells are `?`. A curved grid is read through its four-corner projective approximation. The model assumes the same blur across the symbol, so blur from rotation or forward movement during the exposure, curved surfaces and occlusions are outside it. Readings are image estimates.

The model-based inversion and the alternating refinement were informed by Zeng et al., “Decoding Motion-Blurred QR Codes: Motion-Parameter Error Tolerance and Model-Based Recovery” (arXiv:2610.34788), and are implemented independently.

## 3. From format information to RS blocks

A QR code contains **format information** recording its ECC level and mask number. A mask is a pattern that reverses data-cell colors according to a defined rule. In this document, **format** means the combination of ECC level and mask number.

After selecting a format, the app reads data in QR placement order, excluding non-data cells such as Finders and format information. It reverses the mask and groups the bits into eight-bit codewords. It then separates the interleaved codewords into groups corrected together, called RS blocks. **RS** stands for Reed–Solomon.

Because codewords of different blocks alternate, damage in one place is shared among the blocks. Each block is corrected on its own. The example shows two blocks:

![Codewords of blocks A and B alternate in the symbol. A stain covers six neighboring codewords, which are three in each block](diagrams/block-interleaving.svg)

If an ECC level or mask number is explicitly selected, only matching formats are tried. Fixed format-information cells are also checked for conflicts with those selections. This check applies even when correction of fixed values is enabled.

A **reading attempt** samples cells and attempts recovery using one grid and one set of reading conditions. If format-information error correction confirms a format and the input conditions are satisfied, that reading attempt uses only the confirmed format. A later recovery failure does not cause other formats to be tried.

### Comparing format information with input values

Format-information values are also compared with the starting input. However, fixed cells whose values are determined solely by explicit ECC/mask selections are excluded. This avoids using values determined by a setting to judge whether that setting agrees with the image. Tentative format-information cells are included in the comparison.

For example, selecting ECC level **M** and mask **0** determines whether each format-information cell is `0` or `1`. Consider a cell whose value is determined to be `1` by those settings.

| Input for that cell | Comparison treatment |
| --- | --- |
| Fixed at `1` | Excluded. Matching the setting does not count as a matching input bit. |
| Tentative `1` | Included and counted as one bit matching the candidate. |
| Image reading of `1` | Included and counted as one bit matching the candidate. |

Conflicts between fixed values and settings are handled by the consistency check described above.

### Confirming a format or only prioritizing it

There are up to 32 formats: four ECC levels combined with eight masks. A QR code records two copies of the same 15-bit format information.

Format information uses Bose–Chaudhuri–Hocquenghem (**BCH**) error correction. The main conditions for QRevy to confirm a format are:

- If both copies are fully readable, each can be corrected within three bits to the same format.
- If only one copy is fully readable, that copy can be corrected and the known bits in the other copy are consistent only with the corrected format among all 32 formats.

The app also checks that mismatches against the format-information input are within the error limit and that the format does not conflict with fixed cells whose correction is disallowed. When these conditions are met, the format for that reading attempt is confirmed.

Even without confirmation, a format can sometimes be tried first because, for example, the bits identifying its ECC level and mask are available. If that format does not produce decoded content, other formats compatible with the settings and error limit are tried.

Codeword extraction also preserves the positions of unknown bits. **Deinterleaving** returns the codewords interleaved in the QR code to their original error-correction blocks. The version and ECC level determine the number of data and ECC codewords in each block.

## 4. Search order for each reading attempt

The following order applies to detailed analysis. Quick automatic repair selects and limits these methods separately, as described in [section 10](#10-quick-automatic-repair). The list-decoding methods are Guruswami–Sudan (GS), Koetter–Vardy (KV), and Wu; their calculations are described in [section 7](#7-list-decoding).

| Stage | Processing | Purpose and strengths | Related settings |
| --- | --- | --- | --- |
| 1 | Conventional RS on the input before filling or temporary assignments | Useful when erroneous and erased codewords fall within the conventional RS correction range in every block. A codeword containing even one unknown cell is treated as a whole-codeword erasure. | Common settings only |
| 2 | Retry conventional RS with low-reliability image-derived codewords temporarily erased | Selects up to eight codewords using image margins and tries combinations of temporary erasures. Treating a misread codeword as an erasure reduces its correction cost from two ECC codewords to one. | Common settings only |
| 3 | Initial list decoding with a short time allowance | Looks for candidates beyond the conventional RS correction range in a short pass without temporary assignments. KV also uses weights to incorporate the known-cell information remaining in codewords that contain unknown cells. | Extra errors beyond conventional RS |
| 4 | RS partial-bit constraints, narrowed using QR structure | Useful when known-cell values are correct and unknown cells are scattered a few at a time across many codewords. Uses the known-cell values remaining in each codeword and QR structure to narrow unknown-cell values. Does not correct known-cell values supplied as constraints. | Partial-bit search / dimension limit<br>Priority search cell limit |
| 5 | Partial-bit search with conventional RS | Assigns temporary values to codewords with few unknown cells to reduce erasures, looking for combinations that bring the remaining erasures and known-cell errors within the conventional RS correction range. The number of combinations grows with the number of cells assigned temporary values. | Partial-bit search / dimension limit<br>Priority search cell limit |
| 6 | Known-bit error search | Useful when unknown cells are mixed with a few errors in known cells. Depending on the setting, hypothesizes error positions in up to one or two cells across the whole QR code and flips their values. Assuming the remaining known-cell values are correct, uses partial-bit constraints to solve for unknown-cell values. | Known-bit error search<br>Partial-bit search / dimension limit |
| 7 | Additional list decoding, combined with temporary assignments where useful | Uses the remaining time allowance to search further for candidates beyond the conventional RS correction range. Explores cases not reached in the initial pass, as well as cases where temporary assignments to unknown cells reduce erasures. | Extra errors beyond conventional RS<br>Partial-bit search / dimension limit<br>Priority search cell limit |

The following settings apply across stages:

- Format-information error limit
- Known data/ECC bit error limit
- Assume UTF-8 text in Byte mode
- Force single-segment terminator and padding
- Allow recovery candidates that conflict with fixed 0/1 values (as for tentative cells)

**UTF-8** is a Unicode character encoding. Its use as a recovery assumption is described in [section 6](#6-using-qr-data-structure).

**Priority search cell limit** applies when `*` cells are marked. Stage 6 targets the data/ECC region and does not flip protected fixed cells.

If stage 1 passes QR-structure and input-condition checks and decodes the content, stage 2 still runs when eligible and retains the original candidate; stages 3 through 7 are skipped. Otherwise, processing proceeds to later stages. Candidates found in stage 2 or later are retained while the search continues. Stage 6 runs when **Known-bit error search** is enabled, even if stages 2 through 5 have found candidates with decoded content. If list decoding is enabled, stage 7 is still attempted if stage 6 finds candidates.

Selecting OFF for **Extra errors beyond conventional RS** skips stages 3 and 7, including GS, Wu, and KV. The execution conditions for other stages are unchanged. The default is +1 codeword.

When **Known data/ECC bit error limit** is 0 bits, stages 2, 3, 5, 6, and 7 are skipped. The search looks for solutions in which every compared known-cell value matches the input.

### Temporary erasures from image evidence (stage 2)

Temporary-erasure retries can help when a block has just too many erroneous codewords for conventional RS. They can also handle three or more erroneous cells concentrated in one image-read codeword, beyond the stage 6 known-bit error search limit of two cells across the entire QR code.

In each block, regardless of conventional RS success, consider only codewords with all eight cells read from the image. Select up to eight as follows:

1. Sort each codeword's cell margins to the black or white threshold in ascending order as m1, m2, m3, ….
2. Calculate s1 = m1, s2 = m1 + m2, and s3 = m1 + m2 + m3. Rank codewords separately by each value in ascending order, breaking ties by taking earlier codewords in the block first.
3. Take one codeword from each ranking in the order s1, s2, s3, repeating round robin. Within each turn, skip already selected codewords and take the next unselected codeword from that ranking. Stop at eight codewords or when all eligible codewords have been selected.

Subtract the original erasure count from the ECC codeword count to obtain the remaining erasure capacity. If no capacity remains, do not attempt conventional RS with additional temporary erasures.

- If the remainder is odd, try each selected codeword alone and every triple if at least three erasure slots remain.
- If the remainder is even, try every pair and every group of four if at least four erasure slots remain.
- If only one codeword was selected, try it alone.

Each block gets at most 98 trials.

For a codeword temporarily erased in stage 2, each cell that differs from the original image reading still counts as one bit toward the known data/ECC bit error limit. Temporary image erasures apply only within stage 2. Later stages start from the original observations. Text matrices have no image margins.

## 5. Conventional RS and bit-level recovery

Conventional RS treats a codeword containing even one unknown bit as an **erasure**, meaning that the value of the whole codeword is unknown. Partial-bit constraints also use the known bits remaining in that codeword. Partial-bit search assigns temporary values to unknown bits and retries conventional RS.

For example, eight codewords with one unknown bit each become eight erasures for conventional RS. Partial-bit constraints can still use the other 56 known bits.

### Conventional RS calculations and correction range

RS operates on eight-bit values in the finite field GF(256), which contains 256 values. A finite field is a finite set of values supporting addition, subtraction, multiplication, and division by nonzero values. **GF** stands for Galois Field, another name for a finite field.

The app calculates **syndromes**, values used to check whether the received codeword sequence satisfies RS conditions. The positions of incomplete codewords are known from the input and are used to find error locations and correction values. After correction, all syndromes must be zero.

The conventional correction range for each block is:

`2e + s ≤ r`

Here, `e` is the number of erroneous codewords at unknown locations, `s` is the number of erasures, and `r` is the number of ECC codewords. All three are counted in codewords.

![A budget of ten ECC codewords. Two errors at two each and six erasures at one each use exactly ten. Three errors and six erasures would need twelve](diagrams/rs-budget.svg)

With ten ECC codewords, two errors and six erasures are within range, but three errors and six erasures are outside it. If conventional RS cannot recover the data, methods such as partial-bit constraints and list decoding are also tried. If correction succeeds, the resulting codeword sequence is checked against QR structure and input conditions.

### Solving for unknown bits with linear equations

RS partial-bit constraints hold known bits fixed and use only unknown bits as variables.

Expanding the RS conditions over GF(256) into individual bits gives linear conditions over GF(2), the finite field containing 0 and 1. Addition in GF(2) is exclusive OR: equal values give 0 and different values give 1. The effect of each unknown bit on the syndromes is arranged as a column in a system of linear equations:

`A x = b`

- `x`: values of the unknown bits
- `A`: effects of each unknown bit on the RS conditions
- `b`: values determined by the known bits

The equations are transformed to eliminate variables in turn, identifying contradictions, bits with determined values, and variables that remain free. Incorrect known bits can cause contradictions; this method cannot correct those known bits. With `d` free variables, the RS conditions alone allow `2^d` solutions. The number of free variables is called the **degrees of freedom**.

Encoding mode, character or byte count, terminator, and other QR rules add constraints. The app checks whether the remaining degrees of freedom in each block fit the search limit. It also checks valid value ranges, such as the numbers representable by a group of digits.

With zero degrees of freedom, the selected format and known bits determine one RS solution. That solution undergoes the same QR-structure and input-condition checks as other candidates.

### Reducing erasures by trying temporary values

Partial-bit search selects codewords with one to four unknown bits, prioritizing those with fewer unknown bits. It assigns values within the per-block limit and tries conventional RS.

For example, a codeword with two unknown bits has four possible values. Assigning temporary values completes all eight bits, reducing the erasure count for conventional RS by one. This can make it possible to correct the remaining erasures and errors.

The partial-bit search limit also bounds the degrees of freedom when enumerating solutions from RS partial-bit constraints.

When `*` cells are marked, the app first attempts recovery with those cells left unknown. If the content cannot be decoded, it tries assigning `0 / 1` to the marked cells. Two cells, for example, give four combinations: `00 / 01 / 10 / 11`. The trial values are recorded in the calculation history.

### Known-bit error search

**Known-bit error search** is off by default. When enabled, it searches for up to one or two erroneous data/ECC bits whose values were known at repair start. The limit applies to the whole QR code, summed across all RS blocks, rather than separately to each block.

First, the search removes RS conditions that can be satisfied by choosing unknown-bit values and checks for discrepancies that unknown-bit assignments alone cannot remove. It tries no flips, one flipped bit, and, when enabled, two flipped bits. For hypotheses compatible with the remaining conditions, it solves linear equations for the unknown bits. QR-structure constraints are applied to the values after the hypothesized flips, and block solutions are combined and validated.

For two flips in one block, a lookup table uses the first bit’s projected discrepancy to find possible partners. Each pair is checked against the full discrepancy. If the table exceeds the available working memory, the search checks pairs sequentially.

Within a block, flip hypotheses share the same unknown-bit positions. When working memory permits, the search retains the elimination of their common coefficient matrix and updates the right-hand side for each hypothesis. This storage is charged to the working-memory budget. If it cannot be reserved, the search recomputes the equations without dropping hypotheses. Candidate order, trial counting, fixed-cell protection, and QR validation are unchanged.

This search starts from the original input without inheriting structure fills or assignments to `*` cells from earlier stages. A `*` cell remains unknown. Protected fixed cells cannot be flipped. The data/ECC error limit, selected version and orientation, and explicit ECC/mask selections still apply. When single-segment terminator and padding forcing is on, its header and suffix conditions remain enforced. When it is off, the encoding mode and character or byte count can be reconsidered for each flip hypothesis.

This is separate from conventional errors-and-erasures RS and list decoding. Later list decoding searches independently from the original input without inheriting these hypothesized known-bit flips. Candidates retain the hypothesized error positions and the calculation records used to solve unknown bits under those conditions. More than one candidate can satisfy the conditions.

## 6. Using QR data structure

QR data follows rules for encoding mode, character or byte count, content, termination, and filling unused space. QRevy uses these rules both to eliminate impossible solutions during calculation and to validate completed candidates.

A **segment** is a continuous portion of data encoded in one mode. Automatic filling assumes the data consists of one segment and examines structures compatible with the read mode and character or byte count.

### Filling, constraints during search, and final validation

QR structure serves three purposes:

| Purpose | Processing |
| --- | --- |
| Filling before error correction | Derive unknown bit values from an assumed mode and character or byte count. |
| Narrowing the search | Add conditions on RS free variables and combinations of block candidates. |
| Validating completed candidates | Check that the complete data stream follows QR rules. |

For example, three decimal digits use ten bits and must represent a value from 0 to 999. Even if the bits satisfy RS conditions, a value of 1,000 or more is invalid for three decimal digits.

With **Assume UTF-8 text in Byte mode** enabled, the search restricts unlabelled Byte segments by the ranges for UTF-8 leading and continuation bytes. It can discard a branch before materializing an RS assignment or extending a block combination. A character may span blocks as long as it fits within the declared Byte segment. An explicit encoding specified by **ECI**, information in the QR data that controls its interpretation, takes precedence.

After the terminator marking the end of the data, zero bits align the stream to the next eight-bit boundary. The remaining space is filled with alternating hexadecimal `EC` and `11` padding codewords. At the end of the available capacity, the app also checks cases where the terminator is shortened or omitted according to the remaining bit count.

If several mode and character/byte-count candidates remain, the app can fill bits that have the same value under every one of those candidates. For example, if a particular bit is a zero after the terminator under every candidate being considered, it can be filled with `0`.

### Terminator and padding filling and error limits

Here, **suffix** means the region from the terminator through the padding. **Force single-segment terminator and padding** changes the conditions for filling it.

| Setting | Behavior |
| --- | --- |
| Off | Tries suffix filling only when at least six known suffix bits match its rules. Also searches without filling and supports candidates with multiple segments. |
| On | Corrects the suffix using the mode and character or byte count read from the input or assumed through `*` trials. Rejects candidates if correction changes those values. |

Even with forcing off, suffix errors can be corrected within the **Known data/ECC bit error limit** when the mode and character or byte count are known. With either setting, errors are counted **against the input before repair**, including suffix corrections. For example, two suffix corrections, two payload corrections and two ECC corrections total six bits, so a five-bit limit excludes that candidate. Fixed-cell protection and specified ECC, mask and other conditions also apply.

### Retry with forcing for this run only

If no candidate decodes and forcing the suffix appears to allow decoding, the app offers **Retry this time only**. Accepting enables forcing for that run. The advanced setting stays off, and the runtime condition is recorded in history and saved work.

The offer is not shown after you interrupt a search or repeated for the same input and settings. You can also enable forcing manually in advanced settings when no offer appears.

## 7. List decoding

List decoding searches for multiple candidates beyond the conventional RS correction range. QRevy uses the GS, KV, and Wu methods.

![Left: no codeword lies within the conventional radius of the input. Right: the larger radius of list decoding reaches two codewords, which become candidates](diagrams/list-decoding-radius.svg)

The **correction radius** is the maximum number of codewords allowed to differ from the values supplied to that trial, excluding erasures. For the same correction radius, the app estimates work and memory for GS and Wu and selects one of them. KV uses weights to make use of partially known codewords.

### GS/Wu correction radii and candidate generation

Let `n` be the number of codewords used after excluding erasures and `k` the number of data codewords. The conventional RS error-correction radius is `floor((n − k) / 2)`, where `floor` rounds down to an integer.

GS and Wu consider radii one, two, or three codewords beyond the conventional RS radius, up to the selected extension limit. The app also applies a mathematical condition called the Johnson bound, allowing only radii `t` that satisfy:

`(n − t)² > n(k − 1)`

Even when the mathematical conditions hold, work or memory limits can prevent a trial from running.

GS represents codeword positions and values with two variables and builds a polynomial satisfying specified conditions at the read positions and values. This operation is called **interpolation**. It then finds relationships that make the polynomial zero, called roots, and constructs candidate codeword sequences.

Wu uses an error-location polynomial to find possible error positions and calculates correction values.

Both methods recheck that the number of codewords differing from the trial input is within the correction radius and that the RS conditions hold.

These methods can also be applied after assigning temporary values to unknown bits. Codewords still containing unknown bits are erasures. Differences here are measured against the values supplied to that trial. Since those may include temporary assignments, this count is distinct from mismatches against the starting input.

### How KV uses partially known codewords

For a codeword with `u` unknown bits, KV gives equal weight to the `2^u` values compatible with its known bits.

For example, `1010?011` is compatible with `10100011` and `10101011`. Each receives half the base weight.

Codewords with at most four unknown bits receive weights; those with five or more receive zero weight. These calculation weights are called **multiplicities**. The app interpolates a polynomial satisfying conditions determined by the multiplicities and obtains candidate sequences from its roots. Whenever a candidate codeword agrees with the known input bits, its assigned weight contributes to the agreement score. The score must exceed the required value based on the interpolation polynomial's degree, and the RS conditions are checked as well.

The extension limit restricts the GS/Wu correction radius. KV uses an agreement-score condition.

## 8. Validating the complete QR code and merging candidates

Solutions from individual blocks are combined into a data stream. If blocks have multiple solutions, their combinations are examined. When a partially assembled stream already violates QR structure, the app stops exploring continuations of that combination.

The completed data stream is checked against QR structure. If **Force single-segment terminator and padding** is on, that condition is checked too. The codewords are then returned to their QR positions to check agreement with fixed cells whose correction is disallowed and to check that input mismatches stay within the error limit. Candidates failing any condition are rejected.

Candidates that pass validation undergo final content decoding. Even when the content cannot be decoded, a structurally validated candidate can be retained.

In detailed repair with single-segment forcing off, the result of conventional RS on the original observations may have noncanonical padding. A parsed complete terminator then ends payload validation: byte alignment and alternating EC/11 padding are checked for annotation and ranking, but mismatches do not reject the candidate. All detailed-repair candidates in this mode must contain at least one data-bearing segment with a positive count. Invalid modes, lengths, values and applicable UTF-8 rules before the terminator remain rejection conditions. Shortened terminators still require zero bits. Tail codewords remain protected by RS, fixed-cell and mismatch-limit checks. Every other search, including image-based erasure retries, unknown-bit searches, list decoding and known-bit error search, requires canonical padding, because these searches try many corrections and rely on the padding to reject false combinations. Quick automatic repair requires canonical padding at every stage.

A noncanonical candidate ends the detailed search only when every block retains a conventional RS margin of at least 2. With a smaller margin, the candidate is kept and the remaining searches continue.

### Candidate identity and ranking

Results with the same version, ECC level, mask, and corrected codewords are merged into one candidate. Even if their text is the same, results differing in any of these properties remain separate candidates.

Candidates are compared in this order, using the next criterion when the preceding ones tie:

1. Successfully decoded content.
2. Canonical post-terminator padding.
3. Fewer format-information mismatches.
4. More format-information matches.
5. Fewer mismatches with known data/ECC bits.
6. More known bits compared.
7. A larger minimum conventional RS margin across blocks.
8. Fewer bits assigned trial values during search.
9. Fewer codewords affected by correction.
10. Fewer erased codewords.

The conventional RS margin for a calculation is `ECC codewords − erasures − 2 × erroneous codewords`. A margin calculated after filling or temporary assignments differs from the margin obtained by applying conventional RS directly to the starting input. Candidates using partial-bit constraints, known-bit error search, or list decoding are treated as having a margin of zero for ranking.

Cell confidence is an explanatory indicator based on value sources, image assessments, and agreement among the compared candidates.

The app separately records calculation methods that produced the same candidate, alternative calculations on the same input, and different reading attempts. One candidate can have several calculation records.

## 9. Search limits and the meaning of results

Detailed analysis and quick automatic repair record the search outcome separately for each combination of error-correction level and mask.

| State | Meaning |
|---|---|
| Validated candidate | The required search is complete and at least one candidate has passed validation. |
| Excluded under the selected conditions | No candidate can satisfy the selected conditions. |
| Unresolved | Whether candidates exist has not been established. This includes finding candidates while some combinations remain unchecked. |

If one decoding method cannot reach a conclusion, a later method can update the unresolved outcome for that combination. Success with a different error-correction level, mask, grid, or assumption does not resolve the unfinished search.

For `*` cells, every combination of 0/1 values must either yield a validated candidate or be excluded under the selected conditions. For example, two `*` cells require checking four combinations: 00, 01, 10, and 11. Finding a candidate for some combinations leaves the outcome unresolved if the others remain undecided. These checks can also resolve an unknown header needed for the single-segment assumption.

**Detailed analysis displays validated candidates even when the search remains unresolved. Quick automatic repair reports success when a trial yields exactly one candidate and completes the required search and validation.** Even with one candidate, that trial cannot be reported as successful if it retains unresolved searches, interruptions, time or memory limits, or candidates omitted because of the retention limit.

Search limits apply to the number of unknown bits assigned at once, combinations examined across blocks, calculation time, working memory, and the number of candidates and calculation records retained.

In detailed analysis, list decoding has a total allowance of ten minutes across all list-decoding calculations in one repair. Time spent on other methods is excluded. Quick automatic repair uses separate [time and resource limits](#time-and-resource-limits).

In both modes, the allowed number of mismatches with known data/ECC bits for list decoding is the smaller of the selected error limit and 5% of the total data/ECC bit count, rounded up.

In detailed analysis, known-bit error search has cumulative limits of 30 seconds and one million trials across all formats and reading attempts in one repair. Time spent on other methods is excluded. The partial-bit search / degrees-of-freedom limit, block-combination limits, working-memory limits, and candidate-retention limits also apply. Reaching the time or trial limit is reported with the stop reason and an indication that combinations remain unchecked. Quick automatic repair does not run known-bit error search.

Detailed analysis retains up to 256 selectable candidates, and quick automatic repair retains up to 32. Memory limits can reduce these counts.

If the search is interrupted, reaches the time limit, or runs out of memory, validated candidates already obtained remain in the results. The app distinguishes stopping an unfinished search from omitting found candidates or calculation records because of retention limits.

Search completion means the planned processing has finished under the settings and limits. Some combinations may remain unexamined because of those limits. Finding no candidates therefore does not establish that recovery is impossible, and finding one does not establish that no other solution exists.

Passing RS, QR-structure, and input-condition checks and decoding the content does not guarantee that it matches the original QR code. Candidate ranking and cell confidence help compare and review results. Neither these measures nor KV weights are probabilities of correctness.

## 10. Quick automatic repair

Quick automatic repair is a short recovery workflow for inputs that ordinary reading could not decode. It uses the same core decoding and validation as detailed analysis. See the [User Guide](USER_GUIDE.en.md#quick-automatic-repair) for operations.

### Overall flow

An imported image goes through the following stages. User cancellation takes precedence at every stage.

![Five stages on a time line: ordinary reading and the initial grid share five seconds, repair and contrast correction share five seconds, and the reduced copy has up to five separate seconds. One confirmed candidate ends the run; otherwise a retry can be offered](diagrams/quick-repair-flow.svg)

| Stage | What happens | Time allowance | Continues when |
| --- | --- | --- | --- |
| 1. Ordinary reading | Standard readers read the original image and enhanced copies ([Ordinary reading](#ordinary-reading)). | Within the 5-second preparation | Nothing could be read |
| 2. Initial grid estimation | Estimate a grid from boundaries, periodicity, Finders and similar evidence ([Section 2](#initial-grid-estimation-and-sampling-refinements)). | Within the 5-second preparation | A grid is found. Otherwise the run reports a failure. |
| 3. Repair | Decode while varying orientation, grid correction and assumptions ([Image correction and trial order](#image-correction-and-trial-order)). | 5 seconds for repair | No single candidate is confirmed |
| 4. Retry with local contrast correction | Estimate the grid and sample cells again on a corrected image. | The rest of the 5-second repair | No single candidate is confirmed |
| 5. Retry on a 50% copy | Repeat grid estimation, repair and local contrast correction on a reduced copy, then map the result back to the original image. | Up to 5 separate seconds | If nothing is confirmed, the original result is shown. |

After a failure, the user can choose the 20-second retry or the retry without time limits. The 20-second retry also runs stages 4 and 5 while time remains; the retry without time limits runs stage 5 first, without its time allowance, and then stages 3 and 4 at the original size. A retry is offered when the original repair reached a time or work limit, or when a limit kept stage 4 from finishing or stage 5 from starting or finishing. TXT matrices skip stages 1, 2, 4 and 5 and run only stage 3.

### Ordinary reading

ZXing-C++ reads the original image. If that fails, the following eight enhanced copies are tried in order. Each copy is read with ZXing-C++ first and then with ZXing Java.

| Copy | 100% | 75% | 50% |
| --- | --- | --- | --- |
| Original brightness | (already read as the original) | ✓ | ✓ |
| Darker (gamma 2.6) | ✓ | ✓ | ✓ |
| Brighter (gamma 0.6) | ✓ | ✓ | ✓ |

- Reductions use area averaging. A reduction whose shorter side would be under 21 pixels is skipped.
- Only results that pass the reader's own verification are used. Copies are never shown or saved.
- The copies have no separate time allowance; they continue within the 5-second preparation.

Example: a photo that came out too light can sometimes be read from the darker copy, and a photo with crushed blacks from the brighter copy.

### Decoding conditions and success

| Item | Automatic behavior |
| --- | --- |
| Unconfirmed format | First try assuming that observed data/ECC bits are correct. Explicit format selections remain enforced. |
| Error limits | Zero data/ECC errors in that trial. Otherwise 7% of all data/ECC bits, rounded up, and 5 bits of format information. |
| Assumptions | Try UTF-8 and single-segment assumptions separately and together when applicable. Record the accepted assumption with the result. |
| Decoding methods | Use conventional RS, bit constraints, and list decoding without tentative assignments. Do not assign ordinary `?` cells tentatively or run known-bit error search. |
| TXT cells marked `*` | If ordinary recovery is insufficient, try 0/1 assignments, including RS and list decoding using those assignments. Do not apply a cell-count limit. |
| RS solution enumeration | Preserve observed bits. Allow at most 8 free bits per block after QR structural constraints and 16,384 search nodes per decoding invocation. The zero-error trial does not enumerate remaining free bits. |
| List-decoding extension | +1 symbol per block. |
| Saved settings | Keep automatic execution conditions with the result without overwriting detailed-analysis settings. |

Examples of the error limit:

| Version | Data/ECC bits | Quick automatic repair limit (7%) | Detailed-analysis default (5%) |
| --- | --- | --- | --- |
| 1 | 208 | 15 | 11 |
| 2 | 352 | 25 | 18 |
| 4 | 800 | 56 | 40 |

Reporting success requires all of the following:

- Exactly one candidate remains in a trial. A second valid candidate ends that search early.
- The necessary validation is complete. Unresolved formats or combinations, time or memory limits, and omitted candidates prevent automatic success even when one candidate remains.
- Candidate identity and per-format outcomes follow the common rules in the preceding sections.

With a zero error limit, one provably inconsistent RS block excludes that input, even if other blocks have free bits. No enumeration is needed. This check also applies to detailed analysis and to inputs after conditions such as the single-segment assumption have been applied. A contradiction in one derived input cannot exclude another unchecked input. Diagnostics retain the assumptions and `*` assignments used.

### Image correction and trial order

For images, try the four rotations and their mirrors in the order in which the fixed patterns fit. When the estimated grid has assigned Finder roles, its orientation is tried first and is also the first to receive LM and curved-grid correction; the other orientations are not skipped. The first two orientations are corrected. Enable LM and curved-grid correction without changing saved LM choices or grids. TXT matrices already specify cell positions and values, so skip automatic thresholds, LM correction, and curved-grid correction.

A cell is read only when all slightly shifted readings agree; otherwise it is `?`. Quick automatic image repair turns **Treat large uniform 0/1 regions as unknown (?)** ON. Covered Finder, timing, and other function patterns are included. Cells set to **Fixed (no correction)** remain protected. The option is also ON in detailed analysis when exactly one candidate is confirmed. It does not apply to TXT matrices. See [Detecting large uniform regions](#detecting-large-uniform-regions) for its detection rules.

Each promising grid is tried in this order:

1. If the format is unconfirmed, a zero-error trial checks the format.
2. Decode with conventional RS and bit constraints, without assumptions. Grids with more than half their cells unknown defer this decoding.
3. For the first grid tried, repeat steps 1 and 2 once on the same grid with cells from a locally contrast-adjusted image. A candidate confirmed here opens detailed analysis with the same settings as in stage 4.
4. Apply LM correction and try the corrected grid without assumptions. If the initial grid has more than half its cells unknown, curved correction comes first.
5. Generate curved candidates progressively and decode them while keeping the two grids with the fewest unknown cells. Try Finder/alignment correction, timing-pattern refinement, then Finder-only correction; search contours at other resolutions only when needed. When a kept grid cannot be decoded, try one reading of it with every cell decided (described below).
6. Decode the kept grids, the LM-corrected grid and the initial grid with UTF-8 and single-segment assumptions added.
7. On the same grids, add image-derived temporary erasures and list decoding without tentative assignments.
8. Generate [tracked grids](#tracked-grid) and then [cell-tracked grids](#cell-tracked-grid). Those among the two grids with the fewest unknown cells are decoded without assumptions, then with every cell decided, then with the assumptions of step 6, then as in step 7.

Tracking takes long and hardly helps a grid in a wrong orientation. A grid that gave no correction candidate in step 5 therefore waits with step 8 until all trials of the other grids have ended. A grid whose Finder roles and polarity the initial estimate established does not wait: a hidden Finder alone is enough to leave step 5 without candidates.

When the initial estimate [followed a bent symbol from two Finders](#only-two-outlines), that bent grid is read before the steps above. It is decoded without assumptions and then read with every cell decided (described below). If this does not confirm a single candidate, the steps above follow. The trials with added assumptions and the extended search also use this grid, before the correction candidates found on the way.

**One reading with every cell decided** is for curved grids that keep too many `?` cells because of pale cells or small uneven shades. The black maximum and white minimum are estimated on the locally contrast-adjusted image, and the brightness midway between them becomes the single threshold that decides each cell as 0 or 1 from its center brightness. Large uniform regions still become `?`. It is decoded once, without assumptions and with the same selection checks. The decided values are estimates, so RS correction alone has to find the wrong ones. Some images, such as those with covered parts, are better read with cells left as `?`, so this reading follows the ordinary decoding. Unless it confirms exactly one candidate, neither the reading nor its candidates enter the result. When it does, detailed analysis opens with **Read cells from a locally contrast-adjusted image** and **Estimate cells that change with position as 0/1 from their center brightness** ON, and with **Set thresholds automatically** OFF and the threshold used, so that it can reproduce the same reading.

Each trial may continue until the time allowance of its stage ends or the user cancels. In the first repair after importing an image (stages 3 to 5), however, the following decodings have a work limit, because they rarely succeed and take long. This leaves time for the other corrections.

- Decoding of readings with more than half of the cells unknown.
- Trials in step 7 that add the UTF-8 or single-segment assumption.

The limit is a number of progress checks during decoding: 2,000, or 500 times the version if that is larger. It limits the amount of work, not the time, so the stopping point does not depend on the speed of the device. Retries and TXT matrices have no such limit.

A decoding stopped by this limit is never reported as a success, but its candidates are kept. When blur correction reads the cells with several thresholds, the limit no longer applies once one of those readings has a candidate, so that a contradiction is not missed. If an earlier one was stopped, a candidate found after it is not reported as a success either. If a decoding was stopped and nothing is confirmed, the 20-second retry is offered.

Blurred images also get a blur-corrected reading ([Blur correction](#blur-correction)). It is tried on each of the two highest-ranked orientations after step 2 (step 3 for the first grid), on the LM-corrected grid in step 4, and on each remaining orientation after its decoding. First, the blur shape is estimated on fixed patterns. The reading follows only when all of the following hold:

- The blur is at least σ 0.25 modules for a Gaussian, or at least 0.7 modules for motion.
- It explains the fixed patterns better than a sharp image: the residual ratio is below 0.95.
- The grid is read in the orientation whose fixed patterns fit best among its eight orientations (within 5%), compared with the selected blur. When the current orientation is not that one, the best orientation is read at once instead of at its turn. A transposed orientation fits them equally and is also read.
- A short preview at 3 pixels per module (20 iterations, one corner refinement) leaves a fixed-cell darkness error below 0.10. This is a screening condition for attempting the full reading, not proof of successful decoding.

Within one run, only an identical grid reuses its blur estimate, orientation comparison and preview, and is not read again. Any corner refinement gets fresh evidence, including after an unsuccessful preview. Its transpose reuses them as well, and its reading is the transposed module darkness; only decoding is repeated.

During the retry on a locally contrast-adjusted copy, blur is estimated and read on the original photograph, and the reading is recorded without local contrast correction. The darkness is classified at three unknown bands, with thresholds 89/166, 64/191 and 38/217. Each band is decoded like any other trial. A candidate is selected when it is the sole reportable candidate of at least one band and no band reports a different candidate. Bands fail in different ways: narrow bands keep a few confidently wrong cells, which breaks calculations that trust every read bit, and wide bands leave too many unknown cells. Detailed analysis then opens with **Read cells from blur-corrected module darkness** ON and the thresholds of a reporting band. The 64/191 band is preferred, which keeps automatic thresholds ON.

Stage 5 helps when a grid is found faster on a reduced image, as in blurred photographs with large cells. Selection checks are unchanged. Detailed analysis may search the reduced copy for a grid when it finds none, but it reads the cells from the original image.

When exactly one candidate is confirmed, detailed analysis takes over the search conditions of the successful trial: the error limits for format information and for data/ECC, the additional search beyond ordinary RS, and the character-encoding and single-segment assumptions. For example, the data/ECC error limit is that of the trial (7% or 0 bits) instead of the detailed-analysis default (5%). For images, it also takes over the corners, version, orientation and polarity of the decoded grid and the way its cells were read, including the thresholds. Without a confirmed candidate, neither the settings nor the grid are carried over; detailed analysis [estimates the grid again](#the-grid-that-opens-detailed-analysis) when it opens. For blur-corrected readings, detailed analysis estimates the blur again, so its result can differ even at the same corners.

The local contrast correction in stage 4 normalizes each pixel by the brightness around it, within a square whose radius is 1/18 of the shorter image side. On the corrected image, cells whose reading changes under small sampling shifts are estimated from their center brightness. Selection checks are unchanged. The result replaces the original only when it confirms a candidate; otherwise the original candidates are kept. When it confirms a candidate, detailed analysis opens with **Read cells from a locally contrast-adjusted image** and **Estimate cells that change with position as 0/1 from their center brightness** ON so that it can reproduce the same reading. The editable image is unchanged.

In detailed analysis, when at most two Finders can be verified and no alignment pattern is detected, LM-enabled analysis checks the grid before correction in addition to the displayed corrected grid. Both use the same manual edits, fixed cells, and explicit decoding conditions. Finders are counted from image evidence, not manual assignments. The grid before correction is not checked when the displayed grid is a curved correction that lies exactly on the lower-right alignment pattern and gives a candidate: reading a bent symbol with a flat grid produces many false candidates.

### Time and resource limits

| Run | Time allowance |
| --- | --- |
| Ordinary image analysis | 5 seconds for preparation/grid estimation, then a separate 5 seconds for repair, and up to 5 more seconds for the retry on a 50% copy. |
| Ordinary TXT automatic repair | 5 seconds for repair. |
| First eligible input after startup | Up to 1.5 extra seconds. Images share this across preparation and repair: at most 6.5 seconds for preparation and 11.5 seconds combined, not counting the retry on a 50% copy. TXT repair gets at most 6.5 seconds. |
| 20-second retry | 20 seconds shared by any missing initial-grid estimation and repair. |
| Retry without time limits | Remove time limits; retain search-count, memory, and validation constraints. |

- The first eligible input is the first image analysis with automatic repair ON, or TXT automatic repair. Image, camera, and TXT inputs share this allowance; screen rotation does not reset it.
- Each allowance covers a whole stage. Individual decoding, LM correction, list decoding and curved-candidate generation have no separate time allowances; they stop when the overall allowance ends. The first repair after an import also has a work limit for some decodings ([Image correction and trial order](#image-correction-and-trial-order)).
- Queueing time is excluded. Work already in progress can exceed the allowance before it checks for cancellation.
- During initial grid estimation with no boundary, the check of three Finders on the original image stops after about 120 milliseconds so that faster routes such as local brightness correction can run.

### Thresholds and margins

The main thresholds, with the range over which success counts and decoded text did not change when each value was moved on the development evaluation images (about 100 images). These ranges depend on the evaluation images and are only a guide. Correctness is established by validation after repair. Values marked **fragile** are values for which some images read only near that value, so the best value is likely to move with different images.

| Threshold | Value | Range without change | Notes |
| --- | --- | --- | --- |
| Structural mismatch limit (Finder, timing) | 25% for boundaries, 20% for three Finders | 25% only for boundaries | 20% for boundaries loses one image; 30% loses another. At 25%, three Finders accept a wrong-version grid on a synthetic image. |
| Least alignment-pattern agreement of a grid followed from two Finders | 0.7 | Not measured | On bent synthetic images, correct grids reached about 1.0 and wrong ones at most 0.55. |
| Separator mismatch limit (each Finder) | 50% | Not measured | 90% of the grids accepted on the evaluation images were at most 6.7%. |
| Mismatch limit for grids that fail only on the timing patterns | 35% | 30–60% | At 45% and above, failing runs take longer. |
| Grid-candidate ambiguity margin | 0.03 | 0–0.06 | |
| Advance check of three Finders | about 120 ms | 5–3,000 ms | Removing the cutoff loses one image. |
| Data/ECC error limit | 7% | 7% (5–6% loses one image; 3–4% loses more) | 2,400 synthetic symbols showed no misreads up to 12%. |
| Format-information error limit | 5 bits | 5–6 bits | 4 and 7 bits both lose images. |
| Darker copy | gamma 2.6 | 2.6 only | **Fragile.** 2.2 loses one image; 2.0 and 3.0 lose another. |
| Brighter copy | gamma 0.6 | 0.55–0.6 | **Fragile.** One image reads only near 0.6. |
| 75% reduced copy | 75% | 60–97% | |
| 50% reduced copy | 50% | 50% only | **Fragile.** Other values from 40% to 60% lose an image that reads at 50%. |
| Local contrast radius | 1/18 of the shorter side | 1/18 only | **Fragile.** 1/15 and 1/22 also lose images and take longer. |
| Uniform-region seed | 5×5 cells | 4–8 cells | |
| Preparation allowance | 5 seconds | 1.5–20 seconds | Success counts do not change; only the time spent on failures does. |
| Repair allowance | 5 seconds | 5–6 seconds | 4 seconds can lose one time-critical image. |
| Work limit of one decoding (first repair) | 2,000 progress checks, or 500 × version if larger | Not measured | None of 2,166 synthetic symbols (versions 1–40, 3–60% unknown) that decode without the limit is lost. Among readings with more than half of the cells unknown, successful decodings needed at most 7,780 checks (version 40). |
| Retry allowance | 20 seconds | 20–25 seconds | 15 seconds loses one image. |

For limits and scheduling, see [QuickAutoRecovery.kt](../androidApp/src/main/java/io/github/earthdiver/qrrepair/core/QuickAutoRecovery.kt). For grid reuse during retries, see [AutomaticRepairDiagnosticSession.kt](../androidApp/src/main/java/io/github/earthdiver/qrrepair/AutomaticRepairDiagnosticSession.kt).
