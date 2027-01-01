package io.github.earthdiver.qrrepair

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import io.github.earthdiver.qrrepair.core.QrCellRegions
import io.github.earthdiver.qrrepair.core.RepairReasonKind
import io.github.earthdiver.qrrepair.core.Coord
import io.github.earthdiver.qrrepair.core.FinderRole
import io.github.earthdiver.qrrepair.core.GridGeometry
import io.github.earthdiver.qrrepair.core.ModuleValue
import io.github.earthdiver.qrrepair.core.PolarityMode
import io.github.earthdiver.qrrepair.core.PreprocessSettings
import io.github.earthdiver.qrrepair.core.SamplingProfile
import io.github.earthdiver.qrrepair.core.QrMatrix
import io.github.earthdiver.qrrepair.core.FormatEditConflict
import io.github.earthdiver.qrrepair.core.RecoveryEngine
import io.github.earthdiver.qrrepair.ui.BitmapUtils
import io.github.earthdiver.qrrepair.ui.EditorTool
import io.github.earthdiver.qrrepair.ui.PreprocessOverlayView
import java.util.concurrent.atomic.AtomicInteger

/** Keeps the same draft alive while the result page is visible. */
internal class PreprocessEditorSession(
    val open: (PreprocessPage) -> Unit,
    val close: () -> Unit,
    val captureDraft: () -> PreprocessEditorDraft,
)

/** Session effects owned outside the dialog. Unsaved edits remain local to the dialog. */
internal interface PreprocessDialogHost {
    fun retains(image: BitmapUtils.Prepared): Boolean
    fun save(draft: PreprocessSave)
    fun showSavedStatus()
    fun startRecovery()
    fun canShowResult(): Boolean = false
    fun showResult() = Unit
    fun showHome() = Unit
    fun editorOpened(session: PreprocessEditorSession) = Unit
    fun editorClosed(session: PreprocessEditorSession) = Unit
    fun saveDiagnosticInput(bitmap: Bitmap, owned: Boolean)
    fun saveTextMatrix(matrix: QrMatrix)
}

/** Pause after the last arrow step before the slower curved correction is recalculated. */
internal const val CORNER_NUDGE_IDLE_MILLIS = 600L

/** Owns the pre-repair pages, their interactions, and temporary transformed images. */
internal class PreprocessDialogController(
    private val activity: Activity,
    private val preprocessSettings: PreprocessSettings,
    private val source: BitmapUtils.Prepared,
    private val initialWorking: BitmapUtils.Prepared,
    private val savedCellEditState: PreRecoveryCellEditState?,
    private val executor: java.util.concurrent.Executor,
    private val finderSearchGeneration: AtomicInteger,
    private val recoveryEngine: RecoveryEngine,
    private val host: PreprocessDialogHost,
    private val restoredDraft: PreprocessEditorDraft? = null,
    private val savedCorrection: SavedCorrectionPreview? = null,
    private val gridMemory: io.github.earthdiver.qrrepair.core.GridEstimationMemory = io.github.earthdiver.qrrepair.core.GridEstimationMemory(),
    private val detectGrid: (io.github.earthdiver.qrrepair.core.LumaImage, Bitmap, PreprocessSettings,
        io.github.earthdiver.qrrepair.core.RecoveryCancellation, outlinesFirst: Boolean) -> PreprocessGridDetection.Result? =
        { image, bitmap, settings, stop, outlinesFirst -> PreprocessGridDetection.detect(image, bitmap, settings, stop, outlinesFirst, gridMemory.of(image)) },
) {
    fun show(initialPage: PreprocessPage = PreprocessPage.BASIC) = with(activity) {
        val preprocessSettings = restoredDraft?.settings ?: this@PreprocessDialogController.preprocessSettings
        val modernStyle = AppStylePreferences.isModern(this)
        var validateCellEdits: (Map<Coord, ModuleValue>) -> Boolean = { true }
        val editor = PreprocessEditorModel(preprocessSettings, source, initialWorking,
            savedCellEditState, restoredDraft, host::retains) { validateCellEdits(it) }
        editor.restoreCorrectionPreview(savedCorrection)
        var applyingDetection = false
        var refreshClassificationMatrix: () -> Unit = {}
        var refreshPreRecoveryDataPage: () -> Unit = {}
        val previewCoordinator = PreprocessPreviewCoordinator(editor, executor, { runOnUiThread(it) }) {
            refreshClassificationMatrix()
            refreshPreRecoveryDataPage()
        }
        val dialogState = editor.settings
        val searchSettings = dialogState.search
        val cellEditState = editor.cells
        var navigatePreprocessPage: (PreprocessPage) -> Unit = {}
        var savePreprocess: () -> Unit = {}
        var submitPreprocess: () -> Unit = {}
        var cancelPreprocess: () -> Unit = {}
        var noteDraftChange: (String, String, String) -> Unit = { _, _, _ -> }
        var updatePageLayout: (PreprocessPage) -> Unit = {}
        var manualFocus = false
        var workflowNavigation: ModernWorkflowNavigation? = null
        var showResultPage: () -> Unit = {}
        var preEditStatus: TextView? = null
        var preEditCountStatus: TextView? = null
        var largeCellEditor: PreprocessLargeCellEditor? = null
        var classificationLegend: TextView? = null
        var preEditSourceControl: CellSourceControl? = null
        var refreshSourceControls: () -> Unit = {}
        var refreshSelectedCellStatus: (QrMatrix?) -> Unit = {}
        var refreshPriorityControl: () -> Unit = {}
        fun updatePreEditCountStatus() {
            refreshPriorityControl()
            preEditCountStatus?.text = cellEditState.compactCountLabel
            largeCellEditor?.countStatus?.text = cellEditState.countLabel
            refreshSourceControls()
        }
        val overlay = PreprocessOverlayView(this).apply {
            setMirroredInput(preprocessSettings.mirroredInput)
            setBitmap(editor.working.bitmap)
            setVersion(preprocessSettings.version)
            preprocessSettings.manualQuad?.let {
                if (preprocessSettings.logicalGridAssigned) setImageQuad(it) else setPhysicalImageQuad(it)
            } ?: if (preprocessSettings.logicalGridAssigned) setImageQuad(imageQuad()) else Unit
            setManualCorners(preprocessSettings.manualCorners.keys)
            setFinderPoints(preprocessSettings.manualFinders)
            visibleFinderRole = preprocessSettings.visibleFinderRole
            setConfirmedFinderPolarity(preprocessSettings.confirmedFinderPolarity)
            onClassificationSummaryChanged = { summary -> classificationLegend?.text = summary }
            val fixedHeight = (resources.displayMetrics.heightPixels * .42).toInt().coerceIn(dp(240), dp(420))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, fixedHeight)
        }
        var cellEditorPageVisible = false
        overlay.setOnTouchListener { _, _ -> cellEditorPageVisible && previewCoordinator.samplingPending }
        var userGeometryEdited = false
        overlay.onGeometryEdited = { userGeometryEdited = true }
        val polarityModes = listOf(PolarityMode.AUTO, PolarityMode.NORMAL, PolarityMode.INVERTED)
        val polarity = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            listOf(ui("自動", "Auto"), ui("通常", "Normal"), ui("反転", "Inverted")).forEachIndexed { index, label ->
                addView(RadioButton(activity).apply {
                    id = View.generateViewId(); text = label; tag = polarityModes[index]
                }, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            val selected = polarityModes.indexOf(preprocessSettings.polarity).coerceAtLeast(0)
            check(getChildAt(selected).id)
        }
        fun selectedPolarity(): PolarityMode =
            polarity.findViewById<RadioButton>(polarity.checkedRadioButtonId)?.tag as? PolarityMode ?: PolarityMode.AUTO
        val thresholds = PreprocessThresholdControls(this, preprocessSettings)
        val useUnknownColors = CheckBox(this).apply {
            text = ui("自動検出された色クラスタを不明領域（?）として扱う", "Treat detected color clusters as unknown (?)")
            isChecked = preprocessSettings.useUnknownColorClusters && preprocessSettings.unknownColorClusters.isNotEmpty()
            isEnabled = preprocessSettings.unknownColorClusters.isNotEmpty()
        }
        val useUniformRegions = CheckBox(this).apply {
            text = ui("大きな0/1の連続領域を不明領域（?）として扱う", "Treat large uniform 0/1 regions as unknown (?)")
            isChecked = preprocessSettings.useUniformRegionUnknowns
        }
        val decideShiftSensitiveCells = CheckBox(this).apply {
            text = ui("位置で白黒が変わるセルを中心の明るさで0/1と推定する",
                "Estimate cells that change with position as 0/1 from their center brightness")
            isChecked = preprocessSettings.decideShiftSensitiveCells
        }
        val localContrastSampling = CheckBox(this).apply {
            text = ui("局所コントラスト補正した画像からセルを読み取る", "Read cells from a locally contrast-adjusted image")
            isChecked = preprocessSettings.localContrastSampling
        }
        val blurCorrection = CheckBox(this).apply {
            text = ui("ぼけを推定・補正したセルの濃さから読み取る", "Read cells from blur-corrected module darkness")
            isChecked = preprocessSettings.blurCorrection
        }
        val lmCorrection = CheckBox(this).apply {
            text = ui("LM法で格子を補正", "Correct grid using LM")
            isChecked = editor.lmEnabled
        }
        val distortionCorrection = CheckBox(this).apply {
            setText(R.string.image_distortion_correction)
            isChecked = editor.settings.distortionCorrection
        }
        val jointCorrectionHint = TextView(this).apply {
            text = ui("両方ONの場合、射影変換と曲面を同時に最適化します。", "When both are on, the projective transform and curvature are jointly optimized.")
        }
        val lmStatus = TextView(this)
        val lmControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(lmCorrection)
            addView(lmStatus)
            addView(distortionCorrection)
            addView(jointCorrectionHint)
        }
        val searchQuadNeighborhood = CheckBox(this).apply {
            text = ui("サンプリング位置を自動微調整する", "Automatically fine-tune sampling position")
            isChecked = preprocessSettings.searchQuadNeighborhood
        }
        val assumeUtf8ByteSegments = CheckBox(this).apply {
            setText(R.string.assume_utf8_byte_segments)
            isChecked = preprocessSettings.assumeUtf8ByteSegments
        }
        val trustKnownPayloadCount = CheckBox(this).apply {
            text = ui("単一セグメントの終端後構造を強制する", "Force single-segment terminator and padding")
            isChecked = preprocessSettings.trustKnownPayloadCount
        }
        val allowFixedCorrections = CheckBox(this).apply {
            setText(R.string.allow_fixed_corrections)
            isChecked = !preprocessSettings.lockManualBits
        }
        val version = SeekBar(this).apply { max = 39; progress = preprocessSettings.version - 1 }
        var cachedCellRegions = QrCellRegions(version.progress + 1)
        fun cellRegions(): QrCellRegions {
            if (cachedCellRegions.version != version.progress + 1) cachedCellRegions = QrCellRegions(version.progress + 1)
            return cachedCellRegions
        }
        fun cellRegionLabel(coord: Coord): String {
            val regions = cellRegions()
            if (!regions.contains(coord)) return getString(R.string.cell_region_outside)
            if (coord in regions.codewordCoordinates) return getString(R.string.cell_region_codeword)
            return getString(when (regions.structureAt(coord)) {
                RepairReasonKind.FINDER_PATTERN -> R.string.cell_region_finder
                RepairReasonKind.SEPARATOR -> R.string.cell_region_separator
                RepairReasonKind.TIMING_PATTERN -> R.string.cell_region_timing
                RepairReasonKind.ALIGNMENT_PATTERN -> R.string.cell_region_alignment
                RepairReasonKind.FORMAT_INFORMATION -> R.string.cell_region_format
                RepairReasonKind.VERSION_INFORMATION -> R.string.cell_region_version
                RepairReasonKind.FIXED_DARK_MODULE -> R.string.cell_region_dark
                null -> R.string.cell_region_remainder
                else -> R.string.cell_region_structure
            })
        }
        var versionControl: PreprocessVersionControl? = null
        var activePreviewProfile: SamplingProfile? = null
        var committedVersion = preprocessSettings.version
        var checkVersionErrorLimit: () -> Unit = {}
        fun invalidateSamplingPreview() {
            finderSearchGeneration.incrementAndGet()
            overlay.clearCornerSelection()
        }
        fun revalidatePrioritySearch() {
            val removed = cellEditState.revalidatePrioritySearch { it in cellRegions().codewordCoordinates }
            if (removed.isEmpty()) return
            updatePreEditCountStatus()
            val coordinates = removed.joinToString(" ") { "(${it.x},${it.y})" }
            val message = getString(R.string.priority_revalidated, coordinates)
            AlertDialog.Builder(activity).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
            noteDraftChange("priority-validation", getString(R.string.priority_revalidation_title), coordinates)
        }
        fun controlSnapshot() = PreprocessControlSnapshot(
            polarity = selectedPolarity(),
            automaticThresholds = thresholds.automatic,
            blackProgress = thresholds.blackMax,
            whiteProgress = thresholds.whiteMin - 1,
            useUnknownColors = useUnknownColors.isChecked,
            useUniformRegions = useUniformRegions.isChecked,
            decideShiftSensitiveCells = decideShiftSensitiveCells.isChecked,
            localContrastSampling = localContrastSampling.isChecked,
            blurCorrection = blurCorrection.isChecked,
            version = version.progress + 1,
            lockCorners = true,
            lockVersion = true,
            searchQuadNeighborhood = searchQuadNeighborhood.isChecked,
            trustKnownPayloadCount = trustKnownPayloadCount.isChecked,
            assumeUtf8ByteSegments = assumeUtf8ByteSegments.isChecked,
            lockManualBits = !allowFixedCorrections.isChecked,
            prioritySearchLimit = cellEditState.priorityLimit,
        )
        fun previewInverted(): Boolean = when (overlay.confirmedFinderPolarity()) {
            io.github.earthdiver.qrrepair.core.FinderPolarity.INVERTED -> true
            io.github.earthdiver.qrrepair.core.FinderPolarity.NORMAL -> false
            else -> selectedPolarity() == PolarityMode.INVERTED
        }
        var refreshCornerControls: () -> Unit = {}
        fun refreshLabels() {
            if (applyingDetection) return
            refreshCornerControls()
            thresholds.refreshLabels(previewInverted())
            versionControl?.refresh()
            val profile = SamplingProfile(
                dialogState.previewSettings(controlSnapshot()),
                inverted = previewInverted(),
            )
            activePreviewProfile = profile
            refreshClassificationMatrix()
        }
        val thresholdInputs = thresholds.bind(
            previewInverted = ::previewInverted,
            onInvalidate = ::invalidateSamplingPreview,
            onChanged = ::refreshLabels,
            onInteraction = overlay::clearCornerSelection,
            noteDraftChange = { key, label, detail -> noteDraftChange(key, label, detail) },
        )
        fun imageSettings() = dialogState.imageSettings(version.progress + 1)
        fun replaceTransformedImage(before: PreprocessSettings, after: PreprocessSettings) {
            val toSource = BitmapUtils.imageTransform(source.bitmap, before).sourceToImage.inverse()
            val toImage = BitmapUtils.imageTransform(source.bitmap, after).sourceToImage
            val next = BitmapUtils.forSettings(source, after)
            try {
                overlay.remapImage(next.bitmap, toSource, toImage)
            } catch (error: Throwable) {
                if (next.bitmap !== source.bitmap && next.bitmap !== editor.working.bitmap) next.bitmap.recycle()
                throw error
            }
            editor.replaceWorking(next)
        }
        fun commitVersion(requested: Int) {
            editor.invalidateCorrections()
            val nextVersion = requested.coerceIn(1, 40)
            // Build before changing the draft so allocation/transform failure cannot leave
            // settings pointing to an image prepared for a different Version.
            if (dialogState.perspectiveCorrectionQuad != null) {
                val before = imageSettings().copy(version = committedVersion)
                replaceTransformedImage(before, before.copy(version = nextVersion))
            }
            // Even an empty edit map can have Undo/Redo entries in the old coordinates.
            cellEditState.clearAll()
            overlay.clearCellEditing()
            updatePreEditCountStatus()
            invalidateSamplingPreview()
            committedVersion = nextVersion
            version.progress = committedVersion - 1
            overlay.setVersion(committedVersion)
            if (!overlay.isLogicalGridAssigned()) overlay.setPhysicalImageQuad(overlay.imageQuad())
            revalidatePrioritySearch()
            refreshLabels()
            noteDraftChange("version", ui("QRバージョンを変更", "Changed QR Version"), committedVersion.toString())
            checkVersionErrorLimit()
        }
        versionControl = PreprocessVersionControl(activity,
            currentVersion = { committedVersion },
            hasEdits = { cellEditState.edits.isNotEmpty() },
            onInteraction = overlay::clearCornerSelection,
            onSameVersion = {
                if (!overlay.isLogicalGridAssigned()) overlay.setPhysicalImageQuad(overlay.imageQuad())
                refreshLabels()
            },
            onCommit = ::commitVersion,
        )
        polarity.setOnCheckedChangeListener { group, checkedId ->
            invalidateSamplingPreview()
            val label = group.findViewById<RadioButton>(checkedId)?.text?.toString().orEmpty()
            noteDraftChange("polarity", ui("白黒極性を変更", "Changed polarity"), label)
            refreshLabels()
        }
        useUnknownColors.setOnCheckedChangeListener { _, checked ->
            invalidateSamplingPreview(); refreshLabels()
            noteDraftChange("unknown-colors", ui("色付き不明領域を変更", "Changed colored unknown regions"), if (checked) "ON" else "OFF")
        }
        useUniformRegions.setOnCheckedChangeListener { _, checked ->
            invalidateSamplingPreview(); refreshLabels()
            noteDraftChange("uniform-regions", ui("0/1の連続領域の扱いを変更", "Changed uniform 0/1 regions"), if (checked) "ON" else "OFF")
        }
        decideShiftSensitiveCells.setOnCheckedChangeListener { _, checked ->
            invalidateSamplingPreview(); refreshLabels()
            noteDraftChange("shift-sensitive-cells", ui("位置で白黒が変わるセルの扱いを変更", "Changed cells that change with position"),
                if (checked) "ON" else "OFF")
        }
        localContrastSampling.setOnCheckedChangeListener { _, checked ->
            val before = imageSettings()
            dialogState.localContrastSampling = checked
            replaceTransformedImage(before, imageSettings())
            invalidateSamplingPreview(); refreshLabels()
            noteDraftChange("local-contrast-sampling", ui("局所コントラスト補正した読み取りを変更", "Changed locally contrast-adjusted reading"),
                if (checked) "ON" else "OFF")
        }
        blurCorrection.setOnCheckedChangeListener { _, checked ->
            invalidateSamplingPreview(); refreshLabels()
            noteDraftChange("blur-correction", ui("ぼけ補正を変更", "Changed blur correction"), if (checked) "ON" else "OFF")
        }
        allowFixedCorrections.setOnCheckedChangeListener { _, checked ->
            refreshClassificationMatrix()
            noteDraftChange("fixed-corrections", getString(R.string.allow_fixed_corrections), if (checked) "ON" else "OFF")
        }
        searchQuadNeighborhood.setOnCheckedChangeListener { _, checked ->
            if (checked && cellEditState.edits.isNotEmpty()) {
                Toast.makeText(this, ui("近傍探索では編集セルが参照する画像位置が移動する場合があります。", "Nearby geometry search may move the image positions referenced by edited cells."), Toast.LENGTH_LONG).show()
            }
            noteDraftChange("quad-neighborhood", ui("四隅近傍探索を変更", "Changed nearby geometry search"), if (checked) "ON" else "OFF")
        }
        refreshLabels()
        overlay.onLogicalGridAssigned = { quarterTurns ->
            if (quarterTurns != 0) {
                cellEditState.rotateCoordinates(17 + 4 * (version.progress + 1), quarterTurns)
            }
            revalidatePrioritySearch()
            refreshClassificationMatrix()
        }
        overlay.onFinderPlacementRejected = {
            Toast.makeText(
                this,
                ui(
                    "指定済みFinderから推定される位置と離れすぎています。格子またはFinder役割を確認してください。",
                    "This point is too far from the position implied by the confirmed Finder. Check the grid or Finder roles."
                ),
                Toast.LENGTH_LONG,
            ).show()
        }
        val finderRefinements = FinderRefinementCoordinator(executor, { runOnUiThread(it) },
            finderSearchGeneration, { editor.working })
        overlay.onFinderHintPlaced = finderHint@{ role, hint, grid, physicalGrid ->
            // Without a detected Finder the tap only names a corner of the grid; it never moves the grid.
            fun assignRoleOnly(outcome: io.github.earthdiver.qrrepair.core.FinderRefinementOutcome =
                io.github.earthdiver.qrrepair.core.FinderRefinementOutcome.NOT_FOUND) {
                val failure = if (outcome == io.github.earthdiver.qrrepair.core.FinderRefinementOutcome.REJECTED)
                    ui("Finder候補は見つかりましたが、位置や模様の条件を満たさないため採用しませんでした。",
                        "Finder candidates were found, but none met the position or pattern requirements.")
                else ui("Finderを検出できませんでした。", "No Finder was detected.")
                val label = when (role) {
                    FinderRole.TOP_LEFT -> getString(R.string.top_left)
                    FinderRole.TOP_RIGHT -> getString(R.string.top_right)
                    FinderRole.BOTTOM_LEFT -> getString(R.string.bottom_left)
                }
                val message = when (overlay.assignFinderRole(role, hint)) {
                    PreprocessOverlayView.RoleAssignment.ASSIGNED -> {
                        refreshCornerControls()
                        noteDraftChange("corner-orientation", ui("Finder役割を指定", "Assigned Finder role"), label)
                        ui("格子は動かさずに$label の役割だけを指定しました。位置は四隅で調整してください。",
                            "Only the $label role was assigned and the grid was not moved. Adjust the corners to place it.")
                    }
                    PreprocessOverlayView.RoleAssignment.KEPT_CONFIRMED ->
                        ui("確定済みの$label Finderは変更していません。", "The confirmed $label Finder is unchanged.")
                    PreprocessOverlayView.RoleAssignment.ORIENTED_BY_CONFIRMED ->
                        ui("格子の向きは確定済みのFinderで決まっているため、変更していません。", "The grid orientation is set by the confirmed Finder and is unchanged.")
                    PreprocessOverlayView.RoleAssignment.NO_GRID ->
                        ui("四隅を調整してから役割を指定してください。", "Adjust the corners, then assign the role.")
                    PreprocessOverlayView.RoleAssignment.TOO_FAR ->
                        ui("格子の角にあるFinderの位置をタップしてください。", "Tap the Finder position at a corner of the grid.")
                }
                Toast.makeText(this, "$failure $message", Toast.LENGTH_LONG).show()
            }
            val profile = activePreviewProfile ?: return@finderHint assignRoleOnly()
            // Search around the tap with the grid as it was before the tap: nothing is committed yet, so
            // the tap cannot shift the grid and mask the parts of the Finder that it misses.
            val finderProfile = profile.copy(settings = profile.settings.copy(
                manualQuad = grid,
                logicalGridAssigned = grid != null,
                confirmedFinderPolarity = overlay.confirmedFinderPolarity(),
            ))
            Toast.makeText(this, ui("指定位置の周辺からFinderを精密探索中…", "Refining the Finder near the selected position…"), Toast.LENGTH_SHORT).show()
            finderRefinements.request(finderProfile.settings, hint, role, physicalGrid,
                onNotFound = ::assignRoleOnly,
                onRefined = { refined ->
                    if (overlay.placeFinder(role, hint, refined)) {
                        editor.invalidateCorrections()
                        refreshCornerControls()
                        refreshClassificationMatrix()
                        Toast.makeText(this, ui("Finder位置を自動補正しました（モジュール幅 ${"%.1f".format(refined.moduleSize)}px）", "Finder position refined (module width ${"%.1f".format(refined.moduleSize)} px)"), Toast.LENGTH_SHORT).show()
                    }
                },
                // Keep incomplete pattern evidence separate from a tap outside the detected bounds.
                confirm = { refinement, accept ->
                    AlertDialog.Builder(activity)
                        .setMessage(if (refinement.tapOnFinder)
                            ui("Finderの模様を部分的に検出しました。検出した中心を使いますか？", "Only part of the Finder pattern was detected. Use the detected center?")
                        else ui("タップ位置はFinderの外側です。近くで検出したFinderの中心を使いますか？", "The tapped point is outside the Finder. Use the Finder center detected nearby?"))
                        .setPositiveButton(ui("検出位置を使う", "Use detected position")) { _, _ -> accept() }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                },
            )
        }
        overlay.onFinderRemoved = { role ->
            editor.invalidateCorrections()
            refreshCornerControls()
            // A refinement launched when this Finder was placed may still be running. Do not
            // allow its delayed result to confirm the Finder again after the user removed it.
            finderSearchGeneration.incrementAndGet()
            val label = when (role) {
                FinderRole.TOP_LEFT -> getString(R.string.top_left)
                FinderRole.TOP_RIGHT -> getString(R.string.top_right)
                FinderRole.BOTTOM_LEFT -> getString(R.string.bottom_left)
            }
            userGeometryEdited = true
            refreshClassificationMatrix()
            noteDraftChange("finder-$role", ui("$label Finderを解除", "Removed $label Finder"), role.name)
            Toast.makeText(this, ui("$label のFinder確定を解除しました。", "The $label Finder was unconfirmed."), Toast.LENGTH_SHORT).show()
        }
        fun rotateBy(delta: Float) {
            finderSearchGeneration.incrementAndGet()
            val before = imageSettings()
            replaceTransformedImage(before, before.copy(rotationDegrees = dialogState.rotationAfter(delta)))
            dialogState.rotateBy(delta)
            userGeometryEdited = true
            noteDraftChange("rotation", ui("画像を回転", "Rotated image"), "${"%.1f".format(dialogState.rotationDegrees)}°")
            refreshLabels()
            Toast.makeText(activity, ui("回転 ${"%.1f".format(dialogState.rotationDegrees)}°", "Rotation ${"%.1f".format(dialogState.rotationDegrees)}°"), Toast.LENGTH_SHORT).show()
        }
        fun enterRotation() {
            io.github.earthdiver.qrrepair.ui.RotationAngleDialog.show(activity, dialogState.rotationDegrees) { target ->
                // rotationAfter rounds and normalizes, so the difference reproduces the entered angle.
                val delta = target - dialogState.rotationDegrees
                if (dialogState.rotationAfter(delta) != dialogState.rotationDegrees) rotateBy(delta)
            }
        }
        fun resetRotation() {
            if (dialogState.rotationDegrees == 0f) return
            finderSearchGeneration.incrementAndGet()
            val before = imageSettings()
            replaceTransformedImage(before, before.copy(rotationDegrees = 0f))
            dialogState.resetRotation()
            userGeometryEdited = true
            refreshLabels()
            noteDraftChange("rotation", ui("画像回転をリセット", "Reset image rotation"), "0°")
        }
        val searchControls = PreprocessSearchControls(
            activity, searchSettings, cellEditState, { version.progress + 1 },
            refreshLabels = { refreshLabels() },
            updatePreEditCountStatus = ::updatePreEditCountStatus,
            noteDraftChange = { key, label, detail -> noteDraftChange(key, label, detail) },
        )
        checkVersionErrorLimit = searchControls::refreshForVersionChange
        refreshPriorityControl = searchControls::refreshPriorityLimit
        val mirroredInput = CheckBox(this).apply {
            setText(R.string.mirrored_input)
            isChecked = dialogState.mirroredInput
            setOnCheckedChangeListener { _, checked ->
                finderSearchGeneration.incrementAndGet()
                dialogState.mirroredInput = checked
                editor.invalidateCorrections()
                overlay.setMirroredInput(checked)
                cellEditState.transposeCoordinates()
                userGeometryEdited = true
                revalidatePrioritySearch()
                refreshLabels()
                cellEditState.selectedCells.firstOrNull()?.let(overlay::selectEditCell)
                overlay.setCellSelection(cellEditState.selectedCells, cellEditState.selection.isRectangle, cellEditState.selection.focus)
                refreshSelectedCellStatus(null)
                noteDraftChange("mirrored-input", getString(R.string.mirrored_input), if (checked) "ON" else "OFF")
            }
        }
        fun geometrySnapshot() = PreprocessGeometrySnapshot(
            logicalGridAssigned = overlay.isLogicalGridAssigned(),
            quad = overlay.imageQuad(),
            manualCorners = overlay.manualCorners(),
            finders = overlay.finderPoints(),
            visibleFinderRole = overlay.visibleFinderRole,
            confirmedFinderPolarity = overlay.confirmedFinderPolarity(),
        )
        fun sampleImageMatrix(): Pair<GridGeometry, QrMatrix>? {
            val preview = previewCoordinator.sample(::controlSnapshot, ::geometrySnapshot)
            if (preview == null) return null
            preview.stats.thresholds?.let { pair ->
                thresholds.showSampledPair(pair.blackMax, pair.whiteMin, previewInverted())
            }
            activePreviewProfile = preview.profile.copy(settings = preview.profile.settings.copy(
                blackMax = thresholds.blackMax, whiteMin = thresholds.whiteMin,
            ))
            return preview.geometry to preview.matrix
        }
        fun refreshPreRecoveryMatrix(): Pair<GridGeometry, QrMatrix>? {
            val (g, matrix) = sampleImageMatrix() ?: return null
            cellEditState.applyTo(matrix, allowFixedCorrections.isChecked)
            // Cell edits (including *, undo and redo) must update eligibility immediately.
            val headerComplete = recoveryEngine.hasTrustablePayloadHeader(
                matrix, searchSettings.formatConstraint, searchSettings.effectiveFormatMismatchLimit(), manualEdits = cellEditState.fixedEdits)
            trustKnownPayloadCount.isEnabled = headerComplete || trustKnownPayloadCount.isChecked
            return g to matrix
        }
        val detailsPage = PreRecoveryDetailedSettingsPage(
            this,
            buttonFactory = ::button,
            scrollRow = { views -> scrollRow(*views) },
            polarity = polarity,
            searchQuadNeighborhood = searchQuadNeighborhood,
            assumeUtf8ByteSegments = assumeUtf8ByteSegments,
            trustKnownPayloadCount = trustKnownPayloadCount,
            allowFixedCorrections = allowFixedCorrections,
            formatMismatchLimitControl = searchControls.formatMismatchLimitControl,
            dataEccMismatchLimitControl = searchControls.dataEccMismatchLimitControl,
            prioritySearchControl = searchControls.priorityLimitButton,
            partialBitSearchControl = searchControls.partialBitSearchControl,
            listDecodingControl = searchControls.listDecodingControl,
            actions = DetailedSettingsPageActions(
                rotateBy = ::rotateBy,
                enterRotation = ::enterRotation,
                resetRotation = ::resetRotation,
                saveTextMatrix = {
                    val matrix = refreshPreRecoveryMatrix()?.second
                    if (matrix == null) {
                        Toast.makeText(activity, R.string.text_matrix_unavailable, Toast.LENGTH_LONG).show()
                    } else {
                        host.saveTextMatrix(matrix)
                    }
                },
                saveDiagnosticInput = {
                    val diagnostic = BitmapUtils.forSettings(source, imageSettings(), quietModules = 4.0).bitmap
                    host.saveDiagnosticInput(diagnostic, owned = diagnostic !== source.bitmap)
                },
            ),
        ).view
        fun setManualFocus(enabled: Boolean) {
            manualFocus = enabled
            overlay.highlightManualOnly = enabled
            largeCellEditor?.editorView?.highlightManualOnly = enabled
            preEditSourceControl?.setManualFocus(enabled)
            largeCellEditor?.sourceControl?.setManualFocus(enabled)
        }
        refreshSourceControls = {
            val baseline = if (cellEditState.selectedCells.isNotEmpty()) sampleImageMatrix()?.second else null
            preEditSourceControl?.update(cellEditState, baseline, allowFixedCorrections.isChecked)
            largeCellEditor?.sourceControl?.update(cellEditState, baseline, allowFixedCorrections.isChecked)
        }
        val correctionControl = button("") {
            val choices = editor.correction.candidates.indices.map { index ->
                ui("補正候補 ${index + 1}", "Correction candidate ${index + 1}")
            }.toTypedArray()
            AlertDialog.Builder(activity)
                .setTitle(ui("表示・修復に使う補正候補", "Correction for preview and repair"))
                .setSingleChoiceItems(choices, editor.correction.selectedIndex) { selection, index ->
                    previewCoordinator.selectCorrection(index)
                    selection.dismiss()
                    refreshClassificationMatrix()
                    refreshPreRecoveryDataPage()
                    noteDraftChange("correction-candidate", ui("補正候補を選択", "Selected correction candidate"), "${index + 1}")
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }.apply { visibility = if (editor.settings.distortionCorrection) View.VISIBLE else View.GONE }
        lmControls.addView(correctionControl, lmControls.indexOfChild(distortionCorrection) + 1)
        fun updateCorrectionControl() {
            correctionControl.visibility = if (editor.settings.distortionCorrection) View.VISIBLE else View.GONE
            val state = editor.correction
            correctionControl.isEnabled = state.complete && (state.candidates.size > 1 || editor.samplingFailed)
            correctionControl.text = when {
                !overlay.isLogicalGridAssigned() -> ui("曲面補正: QRの向きを指定してください", "Distortion: assign the QR orientation")
                previewCoordinator.geometryDragging -> ui("曲面補正: 指を離すと再計算", "Distortion: release to recalculate")
                previewCoordinator.curveDeferred -> ui("曲面補正: 操作が止まると再計算", "Distortion: recalculates when you pause")
                !state.complete -> ui("曲面補正: 計算中…", "Distortion: calculating…")
                !state.refinementReady -> ui("曲面補正: 候補 ${state.selectedIndex + 1}/${state.candidates.size} を補正中…",
                    "Distortion: refining candidate ${state.selectedIndex + 1}/${state.candidates.size}…")
                editor.samplingFailed -> ui("格子の読み取りに失敗: タップして再試行", "Grid sampling failed: tap to retry")
                previewCoordinator.samplingPending -> ui("曲面補正: セルを読み取り中…", "Distortion: reading cells…")
                state.failed && state.selected?.warp != null -> ui("再計算に失敗: 保存した補正を使用", "Recalculation failed: using the saved correction")
                state.failed -> ui("補正計算に失敗: 直線格子を使用", "Correction failed: using the straight grid")
                state.selected?.warp == null -> ui("補正点を検出できません: 直線格子を使用", "No correction landmarks: using the straight grid")
                else -> ui("曲面補正: 候補 ${state.selectedIndex + 1}/${state.candidates.size}",
                    "Distortion: candidate ${state.selectedIndex + 1}/${state.candidates.size}")
            } + if (state.memoryLimited) ui("\nメモリ上限により補正探索の一部を省略しました", "\nSome correction searches were omitted due to the memory limit") else ""
        }
        distortionCorrection.setOnCheckedChangeListener { _, checked ->
            editor.selectDistortion(checked)
            refreshClassificationMatrix()
            refreshPreRecoveryDataPage()
            noteDraftChange("distortion-grid", ui("曲面格子補正", "Curved grid correction"), if (checked) "ON" else "OFF")
        }
        lmCorrection.setOnCheckedChangeListener { _, checked ->
            if (checked != editor.lmEnabled) {
                editor.selectLm(checked)
                refreshClassificationMatrix()
                refreshPreRecoveryDataPage()
                noteDraftChange("lm-grid", ui("LM格子補正", "LM grid correction"), if (checked) "ON" else "OFF")
            }
        }
        refreshClassificationMatrix = refresh@{
            if (applyingDetection) return@refresh
            previewCoordinator.requestCorrection(controlSnapshot(), geometrySnapshot())
            lmCorrection.isChecked = editor.lmEnabled
            lmCorrection.isEnabled = overlay.isLogicalGridAssigned() && !previewCoordinator.geometryDragging
            lmStatus.text = when {
                editor.lmEnabled && previewCoordinator.geometryDragging -> ui("角の操作が終わるまで補正を停止中", "Correction paused until corner editing finishes")
                !overlay.isLogicalGridAssigned() -> ui("四隅とFinderの役割を指定してください", "Assign the corners and Finder roles")
                editor.lmEnabled && editor.usesCurveSeed -> if (editor.correction.complete && editor.correction.refinementReady)
                    ui("曲面格子の補正計算が完了", "Curved grid refinement completed")
                    else ui("曲面格子を補正中…", "Refining curved grid…")
                (editor.lm.failed || editor.lmUnavailable) -> ui("補正を適用できませんでした", "Correction could not be applied")
                editor.lmEnabled && !editor.lm.complete -> ui("補正中…", "Correcting…")
                editor.lmEnabled -> ui("補正済み", "Correction applied")
                editor.lm.complete -> ui("補正はOFFです", "Correction is off")
                else -> ""
            }
            refreshSourceControls()
            val preview = refreshPreRecoveryMatrix()
            updateCorrectionControl()
            largeCellEditor?.editorView?.visibility = if (preview == null) View.INVISIBLE else View.VISIBLE
            if (preview == null) {
                val tool = overlay.cellEditorTool
                overlay.clearCellEditing()
                overlay.cellEditorTool = tool
                classificationLegend?.text = if (editor.samplingFailed)
                    ui("格子の読み取りに失敗しました", "Grid sampling failed")
                else ui("セルを読み取り中…", "Reading cells…")
            }
            preview?.let { (geometry, matrix) ->
                if (cellEditorPageVisible) overlay.setCellEditing(geometry, matrix, cellEditState.selection.focus, sourceQuad = overlay.imageQuad())
                else overlay.setCellEditPreview(geometry, matrix, sourceQuad = overlay.imageQuad())
                overlay.setCellSelection(cellEditState.selectedCells, cellEditState.selection.isRectangle, cellEditState.selection.focus)
                largeCellEditor?.editorView?.setDocument(editor.working.bitmap, geometry, matrix, keepViewport = true)
                largeCellEditor?.editorView?.setSelection(cellEditState.selectedCells, cellEditState.selection.isRectangle, cellEditState.selection.focus)
            }
        }
        val refreshDraggedGrid = Runnable { if (overlay.isAttachedToWindow) refreshClassificationMatrix() }
        val resumeCurve = Runnable {
            previewCoordinator.resumeCurve()
            if (overlay.isAttachedToWindow) refreshClassificationMatrix()
        }
        overlay.onFinderGeometryEdited = {
            editor.invalidateCorrections()
            updateCorrectionControl()
            userGeometryEdited = true
        }
        overlay.onGeometryEdited = {
            previewCoordinator.geometryEdited()
            lmCorrection.isEnabled = false
            updateCorrectionControl()
            userGeometryEdited = true
            overlay.removeCallbacks(refreshDraggedGrid)
            overlay.postDelayed(refreshDraggedGrid, 120L)
        }
        fun selectPreEditCell(x: Int, y: Int) {
            overlay.selectEditCell(Coord(x, y))
            cellEditState.select(setOf(Coord(x, y)))
            val refreshed = refreshPreRecoveryMatrix()
            refreshed?.let { (geometry, matrix) ->
                overlay.setCellEditing(geometry, matrix, Coord(x, y), sourceQuad = overlay.imageQuad())
                largeCellEditor?.editorView?.setDocument(editor.working.bitmap, geometry, matrix, keepViewport = true)
                largeCellEditor?.editorView?.setSelected(x, y)
            }
            refreshSelectedCellStatus(refreshed?.second)
            refreshSourceControls()
        }
        refreshSelectedCellStatus = { matrix ->
            val coord = overlay.selectedEditCell()
            if (coord != null) {
                val (x, y) = coord
                val value = (matrix ?: refreshPreRecoveryMatrix()?.second)?.get(x, y)?.value
                val kind = cellRegionLabel(Coord(x, y))
                val label = if (coord in cellEditState.prioritySearch) "*" else when (value) { ModuleValue.ZERO -> "0"; ModuleValue.ONE -> "1"; else -> "?" }
                preEditStatus?.text = ui("選択: ($x,$y) / $kind / 値=$label", "Selected: ($x,$y) / $kind / value=$label")
                largeCellEditor?.status?.text = preEditStatus?.text
                largeCellEditor?.editorView?.setSelection(cellEditState.selectedCells, cellEditState.selection.isRectangle, cellEditState.selection.focus)
            }
        }
        overlay.onEditCellSelected = { x, y -> selectPreEditCell(x, y) }
        fun movePreEditCell(dx: Int, dy: Int) {
            val current = overlay.selectedEditCell() ?: return
            val dimension = 17 + 4 * (version.progress + 1)
            selectPreEditCell((current.x + dx).coerceIn(0, dimension - 1), (current.y + dy).coerceIn(0, dimension - 1))
        }
        validateCellEdits = { edits ->
            val conflict = searchSettings.formatConflict(version.progress + 1, edits)
            if (conflict != null) showFormatEditError(conflict)
            conflict == null
        }
        val cellCommands = PreprocessCellEditController(this, cellEditState,
            object : PreprocessCellEditController.Host {
                override fun observedMatrix(): QrMatrix? = sampleImageMatrix()?.second
                override fun hasLogicalGrid() = overlay.isLogicalGridAssigned()
                override fun regions(): QrCellRegions = cellRegions()
                override fun regionLabel(coord: Coord): String = cellRegionLabel(coord)
                override fun refreshSelection() {
                    val selection = cellEditState.selection
                    overlay.setCellSelection(selection.cells, selection.isRectangle, selection.focus)
                    largeCellEditor?.editorView?.setSelection(selection.cells, selection.isRectangle, selection.focus)
                    refreshSourceControls()
                }
                override fun refreshEditedCells(changed: Set<Coord>) {
                    refreshPreRecoveryMatrix()?.let { (geometry, matrix) ->
                        overlay.setCellEditing(geometry, matrix, cellEditState.selection.focus, sourceQuad = overlay.imageQuad())
                        largeCellEditor?.editorView?.setDocument(editor.working.bitmap, geometry, matrix, keepViewport = true)
                    }
                    refreshSelection()
                }
                override fun showStatus(text: String) {
                    preEditStatus?.text = text
                    largeCellEditor?.status?.text = preEditStatus?.text
                    updatePreEditCountStatus()
                }
                override fun recordChange(key: String, label: String, detail: String) =
                    noteDraftChange(key, label, detail)
            })
        fun isStamp(tool: EditorTool) = tool in setOf(EditorTool.STAMP_ERASURE_SMALL,
            EditorTool.STAMP_ERASURE_MEDIUM, EditorTool.STAMP_ERASURE_LARGE)
        overlay.onCellBrushApplied = { coords, value ->
            cellCommands.setValues(coords, value, asRectangle = isStamp(overlay.cellEditorTool))
        }
        overlay.onCellRangeSelected = { coords ->
            cellEditState.select(coords, asRectangle = true)
            overlay.setCellSelection(coords, asRectangle = true)
            largeCellEditor?.editorView?.setSelection(coords, asRectangle = true)
            preEditStatus?.text = ui("矩形選択 ${coords.size}セル。0/1/?で一括変更できます。", "Selected ${coords.size} cells. Use 0/1/? to change them together.")
            refreshSourceControls()
        }
        fun showSingleCellEditor() {
            cellEditState.clearSelection()
            refreshSourceControls()
            overlay.visibility = View.VISIBLE
            overlay.cellEditorTool = EditorTool.NAVIGATE
            refreshPreRecoveryMatrix()?.let { (geometry, matrix) ->
                overlay.setCellEditing(geometry, matrix, null, sourceQuad = overlay.imageQuad())
                overlay.setCellSelection(emptySet())
                preEditStatus?.text = getString(R.string.tap_cell)
            }
        }
        fun showBulkEditor(tool: EditorTool) {
            overlay.visibility = View.VISIBLE
            refreshPreRecoveryMatrix()?.let { (geometry, matrix) ->
                overlay.setCellEditing(geometry, matrix, null, sourceQuad = overlay.imageQuad())
            }
            overlay.cellEditorTool = tool
            preEditStatus?.text = ui("ブラシでなぞるか、矩形選択後に0/1/?を押して一括変更します。", "Paint with a brush, or select a rectangle and use 0/1/? to edit it.")
        }
        fun showDedicatedCellEditor() {
            val initial = refreshPreRecoveryMatrix() ?: return
            cellEditState.clearSelection()
            refreshSourceControls()
            overlay.setCellEditing(initial.first, initial.second, null, sourceQuad = overlay.imageQuad())
            overlay.setCellSelection(emptySet())
            val expanded = PreprocessLargeCellEditor(
                activity, editor.working.bitmap, initial.first, initial.second,
                version = { version.progress + 1 },
                cellEditState = cellEditState,
                cellCommands = cellCommands,
                cellRegionLabel = ::cellRegionLabel,
                currentMatrix = { refreshPreRecoveryMatrix()?.second },
                onSelectionChanged = {
                    overlay.setCellSelection(cellEditState.selectedCells, cellEditState.selection.isRectangle, cellEditState.selection.focus)
                    refreshSourceControls()
                },
                onDismiss = {
                    largeCellEditor = null
                    refreshPreRecoveryMatrix()?.let { (geometry, matrix) ->
                        overlay.setCellEditing(geometry, matrix, overlay.selectedEditCell(), sourceQuad = overlay.imageQuad())
                        overlay.setCellSelection(cellEditState.selectedCells, cellEditState.selection.isRectangle, cellEditState.selection.focus)
                    }
                    updatePreEditCountStatus()
                },
            )
            largeCellEditor = expanded
            expanded.sourceControl.onManualFocusChanged = ::setManualFocus
            setManualFocus(manualFocus)
            updatePreEditCountStatus()
            expanded.show()
        }
        val cellEditPage = PreRecoveryCellEditPage(
            this,
            buttonFactory = ::button,
            compactRow = { views -> compactRow(*views) },
            actions = CellEditPageActions(
                move = ::movePreEditCell,
                setValue = { value -> cellCommands.setValues(cellEditState.selectedCells, value) },
                setPriority = { cellCommands.setPriority(cellEditState.selectedCells) },
                changeSource = cellCommands::changeSource,
                undo = cellCommands::undo,
                redo = cellCommands::redo,
                selectMode = { tool ->
                    if (tool == EditorTool.NAVIGATE) showSingleCellEditor() else showBulkEditor(tool)
                },
                openLargeEditor = ::showDedicatedCellEditor,
            ),
        )
        preEditSourceControl = cellEditPage.sourceControl
        cellEditPage.sourceControl.onManualFocusChanged = ::setManualFocus
        preEditStatus = cellEditPage.status
        preEditCountStatus = cellEditPage.countStatus
        updatePreEditCountStatus()
        val cellPage = cellEditPage.view
        fun createDataPage() = PreRecoveryDataPage(
            this,
            inputProvider = {
                refreshPreRecoveryMatrix()?.second?.let { matrix ->
                    PreRecoveryDataInput(matrix, version.progress + 1)
                }
            },
            formatConstraintProvider = { searchSettings.formatConstraint },
            unavailableText = {
                if (previewCoordinator.samplingPending && !editor.samplingFailed) ui("セルを読み取り中…", "Reading cells…")
                else getString(R.string.data_extract_failed)
            },
        )
        val preRecoveryDataPage = createDataPage()
        var openDataPage: PreRecoveryDataPage? = null
        var openDataDialog: AlertDialog? = null
        refreshPreRecoveryDataPage = {
            preRecoveryDataPage.refresh()
            openDataPage?.refresh()
        }
        val hexPage = preRecoveryDataPage.view
        val formatControls = PreprocessFormatControls(activity, searchSettings,
            version = { version.progress + 1 },
            fixedEdits = { cellEditState.fixedEdits },
            onConflict = ::showFormatEditError,
            onRefreshLimits = searchControls::refreshFormatMismatchLimitControl,
            onChanged = { refreshClassificationMatrix(); refreshPreRecoveryDataPage() },
            noteDraftChange = { key, label, detail -> noteDraftChange(key, label, detail) },
        )
        val cornerControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(mirroredInput)
        }
        val clearVisible = button(ui("位置未測定の役割指定を解除", "Clear role without a center")) {
            editor.invalidateCorrections()
            overlay.visibleFinderRole = null
            if (overlay.finderPoints().isEmpty()) overlay.setPhysicalImageQuad(overlay.imageQuad())
            userGeometryEdited = true
            refreshLabels()
            noteDraftChange("corner-orientation", ui("役割指定を解除", "Cleared Finder role"), "")
        }
        refreshCornerControls = {
            clearVisible.visibility = if (overlay.visibleFinderRole != null) View.VISIBLE else View.GONE
        }
        refreshCornerControls()
        val outlinesFirst = CheckBox(this).apply {
            setText(R.string.finder_outlines_first)
            isChecked = true
        }
        fun estimateGrid() {
            val before = editor.captureSettings(controlSnapshot(), geometrySnapshot())
            val oldGeometry = editor.sample(controlSnapshot(), geometrySnapshot())?.geometry
            if (oldGeometry == null) {
                Toast.makeText(this, ui("セルの読み取り完了後に再実行してください。", "Try again after cell sampling finishes."), Toast.LENGTH_LONG).show()
                return
            }
            val preferOutlines = outlinesFirst.isChecked
            val generation = finderSearchGeneration.incrementAndGet()
            val beforeEdits = cellEditState.copyForEditing()
            val edits = beforeEdits.copyForEditing()
            // Automatic grid detection uses the displayed tones, like grid detection during import.
            val image = editor.working.displayedLuma
            // The editor may close or replace its image while the worker is running.
            val bitmap = editor.working.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            val progress = AlertDialog.Builder(this).setMessage(ui("格子を推定中…", "Estimating grid…"))
                .setNegativeButton(R.string.cancel, null)
                .setCancelable(false).show()
            // AlertDialog's default button callback is queued; invalidate synchronously before publication.
            progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                finderSearchGeneration.incrementAndGet()
                progress.dismiss()
            }
            executor.execute {
                val result = try { runCatching {
                    val stop = io.github.earthdiver.qrrepair.core.RecoveryCancellation {
                        finderSearchGeneration.get() != generation
                    }
                    stop.check()
                    detectGrid(image, bitmap, before, stop, preferOutlines)?.also { detected ->
                        check(edits.remapToGrid(oldGeometry, detected.geometry,
                            if (detected.settings.logicalGridAssigned) QrCellRegions(detected.settings.version).codewordCoordinates
                            else emptySet(), stop)) { "Could not map the edit history to the estimated grid" }
                        stop.check()
                    }
                } } finally { bitmap.recycle() }
                runOnUiThread apply@{
                    progress.dismiss()
                    if (finderSearchGeneration.get() != generation) return@apply
                    if (editor.captureSettings(controlSnapshot(), geometrySnapshot()) != before ||
                        !cellEditState.hasSameEditsAndHistory(beforeEdits)) {
                        Toast.makeText(this, ui("設定または編集が変更されたため、推定結果を適用しませんでした。",
                            "The estimated grid was not applied because settings or edits changed."), Toast.LENGTH_LONG).show()
                        return@apply
                    }
                    val detected = result.getOrNull()
                    if (result.isSuccess && detected == null) {
                        Toast.makeText(this, ui("格子を自動推定できませんでした。元の設定を保持しました。",
                            "Could not estimate the grid. The original settings were kept."), Toast.LENGTH_LONG).show()
                        return@apply
                    }
                    if (detected == null || searchSettings.formatConflict(detected.settings.version, edits.fixedEdits) != null) {
                        Toast.makeText(this, ui("格子の再推定を適用できませんでした。元の格子と手動編集を保持しました。",
                            "Could not apply the estimated grid. The original grid and manual edits were kept."), Toast.LENGTH_LONG).show()
                        return@apply
                    }
                    val next = detected.settings
                    val replacement = runCatching {
                        if (before.version != next.version && dialogState.perspectiveCorrectionQuad != null)
                            BitmapUtils.forSettings(source, imageSettings().copy(version = next.version)) else null
                    }.getOrElse {
                        Toast.makeText(this, ui("画像変換に失敗しました。元の設定を保持しました。",
                            "Image transformation failed. The original settings were kept."), Toast.LENGTH_LONG).show()
                        return@apply
                    }
                    applyingDetection = true
                    try {
                        editor.resetDetectedGrid()
                        dialogState.updateProvisionalThresholds(detected.thresholds)
                        dialogState.unknownColorClusters = next.unknownColorClusters
                        dialogState.initialGridEstimate = next.initialGridEstimate
                        useUnknownColors.isEnabled = next.unknownColorClusters.isNotEmpty()
                        committedVersion = next.version
                        version.progress = next.version - 1
                        overlay.setVersion(next.version)
                        if (next.logicalGridAssigned) overlay.setImageQuad(requireNotNull(next.manualQuad))
                        else overlay.setPhysicalImageQuad(requireNotNull(next.manualQuad))
                        overlay.setFinderPoints(next.manualFinders)
                        overlay.visibleFinderRole = null
                        overlay.setConfirmedFinderPolarity(next.confirmedFinderPolarity)
                        polarity.check(polarity.getChildAt(polarityModes.indexOf(next.polarity)).id)
                        cellEditState.replaceWith(edits)
                        overlay.clearCellEditing()
                        detected.lm?.let { calculation ->
                            editor.requestLm(controlSnapshot(), geometrySnapshot())?.let { request ->
                                editor.acceptLm(request, Result.success(calculation))
                            }
                        }
                        if (replacement != null) {
                            val toSource = BitmapUtils.imageTransform(source.bitmap, imageSettings().copy(version = before.version)).sourceToImage.inverse()
                            val toImage = BitmapUtils.imageTransform(source.bitmap, imageSettings()).sourceToImage
                            overlay.remapImage(replacement.bitmap, toSource, toImage)
                            editor.replaceWorking(replacement)
                        }
                        userGeometryEdited = true
                    } finally { applyingDetection = false }
                    updatePreEditCountStatus()
                    refreshLabels()
                    refreshPreRecoveryDataPage()
                    checkVersionErrorLimit()
                    noteDraftChange("grid-detection", getString(R.string.estimate_grid), "")
                    Toast.makeText(this, ui("格子と向きを推定しました。確認してください。",
                        "Estimated the grid and orientation. Please check them."), Toast.LENGTH_LONG).show()
                }
            }
        }
        val basicPage = PreRecoveryBasicSettingsPage(
            this,
            buttonFactory = ::button,
            compactRow = { views -> compactRow(*views) },
            versionButton = requireNotNull(versionControl).button,
            cornerControls = cornerControls,
            clearVisibleFinder = clearVisible,
            lmControls = lmControls,
            outlinesFirst = outlinesFirst,
            automaticThresholds = thresholds.automaticThresholds,
            blackLabel = thresholds.blackLabel,
            blackSeekBar = thresholds.black,
            enterBlackValue = thresholdInputs.enterBlackValue,
            whiteLabel = thresholds.whiteLabel,
            whiteSeekBar = thresholds.white,
            enterWhiteValue = thresholdInputs.enterWhiteValue,
            useUnknownColors = useUnknownColors,
            useUniformRegions = useUniformRegions,
            decideShiftSensitiveCells = decideShiftSensitiveCells,
            localContrastSampling = localContrastSampling,
            blurCorrection = blurCorrection,
            scrollContentFooter = formatControls.view,
            actions = BasicSettingsPageActions(
                estimateGrid = ::estimateGrid,
                openDetails = { navigatePreprocessPage(PreprocessPage.DETAILS) },
                openCellEditor = { navigatePreprocessPage(PreprocessPage.CELL_EDITOR) },
                nudgeCorner = { dx, dy, step ->
                    overlay.removeCallbacks(resumeCurve)
                    previewCoordinator.deferCurve()
                    overlay.nudgeSelectedCorner(dx * step, dy * step).also {
                        overlay.postDelayed(resumeCurve, CORNER_NUDGE_IDLE_MILLIS)
                    }
                },
                applyPerspectiveCorrection = applyPerspective@{
                    finderSearchGeneration.incrementAndGet()
                    // Rectification preserves image handedness; mirror interpretation stays in the grid.
                    val before = imageSettings()
                    val sourceQuad = runCatching {
                        BitmapUtils.sourceQuad(source.bitmap, before,
                            overlay.imageQuad().let { if (dialogState.mirroredInput) it.transposed() else it })
                            .also { quad -> replaceTransformedImage(before, before.copy(
                                perspectiveCorrectionQuad = quad, legacyImageRotationDegrees = null)) }
                    }.getOrElse {
                        Toast.makeText(this, ui("台形補正を適用できませんでした。四隅を確認してください。", "Could not rectify the image. Check the four corners."), Toast.LENGTH_LONG).show()
                        return@applyPerspective
                    }
                    dialogState.applyPerspectiveCorrection(sourceQuad)
                    userGeometryEdited = true
                    refreshLabels()
                    noteDraftChange("perspective", ui("台形補正を適用", "Applied perspective correction"), "${editor.working.bitmap.width}x${editor.working.bitmap.height}")
                    Toast.makeText(this, R.string.perspective_applied, Toast.LENGTH_LONG).show()
                },
                clearPerspectiveCorrection = {
                    if (dialogState.perspectiveCorrectionQuad != null) {
                        finderSearchGeneration.incrementAndGet()
                        val before = imageSettings()
                        replaceTransformedImage(before, before.copy(perspectiveCorrectionQuad = null, legacyImageRotationDegrees = null))
                        dialogState.clearPerspectiveCorrection()
                        userGeometryEdited = true
                        refreshLabels()
                        noteDraftChange("perspective", ui("射影補正を解除", "Removed perspective correction"), "")
                    }
                },
                beginFinderPlacement = { role ->
                    overlay.clearCornerSelection()
                    overlay.finderPlacementRole = role
                },
                beginFinderRemoval = {
                    overlay.beginFinderRemoval()
                },
            ),
        ).view
        val pages = mapOf(
            PreprocessPage.BASIC to basicPage,
            PreprocessPage.DETAILS to detailsPage,
            PreprocessPage.CELL_EDITOR to cellPage,
            PreprocessPage.DATA to hexPage,
        )
        val pageHost = PreprocessPageHost(
            this,
            pages,
            buttonFactory = ::button,
            basicActions = buildList {
                if (modernStyle) {
                    add(PreprocessPageHost.BasicAction(getString(R.string.home_navigation), home = true) { cancelPreprocess() })
                    add(PreprocessPageHost.BasicAction(ui("保存", "Save")) { savePreprocess() })
                    add(PreprocessPageHost.BasicAction(getString(R.string.repair_short)) { submitPreprocess() })
                } else {
                    add(PreprocessPageHost.BasicAction(getString(R.string.cancel)) { cancelPreprocess() })
                    add(PreprocessPageHost.BasicAction(ui("保存", "Save")) { savePreprocess() })
                    add(PreprocessPageHost.BasicAction(ui("設定を保存して修復", "Save & repair"), weight = 2f) { submitPreprocess() })
                }
            },
            onDataRequested = {
                val data = createDataPage()
                data.refresh()
                openDataPage = data
                openDataDialog = showDataDialog(activity, data.view).apply {
                    setOnDismissListener {
                        if (openDataPage === data) {
                            openDataPage = null
                            openDataDialog = null
                        }
                    }
                }
            },
            onPageShown = { page ->
                cellEditorPageVisible = page == PreprocessPage.CELL_EDITOR
                refreshClassificationMatrix()
                overlay.showCornerRoles = page == PreprocessPage.BASIC
                refreshCornerControls()
                overlay.clearCornerSelection()
                overlay.highlightManualOnly = manualFocus && page == PreprocessPage.CELL_EDITOR
                if (page == PreprocessPage.CELL_EDITOR) {
                    showSingleCellEditor()
                } else {
                    refreshPreRecoveryMatrix()?.let { (geometry, matrix) -> overlay.setCellEditPreview(geometry, matrix, sourceQuad = overlay.imageQuad()) }
                    overlay.visibility = View.VISIBLE
                }
                workflowNavigation?.update(if (page == PreprocessPage.CELL_EDITOR) 1 else 0, canShowResult = host.canShowResult())
                updatePageLayout(page)
                if (page == PreprocessPage.DATA) preRecoveryDataPage.refresh()
            },
        )
        navigatePreprocessPage = pageHost::navigateTo
        if (modernStyle) {
            workflowNavigation = ModernWorkflowNavigation(this,
                { pageHost.navigateTo(PreprocessPage.BASIC) },
                { pageHost.navigateTo(PreprocessPage.CELL_EDITOR) },
                {
                    if (host.canShowResult()) {
                        Toast.makeText(activity, R.string.previous_result_notice, Toast.LENGTH_LONG).show()
                        showResultPage()
                    }
                })
            workflowNavigation.view.contentDescription = getString(R.string.workflow_help)
        }
        val scaffold = PreprocessDialogScaffold(this, overlay, pageHost.view, workflowNavigation?.view)
        updatePageLayout = { page -> scaffold.showPage(page) }
        classificationLegend = scaffold.classificationLegend
        val root = scaffold.view
        val dialog = object : AlertDialog(this) {
            // Both system Back (including gesture navigation) and outside touches call cancel.
            // Explicit dismissals are reserved for confirmed exits and lifecycle cleanup.
            override fun cancel() = cancelPreprocess()
            override fun dismiss() {
                finderSearchGeneration.incrementAndGet()
                super.dismiss()
            }
        }.apply {
            if (!modernStyle) setView(root)
        }
        lateinit var captureEditorDraft: () -> PreprocessEditorDraft
        val session = PreprocessEditorSession(
            open = { page -> dialog.show(); pageHost.navigateTo(page) },
            close = { dialog.dismiss() },
            captureDraft = { captureEditorDraft() },
        )
        showResultPage = {
            dialog.hide()
            host.showResult()
        }
        dialog.setOnDismissListener {
            host.editorClosed(session)
            finderSearchGeneration.incrementAndGet()
            overlay.removeCallbacks(refreshDraggedGrid)
            openDataDialog?.dismiss()
            previewCoordinator.release()
        }
        cancelPreprocess = { dialog.dismiss() }
        dialog.setOnShowListener {
            // AlertDialog's wrap-content custom panel otherwise shrinks on shorter pages,
            // pulling the footer upward instead of giving the page the available space.
            if (modernStyle) dialog.window?.apply {
                root.setPadding(dp(16), dp(8), dp(16), dp(8))
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(PrecisionStyle.BACKGROUND))
                setContentView(root)
                clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            }
            fun capturePreprocessSettings(): PreprocessSettings =
                editor.captureSettings(controlSnapshot(), geometrySnapshot())
            captureEditorDraft = {
                editor.captureDraft(capturePreprocessSettings(), pageHost.currentPage())
            }
            host.editorOpened(session)
            fun leaveEditor() {
                // Dismiss listeners can be queued. A quick reopen must create a fresh editor.
                host.editorClosed(session)
                dialog.dismiss()
                if (modernStyle) host.showHome()
            }
            cancelPreprocess = cancel@{
                overlay.clearCornerSelection()
                val hasUnsavedChanges = editor.hasUnsavedChanges(capturePreprocessSettings())
                if (!hasUnsavedChanges) {
                    leaveEditor()
                    return@cancel
                }
                AlertDialog.Builder(activity)
                    .setTitle(ui("未保存の変更があります", "Unsaved changes"))
                    .setMessage(ui("変更を保存せずに修復前設定を閉じますか？", "Close the pre-repair settings without saving changes?"))
                    .setPositiveButton(ui("保存せず閉じる", "Close without saving")) { _, _ -> leaveEditor() }
                    .setNegativeButton(R.string.back, null)
                    .show()
            }
            noteDraftChange = { key, label, detail ->
                editor.noteChange(key, label, detail, capturePreprocessSettings())
            }
            overlay.onGeometryEditFinished = {
                previewCoordinator.geometryEditFinished()
                refreshCornerControls()
                overlay.removeCallbacks(refreshDraggedGrid)
                refreshClassificationMatrix()
                noteDraftChange("quad", ui("四隅を調整", "Adjusted corners"), ui("ドラッグまたは矢印で調整", "Adjusted by drag or arrow keys"))
            }
            fun persistPreprocessDraft(): Boolean {
                if (!editor.samplingReady(controlSnapshot(), geometrySnapshot())) {
                    refreshClassificationMatrix()
                    Toast.makeText(activity, if (editor.samplingFailed)
                        ui("格子の読み取りを再試行してください。", "Retry grid sampling.")
                    else ui("セルの読み取り完了後にもう一度操作してください。", "Wait for cell sampling to finish, then try again."), Toast.LENGTH_SHORT).show()
                    return false
                }
                if (!editor.correctionReady(controlSnapshot(), geometrySnapshot())) {
                    previewCoordinator.resumeCurve()
                    refreshClassificationMatrix()
                    Toast.makeText(activity, ui("曲面補正の計算完了後にもう一度操作してください。", "Wait for distortion correction to finish, then try again."), Toast.LENGTH_SHORT).show()
                    return false
                }
                if (!searchControls.requestValidDataEccLimit()) return false
                val captured = capturePreprocessSettings()
                searchSettings.formatConflict(captured.version, captured.fixedPreRecoveryEdits)?.let { showFormatEditError(it); return false }
                host.save(editor.commit(captured))
                workflowNavigation?.update(if (pageHost.currentPage() == PreprocessPage.CELL_EDITOR) 1 else 0,
                    canShowResult = host.canShowResult())
                return true
            }
            savePreprocess = save@{
                if (!persistPreprocessDraft()) return@save
                host.showSavedStatus()
                Toast.makeText(activity, ui("修復設定を保存しました。", "Repair settings saved."), Toast.LENGTH_SHORT).show()
            }
            submitPreprocess = submit@{
                if (!persistPreprocessDraft()) return@submit
                dialog.dismiss(); host.startRecovery()
            }
        }
        dialog.show()
        fitDialogToViewport(activity, dialog,
            heightFraction = if (modernStyle) 1f else .98f,
            widthFraction = if (modernStyle) 1f else .98f)
        pageHost.navigateTo(initialPage)
    }

    private val dialogViews by lazy { DialogViewFactory(activity) }

    private fun button(label: String, onClick: () -> Unit): Button = dialogViews.button(label, onClick)

    private fun compactRow(vararg children: View): LinearLayout = dialogViews.compactRow(*children)

    private fun scrollRow(vararg children: View): HorizontalScrollView = dialogViews.scrollRow(*children)

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun ui(japanese: String, english: String): String =
        localizedText(japanese, english)

    private fun showFormatEditError(conflict: FormatEditConflict) {
        AlertDialog.Builder(activity)
            .setTitle(ui("形式情報の指定エラー", "Format selection error"))
            .setMessage(conflict.message(true))
            .setPositiveButton(R.string.close, null)
            .show()
    }
}
