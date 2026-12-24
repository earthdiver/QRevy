# Understanding repair results

English | [Japanese](RECOVERY_RESULT_FIELDS.ja.md)

This reference explains results, diagnostics, and the reasons shown for repaired cells. For operations and settings, see the [User Guide](USER_GUIDE.en.md). For search order and when each method applies, see [QRevy recovery strategy](RECOVERY_STRATEGY.en.md).

QR codes include error-correction code (ECC) data. Passing Reed–Solomon (RS) checks alone does not prove that the recovered content is correct. Independently verify important recovered information.

## Identify the outcome

A **validated candidate** passes QR structure checks and the specified input conditions. A **decoded candidate** also passes final decoding of the QR data. QR data can contain text or binary data.

| Display | Meaning | What to check |
| --- | --- | --- |
| N recovery candidates meeting the specified conditions were found. | The listed candidates passed validation; decoding is reported separately | Content, differences between candidates, and search completion |
| The QR data format was verified / The data cannot be displayed as text. | The selected candidate passed structure checks, but final decoding failed | **Data** and cell repair reasons; the QR can still be selected and exported |
| No recovery candidate was found in the checked range. | No selectable candidate was retained | Input conditions, rejection reasons, and search completion |

When no repair candidate is found, **Data** shows the input, including its unknown values (`?`), and result-image export is unavailable. Partially readable input shown in diagnostics is not a decoded result: it stops at unknown bits or invalid values.

## Candidates and content

When results combine several trials, diagnostics separate **Trial that produced the selected candidate (displayed settings)** from **Cumulative results across trial conditions and grids**. The trial count describes the candidates retained from that trial. The cumulative count also includes candidates obtained under other assumptions or grids.

A **segment** is a continuous section of QR data encoded in one mode. For example, automatic repair can select one candidate from a trial assuming UTF-8 text encoding and a single segment while retaining three candidates across all trials. Select each candidate to inspect its own conditions.

The result list combines candidates from all reading attempts, retaining up to 256 in detailed analysis or 32 in quick automatic repair. Each attempt uses one combination of grid position and reading conditions. Memory limits can reduce the retained count, and retention limits can leave other candidates out of the list.

Each distinct recovered QR counts once. **Calculation methods yielding this QR** describes the methods and reading attempts that produced it.

The number of **distinct data codeword sequences** compares the encoded data, not only the displayed text. For example, two candidates that encode `ABC` differently display the same text but count as two sequences.

Copying content and candidate-agreement analysis require decoded candidates. Displaying and copying content preserve the complete recovered string, including when it is interpreted as a web address (URL) or contact.

For a message split across several QR symbols (**Structured Append**), the result shows this symbol's position, total count, and parity (a value used to check the complete message). QRevy handles individual symbols; it does not join them or verify the complete message's parity.

## Search completion and omissions

Finding a candidate and completing the search are separate outcomes.

When a candidate is selected from multiple trials, the result summary shows the conditions and termination of the trial that produced it. Counts across all conditions and omissions are labeled separately. Under **Processing in this run**, **Search records across trials (including other conditions and grids)** retains aggregate evidence, including earlier trials that did not succeed. These records include the selected trial; they are not failures of the selected candidate. Without a selected trial, the summary describes the whole search.

| Display | Meaning |
| --- | --- |
| Search completed within the specified conditions and search policy. | The app finished the checks defined by the selected conditions and search method. It did not necessarily check every mathematically possible solution. When an additional-search boundary or a count/work limit is recorded, the specific termination reason below is shown. |
| Additional search after finding a candidate ended at the boundary defined by the search policy. | Normal termination at the additional-search boundary; combinations beyond it were not checked. It is not a timeout. |
| Candidate combination checks / candidate filtering ended at the count / amount of work defined by the search policy. | Normal termination at a combination-count or work limit. The remaining combinations or branches were not checked. |
| A trial / list-decoding fallback / known-bit error search reached its time limit. | The named work timed out; remaining checks in that work were not performed. Other trials can still succeed. |
| A decoding reached its work limit. | The first quick automatic repair stopped a long decoding early; its remaining checks were not performed. The 20-second retry has no such limit. |
| Search was interrupted by the user. | Checks remaining at interruption were not performed. Memory limits and internal errors have their own explanations. |
| Unknown-bit combinations exceeded this calculation's enumeration range. | The calculation could not determine candidate existence beyond its range. Format records identify the affected ECC/masks. Other explanations identify missing header information, unresolved star assignments, or calculations that could not correct the observed input. |
| Search completion could not be determined. | Execution records are insufficient. Missing reasons are stated explicitly rather than inferred to be timeouts or normal completion. |
| Showing N highest-ranked candidates (others omitted) / Candidates omitted: yes (retention limit) | Some candidates already found are absent from the list and cannot be selected. This is separate from unfinished searching. |

In detailed analysis, list decoding has a cumulative time allowance of **600 seconds (10 minutes) per repair**, excluding ordinary searches. Known-bit error search has a separate cumulative allowance of 30 seconds and one million trials. When it runs, its trial count is shown; reaching its time or trial limit is reported as a reason combinations remain unchecked. Quick automatic repair uses separate [time allowances and retry limits](RECOVERY_STRATEGY.en.md#time-and-resource-limits).

Search time limits are reported separately from user interruption. Timed-out trials remain in the record even if a later trial succeeds. Timeout, insufficient memory, or interruption preserves validated candidates already found. A completed search does not establish uniqueness, and completion without a candidate does not prove that no solution exists.

Quick automatic repair ends when a trial meets its success criteria. A repair can also reach a configured search boundary before its time allowance expires. Termination notices describe checks that were not performed or could not determine a result; they do not mean processing is still running.

### Examples of normal termination

The counts below are hypothetical examples, not actual search limits or settings. The number of combinations checked also differs from the number of recovery candidates found.

| Termination type | Example | What was not checked |
| --- | --- | --- |
| Completed within the specified conditions and search policy | The selected conditions yield 80 combinations to check, and all 80 checks finish. Candidates may or may not be found. | Possibilities outside the selected conditions and search method. For example, a trial assuming a single segment excludes QR codes with multiple segments. |
| Additional search after finding a candidate ended at the prescribed boundary | The initial plan is to check 100 combinations. A candidate is found at combination 20, and checks continue through combination 100. More combinations exist, but the search range is not expanded further. | Combinations 101 onward. Finding a candidate is the reason for not expanding the additional search. |
| Ended at a count or work limit | The plan allows at most 1,000 combination checks. More combinations remain, but the search ends after checking 1,000. | Combinations 1,001 onward. The amount of search allowed, rather than candidate existence alone, determines termination. |

## Input agreement and QR settings

| Field | Meaning |
| --- | --- |
| Version | The QR's size; `V3`, for example, means version 3. |
| Error correction level (ECC level) | `L / M / Q / H`. At the same version, these provide increasing amounts of error-correction data. Recovery also depends on where damage occurs. |
| Mask | A numbered pattern (`0–7`) applied to the QR data. The selected mask affects how cell values are interpreted. |
| Format-information mismatches | Differences between the candidate and the two copies of format information (error-correction level and mask) in the input QR code. |
| Data/ECC-region mismatches | Disagreements in the encoded content and error-correction data. QR function patterns and other information outside this region are excluded. |

Mismatch counts compare the candidate with known `0 / 1` values at repair start, including manual edits. For example, `3 / 80` means that three of the 80 compared bits disagree. Unknown cells, including temporary values tried for `*`, are excluded. With zero compared bits, agreement is unknown.

Format comparison also excludes **fixed 0/1 cells whose values are determined by explicit ECC/mask selections alone**. Tentative edits remain in the comparison. This exclusion still applies when the setting allowing correction of fixed values is enabled.

An error limit of **0 bits** requires agreement at every compared known bit. Increasing an error limit does not permit changes to protected fixed cells. Explicit version, ECC, and mask selections are enforced.

## Diagnostic details

| Section | What it describes |
| --- | --- |
| Settings for this run | The settings used for this repair |
| Input before repair | The starting input and its conventional RS reference check |
| Processing in this run | Candidate methods and calculation records, format/trial search records, list-decoding execution status, and single-segment forcing application status |
| Verification results | Structure checks, final decoding, and input mismatches |

A **codeword** is a group of eight bits. In RS calculation records, **symbol** and **byte** also refer to this unit. An **RS block** is a group of codewords processed together for error correction. Counts of unknown or corrected codewords differ from counts of repaired cells: filling one unknown bit can resolve a whole codeword.

### Settings shown

| Field | How to read it |
| --- | --- |
| Search by assuming black/white values for ? | **OFF** for a zero limit, or **up to N bits per RS block** for a positive limit. The 0/1 search for cells marked `*` is outside this limit. Even when OFF, RS constraints are still used to solve unknown cells. |
| Exact RS residual dimension limit | The limit for searching RS solutions that preserve known bits. It is shown separately from temporary assignments to `?`. See the [meaning of degrees of freedom](#calculation-terms). |
| Projective mapping from four corners | Describes how the grid is mapped; it does not imply that the corners were manually assigned. |

Results from **Retry this time only** show the runtime forcing condition. It applies to this run and its history restoration even while the saved advanced setting remains off.

### Reference checks before repair

The conventional RS reference check uses the input before structure-based filling or temporary assignments. Reference calculations describe their own input and conditions; one failed calculation does not establish why the whole search failed.

When no candidate is found, **Processing in this run** explains the recorded outcome, while the result summary reports completion. Without search-wide records, completion remains unknown even if the reference input's search completed.

### Methods shown in diagnostics

Method names describe how candidate values were calculated, often separately for each RS block. The values used can include structure-based fills and temporary assignments made before that calculation.

| Method | Meaning |
| --- | --- |
| Conventional RS | Fills unknown codewords and corrects wrong values within the usual RS range. Any codeword containing an unknown bit is treated as an erasure. |
| Conventional RS with temporary image erasures | Conventional RS is retried with the listed codewords in the block treated as erasures for this calculation only. Mismatches are counted against the original known bits. |
| Partial-bit constraints | Solves for unknown bits while preserving the known bits at that stage. It cannot correct a wrong known bit. |
| Known-bit error search | Hypothesizes error positions in known bits and solves for unknown bits using the values after those flips. This is separate from conventional RS and list decoding. |
| Bit search / priority-cell bit search | Tries `0 / 1` assignments for selected unknown bits before further checks. Priority-cell search uses cells marked `*`. Trial values are assumptions. |
| Structure filling | Fills values implied by the QR data structure being tested, such as mode, length, terminator, and padding. Some fills depend on the single-segment assumption. |
| Guruswami–Sudan (GS) | Uses known codeword positions and values to find RS candidates beyond the usual correction range. |
| Koetter–Vardy (KV) | Weights possible codeword values consistent with known bits and searches for sufficient weighted agreement. These weights are calculation parameters, not probabilities or image-brightness measurements. |
| Wu | Searches error-location patterns and checks their implied corrections beyond the usual RS range. |

Method names do not rank confidence. Multiple methods producing the same candidate do not provide independent proof that it is correct.

### Calculation records

**Calculation methods yielding this QR** labels multiple methods A, B, and so on. **Used for cell explanations** identifies the method supplying per-cell repair provenance. Details show calculations for each RS block. Whole-QR methods, alternative block calculations, and other reading attempts have separate counts; none is a count of additional repair candidates. Retention-limit omissions are indicated.

Alternative block calculations also show their temporary image-erasure descriptions.

**Known-bit error search: N changed bits** counts the known bits hypothesized to be flipped in that block. See [Coordinates and bit numbers](#coordinates-and-bit-numbers) for how the changed positions are numbered.

A method marked **same QR without filling** has a recorded alternative that obtains the same QR without fills under matching input, format, settings, priority assignments, and other conditions. Filling can still resolve unknown values or change known values during calculation. Fill records show unmasked before/after values, including priority assignments in the before value. Comparisons between methods do not describe a sequence of processing steps.

**List decoding execution status** keeps recorded status, trial counts, and elapsed time visible. **Show calculation details** reveals method/radius breakdowns, reused results, and skip reasons; these details start closed regardless of execution status. Counts and elapsed time concern list decoding. Trial and completion counts describe block calculations rather than repaired QR candidates.

When no candidate is found and single-segment forcing was ON, **Single-segment terminator and padding forcing application status** separately reports whether that assumption could be applied.

The scope in these headings matters: **whole search** includes trials that did not produce the selected candidate. **Selected candidate's input** and **reference diagnostic input** cover only the named input because search-wide records are unavailable. A skipped calculation and an interrupted calculation have different meanings; read their reasons together with search completion.

### Calculation terms

| Display | Meaning |
| --- | --- |
| Correction radius | The maximum number of non-erased codewords that may differ from the values used in that trial. It is not the number of repaired bits or differences from the original QR. |
| Remaining erasures | Codewords still treated as unknown after any filling or temporary assignments. They are counted separately from errors within the correction radius. |
| List decoding: OFF / Extension limit: +1 / +2 / +3 | OFF disables GS, Wu, and KV in both list-decoding stages. +1 to +3 specify the requested GS/Wu extension beyond the conventional RS radius for each block, given its remaining erasures. It counts codewords. Applicability, time, and memory limits can prevent reaching it; KV uses its own score condition. |
| Conventional RS correction margin | ECC symbols − erasures − 2 × erroneous codewords. A value calculated after filling or temporary assignments does not describe the starting input's margin. Without a correction result, the margin is unknown. Partial-bit constraints, known-bit error search, and list decoding have no conventional RS margin. |
| Agreement score / Required score | KV's weighted agreement total and the minimum needed by that calculation. These are neither probabilities nor the candidate-agreement counts shown for cells. |
| Multiplicity / Base multiplicity | The weight used to build GS/KV calculation conditions. KV shares its base weight among compatible codeword values. Larger values can increase work; they do not indicate greater confidence. |
| Y degree | A degree limit in the equations used by GS/KV. It describes the calculation, not the number or correctness of candidates. |
| Johnson bound | A mathematical condition limiting the GS/Wu correction radius used by the app. A trial that does not meet this condition is skipped; that does not prove that no repair exists. |

The **degrees of freedom** value counts unknown bits that can be chosen independently while satisfying RS conditions, under the selected format and the known-bit values used in that calculation, including hypothesized flips for known-bit error search. Zero means one RS solution under those assumptions, before checking QR content; it does not count recovered candidates.

Suggestions for additional cells to check can appear even without a validated candidate. An estimate of zero additional bits does not guarantee recovery: known values may be wrong, or the search may reach a limit. Rejection reasons identify conditions to review, such as a fixed edit or a format-information mismatch limit.

## Cell repair reasons

A cell's details distinguish its input value, final value, main reason, and supporting evidence. Reasons explain how the value was obtained.

| Repair-reason border | Category | Meaning |
| --- | --- | --- |
| Green | QR structure | The selected version and format determine the value, as in a finder pattern, separator, timing pattern, alignment pattern, version information, the fixed dark module, or remainder bits. This depends on those selections being correct. |
| Ochre | Format information | The selected error-correction level and mask determine the value of a format-information cell. This depends on those selections being correct. |
| Orange | RS | **RS erasure recovery** fills an input `?`; **RS error correction** changes an input `0` or `1`. |
| Purple | Payload constraint | Rules for the QR's content, length, end marker, or padding (data filling unused space after the content) supplied the value. It may depend on an assumed data structure. |
| Magenta | Bit-level candidate search | The search tried `0 / 1` values for unknown bits within a limit. |
| Blue | User edit | The user specified the value or its source. **Input** shows whether it was fixed, tentative, or fixed with correction allowed. |
| Gray | Other | No more specific category applies; the reason is shown as **Repair**. |

Cells recovered through known-bit error search show that method name. Cells changed as hypothesized error positions also identify that change.

**Supporting evidence** supports the final value. For example, if a structure rule fills `0` and RS later changes it to `1`, the earlier `0` appears only as intermediate history.

**Single-segment terminator and padding forcing** reports whether that setting was enabled and applied to this candidate. Relabeling a cell's source without changing its value does not highlight it as changed.

**After removing the QR mask** shows before/after codeword values, with `?` for unknown bits and brackets around the selected bit.

Format-information cells show their role, bit position, and comparisons between the two copies. The data-region **Unmask** display does not change these cells.

### Coordinates and bit numbers

| Display | Numbering |
| --- | --- |
| Cell coordinates `(x,y)` | Start at zero. |
| Codeword numbers, RS block numbers, and positions within a block | Start at one. Changed positions in calculation records use codeword numbers within the block. |
| Changed known-bit positions in calculation records | Start at zero at the rightmost, least significant bit (LSB), and count toward the left. |
| Bit positions within a codeword in cell details | Start at one at the leftmost bit, and count toward the right. |

For example, the rightmost bit of an eight-bit codeword is bit 0 in calculation records and bit 8 in cell details.

## Cell confidence and candidate agreement

**Input-cell relative confidence** describes the input before repair, which can include manual edits. **Candidate assessment** also considers evidence such as candidate agreement. Both are explanatory scores, not probabilities of correctness.

**Candidate agreement** counts candidates whose value at a cell matches the selected candidate. For example, `12 / 16` means that 12 of the 16 compared candidates agree at that cell.

The comparison uses up to 16 of the highest-ranked **decoded candidates from the same reading attempt**, always including the selected decoded candidate. It appears when at least two candidates can be compared. It does not necessarily cover every candidate in the result list.

The accompanying **validated candidates in total** count covers retained decoded candidates from that reading attempt, excluding other attempts. Candidate-based suggestions apply only to the candidates compared. Even `16 / 16` does not establish agreement with excluded or undiscovered candidates, or prove that the cell is correct.
