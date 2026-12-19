package io.github.earthdiver.qrrepair.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import io.github.earthdiver.qrrepair.core.FinderRole
import io.github.earthdiver.qrrepair.localizedText
import io.github.earthdiver.qrrepair.core.FinderCandidate
import io.github.earthdiver.qrrepair.core.GeometryModel
import io.github.earthdiver.qrrepair.core.GridGeometry
import io.github.earthdiver.qrrepair.core.ImageQuad
import io.github.earthdiver.qrrepair.core.Homography
import io.github.earthdiver.qrrepair.core.ModuleValue
import io.github.earthdiver.qrrepair.core.ModuleSource
import io.github.earthdiver.qrrepair.core.QrMatrix
import io.github.earthdiver.qrrepair.core.Coord
import io.github.earthdiver.qrrepair.core.PointD
import io.github.earthdiver.qrrepair.core.alignQuadCornerToFinder
import io.github.earthdiver.qrrepair.core.alignQuadToFinders
import io.github.earthdiver.qrrepair.core.assignedFromFinder
import io.github.earthdiver.qrrepair.core.finderCenters
import io.github.earthdiver.qrrepair.core.provisionalFinderRole
import io.github.earthdiver.qrrepair.core.reliabilityScore
import kotlin.math.hypot
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class PreprocessOverlayView(context: Context) : View(context) {
    private var bitmap: Bitmap? = null
    private var version = 1
    /** A periodicity estimate is sufficient for threshold preview, even before QR corner roles are confirmed. */
    var gridPreviewAvailable = false
        private set
    /** The user moved a corner, so the corners describe the symbol even without an estimated grid. */
    private var cornersEdited = false
    private var logicalGridAssigned = false
    private var mirroredInput = false
    private val corners = MutableList(4) { PointD(0.0, 0.0) }
    /** Corners placed by the user, as opposed to estimated or Finder-aligned ones. */
    private val manualCorners = mutableSetOf<Int>()
    private val finders = linkedMapOf<FinderRole, PointD>()
    private val autoDetectedFinders = mutableSetOf<FinderRole>()
    private val confirmedFinderRoles = mutableSetOf<FinderRole>()
    private val confirmedFinderEvidence = linkedMapOf<FinderRole, FinderCandidate>()
    private data class ImageObservations(val quad: ImageQuad, val finders: Map<FinderRole, PointD>,
        val evidence: Map<FinderRole, FinderCandidate>)
    private var imageRemapSource: Pair<ImageObservations, Homography>? = null
    private var lastRemappedObservations: ImageObservations? = null
    private fun imageObservations() = ImageObservations(imageQuad(), finders.toMap(), confirmedFinderEvidence.toMap())
    private var confirmedPolarityHint = io.github.earthdiver.qrrepair.core.FinderPolarity.UNKNOWN
    private var finderRemovalEnabled = false
    private var dragCorner: Int? = null
    private var selectedCorner: Int? = null
    private var dragPoint: PointD? = null
    private var dragStartTouch: PointD? = null
    private var dragStartCorner: PointD? = null
    private var cornerDragStarted = false
    var finderPlacementRole: FinderRole? = null
        set(value) {
            field = value
            if (value != null) finderRemovalEnabled = false
            invalidate()
        }
    /**
     * Receives a Finder tap before anything is committed, with the assigned grid at that time (null
     * when no logical grid is assigned yet) or else the displayed grid without orientation (null when
     * none is shown). The receiver commits the result with [placeFinder]; a cancelled placement leaves
     * the grid and Finders unchanged.
     */
    var onFinderHintPlaced: ((role: FinderRole, hint: PointD, grid: ImageQuad?, physicalGrid: ImageQuad?) -> Unit)? = null
    var onFinderPlacementRejected: ((FinderRole) -> Unit)? = null
    var onLogicalGridAssigned: ((quarterTurns: Int) -> Unit)? = null
    var onFinderRemoved: ((FinderRole) -> Unit)? = null
    var onFinderGeometryEdited: (() -> Unit)? = null
    var onGeometryEdited: (() -> Unit)? = null
    var onGeometryEditFinished: (() -> Unit)? = null
    var onEditCellSelected: ((Int, Int) -> Unit)? = null
    var onCellBrushApplied: ((Set<Coord>, ModuleValue) -> Unit)? = null
    var onCellRangeSelected: ((Set<Coord>) -> Unit)? = null
    var onClassificationSummaryChanged: ((String) -> Unit)? = null
    private var editGeometry: GridGeometry? = null
    private var sampledQuad: ImageQuad? = null
    private val mappedOutlines = MappedGridOutline()
    private var editMatrix: QrMatrix? = null
    private var editCell: Coord? = null
    var cellEditorTool: EditorTool = EditorTool.NAVIGATE
    private val cellGesture = CellEditGesture(
        requireCellOnDown = true,
        keepStampPreviewOutsideGrid = true,
        includeReleaseInRange = false,
    )
    private var editSelection: Set<Coord> = emptySet()
    private var editSelectionIsRectangle = false
    private var cellEditInteractive = false
    private var lastClassificationSummary = ""

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val imageDestination = RectF()
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2f); color = Color.CYAN }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(.7f); color = 0x6600FFFF }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.MAGENTA }
    private val finderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = Color.YELLOW }
    private val autoFinderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(4f); color = 0xFFFF8C00.toInt() }
    private val structurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2f); color = 0xAA00FF66.toInt() }
    private val provisionalStructurePaint = Paint(structurePaint).apply {
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(4f)), 0f)
    }
    private val expectedDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x4439FF88 }
    private val expectedLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x22FFFFFF }
    private val expectedOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(.7f); color = 0x887CFFB2.toInt() }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = Color.YELLOW }
    private val editRangeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x3300E5FF }
    private val editRangeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = 0xFF00E5FF.toInt() }
    private val manualCellMarker = ManualCellMarker()
    private val magnifierPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val magnifierBackgroundPaint = Paint().apply { color = 0xDD000000.toInt() }
    private val magnifierBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = Color.WHITE }
    private val classificationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val classificationTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val classificationTextOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.BLACK
    }

    fun setBitmap(value: Bitmap) {
        sampledQuad = null
        bitmap = value
        manualCorners.clear()
        corners[0] = PointD(value.width * .08, value.height * .08)
        corners[1] = PointD(value.width * .92, value.height * .08)
        corners[2] = PointD(value.width * .92, value.height * .92)
        corners[3] = PointD(value.width * .08, value.height * .92)
        if (mirroredInput) {
            val right = corners[1]; corners[1] = corners[3]; corners[3] = right
        }
        gridPreviewAvailable = false
        logicalGridAssigned = false
        cornersEdited = false
        invalidate()
    }

    /** Moves image observations without changing logical roles, edit coordinates, or polarity. */
    fun remapImage(value: Bitmap, toSource: Homography, fromSource: Homography) {
        val observations = imageObservations()
        if (observations != lastRemappedObservations) imageRemapSource = observations to toSource
        val (anchor, anchorToSource) = requireNotNull(imageRemapSource)
        fun mapped(point: PointD) = fromSource.map(anchorToSource.map(point))
        val nextCorners = anchor.quad.asList().map(::mapped)
        val nextFinders = anchor.finders.mapValues { mapped(it.value) }
        val nextEvidence = anchor.evidence.mapValues { (_, evidence) ->
            val old = PointD(evidence.centerX, evidence.centerY)
            val center = mapped(old)
            val axis = mapped(old + PointD(kotlin.math.cos(evidence.angleRad), kotlin.math.sin(evidence.angleRad)) * evidence.moduleSize) - center
            evidence.copy(centerX = center.x, centerY = center.y,
                moduleSize = hypot(axis.x, axis.y), angleRad = kotlin.math.atan2(axis.y, axis.x))
        }
        sampledQuad = null
        bitmap = value
        corners.indices.forEach { corners[it] = nextCorners[it] }
        finders.clear(); finders.putAll(nextFinders)
        confirmedFinderEvidence.clear(); confirmedFinderEvidence.putAll(nextEvidence)
        lastRemappedObservations = imageObservations()
        clearCornerSelection()
        invalidate()
    }

    /** Repositions observations when rectification changes only its margin and uniform scale. */
    fun remapRectifiedImage(value: Bitmap, before: ImageQuad, after: ImageQuad) {
        val scale = after.topLeft.distanceTo(after.topRight) / before.topLeft.distanceTo(before.topRight)
        require(scale.isFinite() && scale > 0.0)
        fun mapped(point: PointD) = after.topLeft + (point - before.topLeft) * scale
        sampledQuad = null
        bitmap = value
        corners.indices.forEach { corners[it] = mapped(corners[it]) }
        finders.entries.forEach { it.setValue(mapped(it.value)) }
        confirmedFinderEvidence.entries.forEach { entry ->
            val evidence = entry.value
            val center = mapped(PointD(evidence.centerX, evidence.centerY))
            entry.setValue(evidence.copy(centerX = center.x, centerY = center.y,
                moduleSize = evidence.moduleSize * scale))
        }
        clearCornerSelection()
        invalidate()
    }

    /** Changes logical handedness while retaining image positions and Finder evidence. */
    fun setMirroredInput(value: Boolean) {
        if (mirroredInput == value) return
        mirroredInput = value
        visibleFinderRole = visibleFinderRole?.transposed()
        val right = corners[1]; corners[1] = corners[3]; corners[3] = right
        setManualCorners(manualCorners.map { (4 - it) % 4 })
        val points = finders.mapKeys { it.key.transposed() }
        finders.clear(); finders.putAll(points)
        val evidence = confirmedFinderEvidence.mapKeys { it.key.transposed() }
        confirmedFinderEvidence.clear(); confirmedFinderEvidence.putAll(evidence)
        val confirmed = confirmedFinderRoles.map { it.transposed() }
        confirmedFinderRoles.clear(); confirmedFinderRoles.addAll(confirmed)
        val automatic = autoDetectedFinders.map { it.transposed() }
        autoDetectedFinders.clear(); autoDetectedFinders.addAll(automatic)
        finderPlacementRole = null
        finderRemovalEnabled = false
        clearCornerSelection()
        editCell = editCell?.let { Coord(it.y, it.x) }
        editSelection = editSelection.mapTo(linkedSetOf()) { Coord(it.y, it.x) }
        cellGesture.transposeRange()
        invalidate()
    }

    fun setVersion(value: Int) { version = value.coerceIn(1, 40); invalidate() }
    fun manualCorners(): Set<Int> = manualCorners.toSet()
    fun setManualCorners(value: Collection<Int>) {
        val indices = value.toSet()
        manualCorners.clear(); manualCorners += indices
    }
    /** Replaces the grid; a corner moved by anything but the user no longer counts as placed by hand. */
    private fun replaceCorners(value: ImageQuad) = value.asList().forEachIndexed { index, point ->
        if (corners[index] != point) manualCorners -= index
        corners[index] = point
    }
    fun setImageQuad(value: ImageQuad) { replaceCorners(value); gridPreviewAvailable = true; logicalGridAssigned = true; invalidate() }
    fun setPhysicalImageQuad(value: ImageQuad) { replaceCorners(value); gridPreviewAvailable = true; logicalGridAssigned = false; invalidate() }
    fun isLogicalGridAssigned(): Boolean = logicalGridAssigned
    private fun assignLogicalGrid(point: PointD, role: FinderRole) {
        if (logicalGridAssigned) return
        val physical = imageQuad().asList()
        val assigned = imageQuad().assignedFromFinder(point, role, version).asList()
        val quarterTurns = physical.indices.minBy { physical[it].distanceTo(assigned[0]) }
        assigned.forEachIndexed { index, corner -> corners[index] = corner }
        setManualCorners(manualCorners.map { (it - quarterTurns + 4) % 4 })
        gridPreviewAvailable = true
        logicalGridAssigned = true
        onLogicalGridAssigned?.invoke(quarterTurns)
    }
    fun setFinderPoints(value: Map<FinderRole, PointD>) {
        if (value.isNotEmpty()) {
            gridPreviewAvailable = true
            logicalGridAssigned = true
        }
        finders.clear(); finders.putAll(value); autoDetectedFinders.clear()
        confirmedFinderRoles.clear(); confirmedFinderRoles += value.keys
        confirmedFinderEvidence.clear(); invalidate()
    }
    fun setConfirmedFinderPolarity(value: io.github.earthdiver.qrrepair.core.FinderPolarity) {
        confirmedPolarityHint = value
    }
    fun setAutoDetectedFinderPoints(value: Map<FinderRole, PointD>) {
        for ((role, point) in value) if (role !in finders) finders[role] = point
        autoDetectedFinders += value.keys
        invalidate()
    }
    fun beginFinderRemoval(): Boolean {
        finderPlacementRole = null
        finderRemovalEnabled = confirmedFinderRoles.isNotEmpty()
        invalidate()
        return finderRemovalEnabled
    }
    fun cancelFinderRemoval() { finderRemovalEnabled = false; invalidate() }

    data class ProvisionalFinderAdjustment(val role: FinderRole) {
        val label: String get() = when (role) {
            FinderRole.TOP_LEFT -> localizedText("左上", "Top left")
            FinderRole.TOP_RIGHT -> localizedText("右上", "Top right")
            FinderRole.BOTTOM_LEFT -> localizedText("左下", "Bottom left")
        }
    }

    /** Uses only direct finder evidence; it deliberately moves one corner and leaves the rest alone. */
    fun applyProvisionalFinder(candidate: FinderCandidate): ProvisionalFinderAdjustment? {
        val source = bitmap ?: return null
        val physicalRole = provisionalFinderRole(candidate, source.width, source.height) ?: return null
        val role = if (mirroredInput) physicalRole.transposed() else physicalRole
        val point = PointD(candidate.centerX, candidate.centerY)
        val aligned = runCatching { alignQuadCornerToFinder(imageQuad(), version, role, point) }.getOrNull() ?: return null
        replaceCorners(aligned)
        finders[role] = point
        autoDetectedFinders += role
        selectedCorner = when (role) {
            FinderRole.TOP_LEFT -> 0
            FinderRole.TOP_RIGHT -> 1
            FinderRole.BOTTOM_LEFT -> 3
        }
        dragPoint = corners[selectedCorner!!]
        invalidate()
        return ProvisionalFinderAdjustment(role)
    }
    fun setFinderPoint(role: FinderRole, point: PointD, alignUnassigned: Boolean = false): Boolean {
        // Once orientation is known, the assigned position must also constrain the sampled grid.
        val aligned = if (logicalGridAssigned || alignUnassigned) {
            runCatching {
                val oriented = if (logicalGridAssigned) imageQuad() else imageQuad().assignedFromFinder(point, role, version)
                alignQuadToFinders(oriented, version, finderPoints() + (role to point))
            }
                .getOrNull() ?: return false
        } else null
        assignLogicalGrid(point, role)
        aligned?.let(::replaceCorners)
        if (visibleFinderRole == role) visibleFinderRole = null
        confirmedFinderEvidence.remove(role)
        finders[role] = point; autoDetectedFinders.remove(role); confirmedFinderRoles += role; invalidate()
        return true
    }
    fun setVerifiedFinder(role: FinderRole, candidate: FinderCandidate): Boolean {
        if (!setFinderPoint(role, PointD(candidate.centerX, candidate.centerY), alignUnassigned = true)) return false
        confirmedFinderEvidence[role] = candidate
        return true
    }
    /**
     * Commits a tapped Finder: the refined [candidate] when given, otherwise [point] as the user's hint.
     * Reports a placement that would fold the grid as rejected.
     */
    fun placeFinder(role: FinderRole, point: PointD, candidate: FinderCandidate? = null): Boolean {
        val placed = if (candidate != null) setVerifiedFinder(role, candidate) else setFinderPoint(role, point)
        if (!placed) {
            onFinderPlacementRejected?.invoke(role)
            return false
        }
        invalidate()
        onFinderGeometryEdited?.invoke()
        onGeometryEditFinished?.invoke()
        return true
    }
    enum class RoleAssignment { ASSIGNED, KEPT_CONFIRMED, ORIENTED_BY_CONFIRMED, NO_GRID, TOO_FAR }

    /**
     * Assigns [role] for a tap where no Finder was detected. The grid is not moved and no Finder
     * constraint is added: without an estimated or adjusted grid the tap is refused, and otherwise it
     * only names the grid corner whose Finder position is nearest to [point].
     */
    fun assignFinderRole(role: FinderRole, point: PointD): RoleAssignment {
        if (role in confirmedFinderRoles) return RoleAssignment.KEPT_CONFIRMED
        if (confirmedFinderRoles.isNotEmpty()) return RoleAssignment.ORIENTED_BY_CONFIRMED
        if (!logicalGridAssigned) {
            if (!gridPreviewAvailable && !cornersEdited) return RoleAssignment.NO_GRID
            val spots = runCatching { imageQuad().finderCenters(version) }.getOrNull() ?: return RoleAssignment.NO_GRID
            val nearest = spots.indices.minBy { spots[it].distanceTo(point) }
            if (spots[nearest].distanceTo(point) > finderTapTolerance()) return RoleAssignment.TOO_FAR
            assignLogicalGrid(spots[nearest], role)
        }
        visibleFinderRole = role
        invalidate()
        onFinderGeometryEdited?.invoke()
        onGeometryEditFinished?.invoke()
        return RoleAssignment.ASSIGNED
    }
    var visibleFinderRole: FinderRole? = null
    var showCornerRoles = false
        set(value) { field = value; invalidate() }

    fun imageQuad(): ImageQuad = ImageQuad(corners[0], corners[1], corners[2], corners[3])
    /** How far from a grid's Finder position a tap may land: four modules, or a fingertip on small grids. */
    private fun finderTapTolerance(): Double {
        val q = imageQuad()
        val modulePitch = ((q.topLeft.distanceTo(q.topRight) + q.topLeft.distanceTo(q.bottomLeft)) /
            (2.0 * (16 + 4 * version))).coerceAtLeast(.25)
        val source = bitmap ?: return modulePitch * 4.0
        val scale = min(width.toDouble() / source.width, height.toDouble() / source.height)
        return if (scale > 0) max(modulePitch * 4.0, dp(36f) / scale) else modulePitch * 4.0
    }
    internal fun expectedFinderCenter(role: FinderRole): PointD {
        val index = when (role) {
            FinderRole.TOP_LEFT -> 0
            FinderRole.TOP_RIGHT -> 1
            FinderRole.BOTTOM_LEFT -> 3
        }
        return imageQuad().finderCenters(version)[index]
    }
    /** Assigned Finders are constraints for recovery; each can be released in the Finder UI. */
    fun finderPoints(): Map<FinderRole, PointD> = confirmedFinderPoints(finders, confirmedFinderRoles)
    fun confirmedFinderPolarity(): io.github.earthdiver.qrrepair.core.FinderPolarity {
        val polarities = confirmedFinderRoles.mapNotNull { role -> confirmedFinderEvidence[role]?.polarity }
            .filter { it != io.github.earthdiver.qrrepair.core.FinderPolarity.UNKNOWN }
            .distinct()
        return polarities.singleOrNull()
            ?: confirmedPolarityHint.takeIf { confirmedFinderRoles.isNotEmpty() }
            ?: io.github.earthdiver.qrrepair.core.FinderPolarity.UNKNOWN
    }
    fun clearFinders() {
        visibleFinderRole = null
        finders.clear(); autoDetectedFinders.clear(); confirmedFinderRoles.clear()
        confirmedFinderEvidence.clear(); confirmedPolarityHint = io.github.earthdiver.qrrepair.core.FinderPolarity.UNKNOWN
        finderRemovalEnabled = false; invalidate()
    }
    fun removeConfirmedFinder(role: FinderRole): Boolean {
        if (role !in confirmedFinderRoles) return false
        confirmedFinderEvidence.remove(role)
        confirmedFinderRoles.remove(role)
        autoDetectedFinders.remove(role)
        finders.remove(role)
        if (confirmedFinderRoles.isEmpty()) {
            confirmedPolarityHint = io.github.earthdiver.qrrepair.core.FinderPolarity.UNKNOWN
            // Keep the current corners as a provisional physical grid. This permits a new
            // Finder role to rotate the logical grid again without losing manual cell edits.
            logicalGridAssigned = visibleFinderRole != null
        }
        finderRemovalEnabled = false
        invalidate()
        return true
    }
    var highlightManualOnly: Boolean = false
        set(value) { field = value; invalidate() }

    fun setCellEditing(geometry: GridGeometry, matrix: QrMatrix, selected: Coord? = editCell, sourceQuad: ImageQuad? = null) {
        sampledQuad = sourceQuad ?: if (geometry.warp != null) imageQuad() else geometry.imageQuad ?: imageQuad()
        editGeometry = geometry; editMatrix = matrix
        cellEditInteractive = true
        editCell = selected?.takeIf { it.x in 0 until matrix.dimension && it.y in 0 until matrix.dimension }
        invalidate()
    }
    fun setCellEditPreview(geometry: GridGeometry, matrix: QrMatrix, sourceQuad: ImageQuad? = null) {
        sampledQuad = sourceQuad ?: if (geometry.warp != null) imageQuad() else geometry.imageQuad ?: imageQuad()
        editGeometry = geometry; editMatrix = matrix; editCell = null
        editSelection = emptySet(); editSelectionIsRectangle = false; cellEditInteractive = false
        invalidate()
    }
    fun clearCellEditing() {
        sampledQuad = null
        editGeometry = null; editMatrix = null; editCell = null
        cellGesture.clearPreview()
        editSelection = emptySet(); editSelectionIsRectangle = false
        cellEditorTool = EditorTool.NAVIGATE
        invalidate()
    }
    fun selectedEditCell(): Coord? = editCell
    fun selectEditCell(coord: Coord) {
        val matrix = editMatrix ?: return
        editCell = Coord(coord.x.coerceIn(0, matrix.dimension - 1), coord.y.coerceIn(0, matrix.dimension - 1))
        editSelection = setOf(editCell!!)
        editSelectionIsRectangle = false
        invalidate()
    }
    fun setCellSelection(coords: Collection<Coord>, asRectangle: Boolean = false, focus: Coord? = coords.firstOrNull()) {
        val matrix = editMatrix ?: return
        editSelection = coords.filter { it.x in 0 until matrix.dimension && it.y in 0 until matrix.dimension }.toSet()
        editSelectionIsRectangle = asRectangle && editSelection.isNotEmpty()
        editCell = focus?.takeIf { it in editSelection } ?: editSelection.firstOrNull()
        invalidate()
    }
    fun clearCornerSelection() {
        selectedCorner = null; dragCorner = null; dragPoint = null
        dragStartTouch = null; dragStartCorner = null; cornerDragStarted = false
        invalidate()
    }

    private fun drawEditRange(
        canvas: Canvas,
        geometry: GridGeometry,
        cells: Set<Coord>,
        screenPoint: (PointD) -> PointD,
    ) {
        if (cells.isEmpty()) return
        val minX = cells.minOf { it.x }
        val maxX = cells.maxOf { it.x }
        val minY = cells.minOf { it.y }
        val maxY = cells.maxOf { it.y }
        val path = mappedPath(geometry, listOf(
            PointD(minX - .5, minY - .5), PointD(maxX + .5, minY - .5),
            PointD(maxX + .5, maxY + .5), PointD(minX - .5, maxY + .5),
        ), screenPoint, closed = true)
        canvas.drawPath(path, editRangeFillPaint)
        canvas.drawPath(path, editRangeBorderPaint)
    }

    /** Moves the last selected corner in image-axis increments of a quarter module. */
    fun nudgeSelectedCorner(moduleDx: Double, moduleDy: Double): Boolean {
        val source = bitmap ?: return false
        val index = selectedCorner ?: return false
        val dimension = 17 + 4 * version
        val horizontal = (corners[0].distanceTo(corners[1]) + corners[3].distanceTo(corners[2])) / 2.0
        val vertical = (corners[0].distanceTo(corners[3]) + corners[1].distanceTo(corners[2])) / 2.0
        val pitch = ((horizontal + vertical) / (2.0 * (dimension - 1))).coerceAtLeast(.25)
        val p = corners[index]
        corners[index] = PointD(
            (p.x + moduleDx * pitch).coerceIn(0.0, source.width.toDouble()),
            (p.y + moduleDy * pitch).coerceIn(0.0, source.height.toDouble()),
        )
        cornersEdited = true
        manualCorners += index
        dragPoint = corners[index]
        onGeometryEdited?.invoke()
        onGeometryEditFinished?.invoke()
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val source = bitmap ?: return
        val scale = min(width.toDouble() / source.width, height.toDouble() / source.height)
        val ox = (width - source.width * scale) / 2.0
        val oy = (height - source.height * scale) / 2.0
        imageDestination.set(ox.toFloat(), oy.toFloat(), (ox + source.width * scale).toFloat(), (oy + source.height * scale).toFloat())
        canvas.drawBitmap(source, null, imageDestination, imagePaint)
        fun v(p: PointD) = PointD(ox + p.x * scale, oy + p.y * scale)
        val vc = corners.map(::v)
        // Classification and edit overlays are tied to the last sampled geometry. Besides being
        // stale during a drag, redrawing every module here is O(dimension²). Keep the lightweight
        // boundary/grid responsive and restore sampled overlays after ACTION_UP refreshes them.
        val renderSampledCells = dragCorner == null
        if (gridPreviewAvailable && renderSampledCells) drawClassificationPreview(canvas, scale, ox, oy)
        val dimension = 17 + 4 * version
        previewGeometry()?.let { geometry ->
            canvas.drawPath(mappedPath(geometry, listOf(
                PointD(-.5, -.5), PointD(dimension - .5, -.5),
                PointD(dimension - .5, dimension - .5), PointD(-.5, dimension - .5),
            ), ::v, closed = true), linePaint)
            if (gridPreviewAvailable) {
                val gridStep = when { dimension <= 33 -> 1; dimension <= 65 -> 2; else -> 4 }
                val gridLines = ((0..dimension step gridStep) + dimension).distinct()
                for (i in gridLines) {
                    val t = i - .5
                    drawMappedLine(canvas, geometry, PointD(t, -.5), PointD(t, dimension - .5), ::v, gridPaint)
                    drawMappedLine(canvas, geometry, PointD(-.5, t), PointD(dimension - .5, t), ::v, gridPaint)
                }
                if (!highlightManualOnly) {
                    val provisional = !logicalGridAssigned
                    drawExpectedStructures(canvas, geometry, scale, ox, oy, provisional)
                    val paint = if (provisional) provisionalStructurePaint else structurePaint
                    val offsets = if (provisional) listOf(6.0, dimension - 7.0) else listOf(6.0)
                    for (offset in offsets) {
                        drawMappedLine(canvas, geometry, PointD(0.0, offset), PointD(dimension - 1.0, offset), ::v, paint)
                        drawMappedLine(canvas, geometry, PointD(offset, 0.0), PointD(offset, dimension - 1.0), ::v, paint)
                    }
                    for (y in listOf(0, dimension - 7)) for (x in listOf(0, dimension - 7)) {
                        if (!provisional && x != 0 && y != 0) continue
                        canvas.drawPath(mappedPath(geometry, listOf(
                            PointD(x.toDouble(), y.toDouble()), PointD(x + 6.0, y.toDouble()),
                            PointD(x + 6.0, y + 6.0), PointD(x.toDouble(), y + 6.0),
                        ), ::v, closed = true), paint)
                    }
                }
            }
        }
        vc.forEachIndexed { index, point ->
            val nearbyRole = when (index) {
                0 -> FinderRole.TOP_LEFT
                1 -> FinderRole.TOP_RIGHT
                3 -> FinderRole.BOTTOM_LEFT
                else -> null
            }
            handlePaint.color = when (nearbyRole) {
                in confirmedFinderRoles -> 0xFF00C853.toInt()
                in autoDetectedFinders -> 0xFFFF8C00.toInt()
                else -> 0xFFFF8C00.toInt()
            }
            canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), dp(10f), handlePaint)
            if (selectedCorner == index) canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), dp(15f), selectedPaint)
        }
        if (showCornerRoles && logicalGridAssigned) {
            val labels = listOf(localizedText("左上", "TL"), localizedText("右上", "TR"),
                localizedText("右下", "BR"), localizedText("左下", "BL"))
            classificationTextPaint.color = Color.WHITE
            classificationTextPaint.textSize = dp(13f)
            classificationTextOutlinePaint.textSize = dp(13f)
            classificationTextOutlinePaint.strokeWidth = dp(2f)
            val ascent = classificationTextPaint.ascent()
            val descent = classificationTextPaint.descent()
            labels.forEachIndexed { index, label ->
                val center = cornerLabelCenter(vc, index, classificationTextPaint.measureText(label) / 2.0 + dp(1f),
                    (descent - ascent) / 2.0 + dp(1f), width, height, dp(16f).toDouble())
                val baseline = center.y.toFloat() - (ascent + descent) / 2
                canvas.drawText(label, center.x.toFloat(), baseline, classificationTextOutlinePaint)
                canvas.drawText(label, center.x.toFloat(), baseline, classificationTextPaint)
            }
        }
        finders.forEach { (role, p) ->
            val paint = if (role in autoDetectedFinders) autoFinderPaint else finderPaint
            // A Finder marker represents observed/user evidence, so draw it at its stored point.
            // Expected QR structure is already shown separately by the grid overlay.
            val q = v(p); canvas.drawCircle(q.x.toFloat(), q.y.toFloat(), dp(18f), paint)
            paint.style = Paint.Style.FILL; paint.textSize = dp(12f)
            if (!showCornerRoles || !logicalGridAssigned) canvas.drawText(role.name, q.x.toFloat() + dp(20f), q.y.toFloat(), paint)
            paint.style = Paint.Style.STROKE
        }
        if (renderSampledCells) editGeometry?.let { geometry ->
            val matrix = editMatrix ?: return@let
            val activeRange = cellGesture.rangeCells
            when {
                activeRange.isNotEmpty() -> drawEditRange(canvas, geometry, activeRange, ::v)
                editSelectionIsRectangle -> drawEditRange(canvas, geometry, editSelection, ::v)
            }
            for (y in 0 until matrix.dimension) for (x in 0 until matrix.dimension) {
                if (!matrix[x, y].source.isUserEdit) continue
                val q = v(geometry.moduleToImage(x.toDouble(), y.toDouble()))
                manualCellMarker.draw(canvas, q.x.toFloat(), q.y.toFloat(), dp(5f), dp(1.5f), matrix[x, y].source == ModuleSource.USER_SOFT || matrix[x, y].value == ModuleValue.ERASED)
            }
            editCell?.takeIf { cellEditorTool == EditorTool.NAVIGATE }?.let { cell ->
                val imagePoint = geometry.moduleToImage(cell.x.toDouble(), cell.y.toDouble())
                val q = v(imagePoint)
                selectedPaint.color = Color.YELLOW
                selectedPaint.strokeWidth = dp(1.5f)
                canvas.drawCircle(q.x.toFloat(), q.y.toFloat(), dp(10f), selectedPaint)
                drawMagnifier(canvas, source, imagePoint, scale)
            }
            for (cell in editSelection + cellGesture.strokeCells + cellGesture.rangeCells) {
                val q = v(geometry.moduleToImage(cell.x.toDouble(), cell.y.toDouble()))
                selectedPaint.color = Color.YELLOW
                selectedPaint.strokeWidth = dp(1.5f)
                canvas.drawCircle(q.x.toFloat(), q.y.toFloat(), dp(4f), selectedPaint)
            }
        }
        (dragPoint ?: selectedCorner?.let(corners::get))?.let { drawMagnifier(canvas, source, it, scale) }
    }

    internal fun previewGeometry(): GridGeometry? {
        editGeometry?.takeIf { dragCorner == null && sampledQuad == imageQuad() && it.version == version }?.let { return it }
        val dimension = 17 + 4 * version
        val quad = imageQuad()
        val pitch = ((quad.topLeft.distanceTo(quad.topRight) + quad.topLeft.distanceTo(quad.bottomLeft)) /
            (2.0 * (dimension - 1))).coerceAtLeast(.25)
        return runCatching {
            GridGeometry(version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y,
                pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        }.getOrNull()
    }

    /** Draws the ideal fixed QR modules lightly, so alignment can be judged against the image. */
    private fun drawExpectedStructures(canvas: Canvas, geometry: GridGeometry, fitScale: Double, ox: Double, oy: Double, provisional: Boolean = false) {
        val dimension = geometry.dimension
        fun screen(p: PointD) = PointD(ox + p.x * fitScale, oy + p.y * fitScale)
        fun module(mx: Int, my: Int, black: Boolean) {
            val points = listOf(
                geometry.moduleToImage(mx - .43, my - .43),
                geometry.moduleToImage(mx + .43, my - .43),
                geometry.moduleToImage(mx + .43, my + .43),
                geometry.moduleToImage(mx - .43, my + .43),
            ).map(::screen)
            val path = Path().apply {
                moveTo(points[0].x.toFloat(), points[0].y.toFloat())
                for (i in 1..3) lineTo(points[i].x.toFloat(), points[i].y.toFloat())
                close()
            }
            canvas.drawPath(path, if (black) expectedDarkPaint else expectedLightPaint)
            canvas.drawPath(path, expectedOutlinePaint)
        }
        fun finder(originX: Int, originY: Int) {
            for (y in 0 until 7) for (x in 0 until 7) {
                val black = x == 0 || x == 6 || y == 0 || y == 6 || (x in 2..4 && y in 2..4)
                module(originX + x, originY + y, black)
            }
        }
        finder(0, 0)
        finder(dimension - 7, 0)
        finder(0, dimension - 7)
        if (provisional) finder(dimension - 7, dimension - 7)
        for (k in 8..dimension - 9) {
            module(k, 6, (k and 1) == 0)
            module(6, k, (k and 1) == 0)
            if (provisional) {
                module(k, dimension - 7, (k and 1) == 0)
                module(dimension - 7, k, (k and 1) == 0)
            }
        }
        if (!provisional) module(8, dimension - 8, black = true)
    }

    private fun drawClassificationPreview(canvas: Canvas, fitScale: Double, ox: Double, oy: Double) {
        val matrix = editMatrix ?: return
        val dimension = 17 + 4 * version
        val geometry = editGeometry?.takeIf { sampledQuad == imageQuad() && it.version == version } ?: return
        val moduleOnScreen = geometry.modulePitch * fitScale
        val step = if (editMatrix != null || dimension <= 85) 1 else 2
        val radius = (moduleOnScreen * .31).coerceIn(dp(1.4f).toDouble(), dp(6f).toDouble()).toFloat()
        var ones = 0; var zeros = 0; var unknown = 0; var priority = 0
        runCatching {
            for (my in 0 until dimension step step) for (mx in 0 until dimension step step) {
                val p = geometry.moduleToImage(mx.toDouble(), my.toDouble())
                val editedCell = matrix.takeIf { it.dimension == dimension }?.get(mx, my) ?: continue
                val value = editedCell.value
                val vx = (ox + p.x * fitScale).toFloat()
                val vy = (oy + p.y * fitScale).toFloat()
                if (editedCell.prioritySearch) priority++ else when (value) {
                    ModuleValue.ONE -> ones++
                    ModuleValue.ZERO -> zeros++
                    ModuleValue.ERASED -> unknown++
                }
                if (highlightManualOnly && editedCell.source.isUserEdit != true &&
                    Coord(mx, my) != editCell && Coord(mx, my) !in editSelection) continue
                drawClassificationValue(
                    canvas = canvas,
                    value = value,
                    x = vx,
                    y = vy,
                    textSize = (moduleOnScreen * .72).coerceIn(dp(6f).toDouble(), dp(13f).toDouble()).toFloat(),
                    unknownRadius = radius,
                    prioritySearch = editedCell.prioritySearch,
                )
            }
        }
        val legend = localizedText("判定: 1=$ones  0=$zeros  ?=$unknown  *=$priority", "Classification: 1=$ones  0=$zeros  ?=$unknown  *=$priority") +
            (if (step > 1) localizedText("（間引き表示）", " (sampled view)") else "") +
            (if (!logicalGridAssigned && !highlightManualOnly) localizedText(
                "\n向き未確定・位置合わせ用の仮ガイド",
                "\nOrientation unassigned · provisional alignment guides",
            ) else "")
        if (legend != lastClassificationSummary) {
            lastClassificationSummary = legend
            post { if (lastClassificationSummary == legend) onClassificationSummaryChanged?.invoke(legend) }
        }
    }

    /** Keeps 1/0 legible over either light or dark source pixels without semantic cell colors. */
    private fun drawClassificationValue(
        canvas: Canvas,
        value: ModuleValue,
        x: Float,
        y: Float,
        textSize: Float,
        unknownRadius: Float,
        prioritySearch: Boolean = false,
    ) {
        if (value == ModuleValue.ERASED) {
            classificationPaint.color = if (prioritySearch) 0xDDAA55DD.toInt() else 0xDDFFD600.toInt()
            canvas.drawCircle(x, y, unknownRadius, classificationPaint)
        }
        val label = if (prioritySearch) "*" else when (value) {
            ModuleValue.ONE -> "1"
            ModuleValue.ZERO -> "0"
            ModuleValue.ERASED -> "?"
        }
        classificationTextPaint.textSize = textSize
        classificationTextOutlinePaint.textSize = textSize
        classificationTextOutlinePaint.strokeWidth = max(dp(1f), textSize * .20f)
        val baseline = y - (classificationTextPaint.ascent() + classificationTextPaint.descent()) / 2f
        if (value != ModuleValue.ERASED) canvas.drawText(label, x, baseline, classificationTextOutlinePaint)
        classificationTextPaint.color = if (value == ModuleValue.ERASED) Color.BLACK else Color.WHITE
        canvas.drawText(label, x, baseline, classificationTextPaint)
    }

    private data class MagnifierMapping(val source: Rect, val destination: RectF)

    private fun magnifierMapping(source: Bitmap, point: PointD, fitScale: Double): MagnifierMapping? {
        val size = min(dp(144f), min(width, height) * .42f)
        if (size < dp(72f)) return null
        val margin = dp(12f)
        val centerX = if (point.x * fitScale < width / 2.0) width - margin - size / 2f else margin + size / 2f
        val centerY = margin + size / 2f
        val halfSource = max(4.0, size / (2.0 * fitScale * 5.0))
        val left = (point.x - halfSource).coerceIn(0.0, (source.width - 1).toDouble())
        val top = (point.y - halfSource).coerceIn(0.0, (source.height - 1).toDouble())
        val right = (point.x + halfSource).coerceIn(left + 1.0, source.width.toDouble())
        val bottom = (point.y + halfSource).coerceIn(top + 1.0, source.height.toDouble())
        return MagnifierMapping(
            Rect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt()),
            RectF(centerX - size / 2f, centerY - size / 2f, centerX + size / 2f, centerY + size / 2f),
        )
    }

    private fun drawMagnifier(canvas: Canvas, source: Bitmap, point: PointD, fitScale: Double) {
        val mapping = magnifierMapping(source, point, fitScale) ?: return
        val src = mapping.source
        val dst = mapping.destination
        canvas.drawRect(dst, magnifierBackgroundPaint)
        canvas.drawBitmap(source, src, dst, magnifierPaint)
        canvas.save()
        canvas.clipRect(dst)
        if (gridPreviewAvailable) drawMagnifierGrid(canvas, src, dst)
        val geometry = editGeometry?.takeIf { dragCorner == null && sampledQuad == imageQuad() && it.version == version }
        val matrix = editMatrix
        if (geometry != null && matrix != null) {
            val selectedCells = editSelection + cellGesture.strokeCells + cellGesture.rangeCells
            val moduleSize = (geometry.localModulePitch(
                editCell?.x?.toDouble() ?: 0.0,
                editCell?.y?.toDouble() ?: 0.0,
            ) * dst.width() / src.width().coerceAtLeast(1)).toFloat()
            val textSize = (moduleSize * .70f).coerceIn(dp(8f), dp(18f))
            val unknownRadius = (moduleSize * .30f).coerceIn(dp(3f), dp(9f))
            for (my in 0 until matrix.dimension) for (mx in 0 until matrix.dimension) {
                val imagePoint = geometry.moduleToImage(mx.toDouble(), my.toDouble())
                if (imagePoint.x !in src.left.toDouble()..src.right.toDouble() ||
                    imagePoint.y !in src.top.toDouble()..src.bottom.toDouble()
                ) continue
                val labelX = dst.left + ((imagePoint.x - src.left) / src.width().coerceAtLeast(1)) * dst.width()
                val labelY = dst.top + ((imagePoint.y - src.top) / src.height().coerceAtLeast(1)) * dst.height()
                if (!highlightManualOnly || matrix[mx, my].source.isUserEdit || Coord(mx, my) in selectedCells || Coord(mx, my) == editCell) {
                    drawClassificationValue(canvas, matrix[mx, my].value, labelX.toFloat(), labelY.toFloat(), textSize, unknownRadius, matrix[mx, my].prioritySearch)
                }
                if (Coord(mx, my) in selectedCells) {
                    selectedPaint.color = Color.YELLOW
                    selectedPaint.strokeWidth = dp(1.5f)
                    canvas.drawCircle(labelX.toFloat(), labelY.toFloat(), unknownRadius * 1.45f, selectedPaint)
                }
                if (matrix[mx, my].source.isUserEdit) {
                    manualCellMarker.draw(canvas, labelX.toFloat(), labelY.toFloat(),
                        (moduleSize * .38f).coerceIn(dp(5f), dp(16f)), dp(1.5f), matrix[mx, my].source == ModuleSource.USER_SOFT || matrix[mx, my].value == ModuleValue.ERASED)
                }
            }
        }
        canvas.restore()
        canvas.drawRect(dst, magnifierBorderPaint)
        selectedPaint.color = Color.YELLOW
        selectedPaint.strokeWidth = dp(1.5f)
        // When the source rectangle is clipped at an image edge, the selected point is not at
        // the inset center. Draw the crosshair at its true mapped position.
        val crossX = dst.left + ((point.x - src.left) / src.width().coerceAtLeast(1)) * dst.width()
        val crossY = dst.top + ((point.y - src.top) / src.height().coerceAtLeast(1)) * dst.height()
        canvas.drawLine(crossX.toFloat() - dp(18f), crossY.toFloat(), crossX.toFloat() + dp(18f), crossY.toFloat(), selectedPaint)
        canvas.drawLine(crossX.toFloat(), crossY.toFloat() - dp(18f), crossX.toFloat(), crossY.toFloat() + dp(18f), selectedPaint)
        canvas.drawCircle(crossX.toFloat(), crossY.toFloat(), dp(5f), selectedPaint)
    }

    private fun drawMagnifierGrid(canvas: Canvas, src: Rect, dst: RectF) {
        val dimension = 17 + 4 * version
        val geometry = previewGeometry() ?: return
        val sourceCorners = listOf(
            PointD(src.left.toDouble(), src.top.toDouble()),
            PointD(src.right.toDouble(), src.top.toDouble()),
            PointD(src.right.toDouble(), src.bottom.toDouble()),
            PointD(src.left.toDouble(), src.bottom.toDouble()),
        ).map { geometry.imageToModule(it.x, it.y) }
        // Curved lines can enter the lens even when their endpoints are outside it.
        val xLines = if (geometry.warp != null) 0..dimension else
            magnifierGridLineRange(sourceCorners.minOf { it.x }, sourceCorners.maxOf { it.x }, dimension)
        val yLines = if (geometry.warp != null) 0..dimension else
            magnifierGridLineRange(sourceCorners.minOf { it.y }, sourceCorners.maxOf { it.y }, dimension)
        fun map(p: PointD) = PointD(
            dst.left + (p.x - src.left) / src.width().coerceAtLeast(1) * dst.width(),
            dst.top + (p.y - src.top) / src.height().coerceAtLeast(1) * dst.height(),
        )
        val saved = canvas.save()
        canvas.clipRect(dst)
        for (line in xLines) {
            val moduleX = line - .5
            drawMappedLine(canvas, geometry, PointD(moduleX, -.5), PointD(moduleX, dimension - .5), ::map, gridPaint)
        }
        for (line in yLines) {
            val moduleY = line - .5
            drawMappedLine(canvas, geometry, PointD(-.5, moduleY), PointD(dimension - .5, moduleY), ::map, gridPaint)
        }
        canvas.restoreToCount(saved)
    }

    private fun drawMappedLine(canvas: Canvas, geometry: GridGeometry, a: PointD, b: PointD,
        map: (PointD) -> PointD, paint: Paint) {
        if (geometry.warp != null) {
            canvas.drawPath(mappedPath(geometry, listOf(a, b), map), paint)
        } else {
            val start = map(geometry.moduleToImage(a.x, a.y))
            val end = map(geometry.moduleToImage(b.x, b.y))
            canvas.drawLine(start.x.toFloat(), start.y.toFloat(), end.x.toFloat(), end.y.toFloat(), paint)
        }
    }

    private fun mappedPath(geometry: GridGeometry, vertices: List<PointD>,
        map: (PointD) -> PointD, closed: Boolean = false): Path = Path().apply {
        mappedOutlines.points(geometry, vertices, closed).forEachIndexed { index, point ->
            val screen = map(point)
            if (index == 0) moveTo(screen.x.toFloat(), screen.y.toFloat())
            else lineTo(screen.x.toFloat(), screen.y.toFloat())
        }
        if (closed) close()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val source = bitmap ?: return false
        val scale = min(width.toDouble() / source.width, height.toDouble() / source.height)
        val ox = (width - source.width * scale) / 2.0; val oy = (height - source.height * scale) / 2.0
        val magnifierFocus = if (cellEditorTool == EditorTool.NAVIGATE) {
            editGeometry?.takeIf { cellEditInteractive }?.let { geometry -> editCell?.let { geometry.moduleToImage(it.x.toDouble(), it.y.toDouble()) } }
        } else {
            null
        }
        val magnifier = magnifierFocus?.let { magnifierMapping(source, it, scale) }
        fun imagePoint(x: Float, y: Float): PointD {
            if (magnifier != null && magnifier.destination.contains(x, y)) {
                return PointD(
                    (magnifier.source.left + (x - magnifier.destination.left) / magnifier.destination.width() * magnifier.source.width()).toDouble(),
                    (magnifier.source.top + (y - magnifier.destination.top) / magnifier.destination.height() * magnifier.source.height()).toDouble(),
                )
            }
            return PointD(((x - ox) / scale).coerceIn(0.0, source.width.toDouble()),
                ((y - oy) / scale).coerceIn(0.0, source.height.toDouble()))
        }
        val p = imagePoint(event.x, event.y)
        fun editCoord(x: Float = event.x, y: Float = event.y): Coord? {
            val geometry = editGeometry ?: return null
            val dimension = editMatrix?.dimension ?: return null
            val point = imagePoint(x, y)
            val module = geometry.imageToModule(point.x, point.y)
            if (!module.x.isFinite() || !module.y.isFinite()) return null
            return Coord(kotlin.math.floor(module.x + .5).toInt(), kotlin.math.floor(module.y + .5).toInt())
                .takeIf { it.x in 0 until dimension && it.y in 0 until dimension }
        }
        if (cellEditInteractive) {
            cellGesture.handle(event, cellEditorTool, editMatrix?.dimension ?: 0, ::editCoord,
                enabled = editGeometry != null)?.let { update ->
                update.disallowIntercept?.let { parent?.requestDisallowInterceptTouchEvent(it) }
                update.commit?.takeIf { it.cells.isNotEmpty() }?.let { commit ->
                    if (commit.value != null) {
                        setCellSelection(commit.cells, asRectangle = commit.asRectangle)
                        onCellBrushApplied?.invoke(editSelection, commit.value)
                    } else {
                        editSelection = commit.cells
                        editSelectionIsRectangle = true
                        editCell = editSelection.firstOrNull()
                        onCellRangeSelected?.invoke(editSelection)
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    cellGesture.clearPreview()
                }
                if (update.redraw) invalidate()
                return true
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (editGeometry != null && cellEditInteractive) {
                    val cell = editCoord() ?: return true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    editCell = cell
                    onEditCellSelected?.invoke(cell.x, cell.y)
                    invalidate()
                    return true
                }
                finderPlacementRole?.let { role ->
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (logicalGridAssigned && role !in confirmedFinderRoles) {
                        val expected = runCatching { expectedFinderCenter(role) }.getOrNull()
                        if (expected == null || p.distanceTo(expected) > finderTapTolerance()) {
                            finderPlacementRole = null
                            onFinderPlacementRejected?.invoke(role)
                            invalidate()
                            return true
                        }
                    }
                    finderPlacementRole = null; invalidate()
                    // The tap is only a hint until refinement decides where the Finder is.
                    val receiver = onFinderHintPlaced
                    if (receiver == null) placeFinder(role, p)
                    else receiver(role, p, imageQuad().takeIf { logicalGridAssigned },
                        imageQuad().takeIf { !logicalGridAssigned && gridPreviewAvailable })
                    return true
                }
                if (finderRemovalEnabled) {
                    val role = confirmedFinderRoles.minByOrNull { confirmedRole ->
                        val point = finders.getValue(confirmedRole)
                        hypot(point.x - p.x, point.y - p.y)
                    }?.takeIf { confirmedRole ->
                        val point = finders.getValue(confirmedRole)
                        hypot(point.x - p.x, point.y - p.y) <= dp(36f) / scale
                    }
                    if (role != null) {
                        if (removeConfirmedFinder(role)) onFinderRemoved?.invoke(role)
                    }
                    return true
                }
                val tolerance = dp(32f) / scale
                val editableCorners = corners.indices.filter { index ->
                    val role = when (index) {
                        0 -> FinderRole.TOP_LEFT
                        1 -> FinderRole.TOP_RIGHT
                        3 -> FinderRole.BOTTOM_LEFT
                        else -> null
                    }
                    role !in confirmedFinderRoles
                }
                dragCorner = editableCorners.minByOrNull { hypot(corners[it].x - p.x, corners[it].y - p.y) }
                    ?.takeIf { hypot(corners[it].x - p.x, corners[it].y - p.y) <= tolerance }
                selectedCorner = dragCorner
                dragPoint = dragCorner?.let(corners::get)
                dragStartTouch = if (dragCorner != null) p else null
                dragStartCorner = dragCorner?.let { corners[it] }
                cornerDragStarted = false
                if (dragCorner != null) parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return dragCorner != null
            }
            MotionEvent.ACTION_MOVE -> {
                if (editGeometry != null && cellEditInteractive) {
                    invalidate()
                    return true
                }
                dragCorner?.let { index ->
                    val startTouch = dragStartTouch ?: p
                    val startCorner = dragStartCorner ?: corners[index]
                    if (!cornerDragStarted) {
                        val slopInImage = ViewConfiguration.get(context).scaledTouchSlop / scale
                        cornerDragStarted = startTouch.distanceTo(p) > slopInImage
                    }
                    if (cornerDragStarted) {
                        // Preserve the initial finger-to-handle offset. Selecting a handle no longer
                        // snaps its center to the finger, and ordinary tap jitter changes nothing.
                        corners[index] = PointD(
                            (startCorner.x + p.x - startTouch.x).coerceIn(0.0, source.width.toDouble()),
                            (startCorner.y + p.y - startTouch.y).coerceIn(0.0, source.height.toDouble()),
                        )
                        cornersEdited = true
                        manualCorners += index
                        onGeometryEdited?.invoke()
                    }
                    // The magnifier and its crosshair follow the actual corner handle, not the
                    // finger. The two differ whenever the drag begins off-center.
                    dragPoint = corners[index]
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (editGeometry != null && cellEditInteractive) {
                    if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                    cellGesture.clearPreview()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
                val active = dragCorner != null
                val changed = cornerDragStarted
                dragCorner = null; dragPoint = null; dragStartTouch = null; dragStartCorner = null
                cornerDragStarted = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                if (changed) onGeometryEditFinished?.invoke()
                if (active && !changed && event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return active
            }
        }
        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun dp(value: Float) = value * resources.displayMetrics.density
}

internal fun magnifierGridLineRange(minModule: Double, maxModule: Double, dimension: Int): IntRange {
    val first = floor(minModule + .5).toInt().coerceIn(0, dimension)
    val last = ceil(maxModule + .5).toInt().coerceIn(0, dimension)
    return first..last
}

internal fun confirmedFinderPoints(
    all: Map<FinderRole, PointD>,
    confirmed: Set<FinderRole>,
): Map<FinderRole, PointD> = all.filterKeys { it in confirmed }

// Score the entire label box against the two edges meeting at this corner.
internal fun cornerLabelCenter(corners: List<PointD>, index: Int, halfWidth: Double, halfHeight: Double,
    width: Int, height: Int, gap: Double): PointD {
    val corner = corners[index]
    val opposite = corners[(index + 2) % 4]
    val normals = listOf(1, 3).map { offset ->
        val adjacent = corners[(index + offset) % 4]
        val nx = adjacent.y - corner.y
        val ny = corner.x - adjacent.x
        val inward = nx * (opposite.x - corner.x) + ny * (opposite.y - corner.y) > 0
        val length = hypot(nx, ny).coerceAtLeast(1e-9) * if (inward) -1 else 1
        PointD(nx / length, ny / length)
    }
    fun fit(value: Double, half: Double, extent: Int) =
        if (extent < 2 * half) extent / 2.0 else value.coerceIn(half, extent - half)
    val candidates = (-1..1).flatMap { dx -> (-1..1).filter { dy -> dx != 0 || dy != 0 }.map { dy ->
        PointD(fit(corner.x + dx * (halfWidth + gap), halfWidth, width),
            fit(corner.y + dy * (halfHeight + gap), halfHeight, height))
    } }
    fun clearance(p: PointD) = normals.maxOf { n ->
        n.x * (p.x - corner.x) + n.y * (p.y - corner.y) -
            kotlin.math.abs(n.x) * halfWidth - kotlin.math.abs(n.y) * halfHeight
    }
    return candidates.maxWith(compareBy<PointD> { clearance(it).coerceAtMost(gap) }
        .thenBy { -it.distanceTo(corner) })
}
