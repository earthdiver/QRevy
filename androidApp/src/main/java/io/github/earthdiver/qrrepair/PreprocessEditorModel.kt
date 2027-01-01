package io.github.earthdiver.qrrepair

import io.github.earthdiver.qrrepair.core.Coord
import io.github.earthdiver.qrrepair.core.FinderPolarity
import io.github.earthdiver.qrrepair.core.FinderRole
import io.github.earthdiver.qrrepair.core.GeometryModel
import io.github.earthdiver.qrrepair.core.GridGeometry
import io.github.earthdiver.qrrepair.core.GridThresholdEstimator
import io.github.earthdiver.qrrepair.core.InitialThresholdEstimator
import io.github.earthdiver.qrrepair.core.MatrixSampler
import io.github.earthdiver.qrrepair.core.ModuleValue
import io.github.earthdiver.qrrepair.core.ModuleObservation
import io.github.earthdiver.qrrepair.core.PolarityMode
import io.github.earthdiver.qrrepair.core.PreprocessSettings
import io.github.earthdiver.qrrepair.core.QrMatrix
import io.github.earthdiver.qrrepair.core.SamplingProfile
import io.github.earthdiver.qrrepair.ui.BitmapUtils

/** A saved draft; the workspace owns persistence and the retained image after handoff. */
internal data class PreprocessSave(
    val settings: PreprocessSettings,
    val cellEdits: PreRecoveryCellEditState,
    val image: BitmapUtils.Prepared,
    val events: List<PreprocessDraftEvent>,
    val correctionPreview: SavedCorrectionPreview? = null,
)

/** View-free editor state retained across configuration changes without saving it to disk. */
internal data class PreprocessEditorDraft(
    val settings: PreprocessSettings,
    val cellEdits: PreRecoveryCellEditState,
    val changes: PreprocessDraftState,
    val page: PreprocessPage,
    val lmRequested: Boolean = settings.lmCorrectionEnabled,
)

/** Composes the editable draft, observation cache, and temporary image ownership without Views. */
internal class PreprocessEditorModel(
    initialSettings: PreprocessSettings,
    private val source: BitmapUtils.Prepared,
    initialWorking: BitmapUtils.Prepared,
    savedCellEdits: PreRecoveryCellEditState?,
    restoredDraft: PreprocessEditorDraft?,
    private val retainsImage: (BitmapUtils.Prepared) -> Boolean,
    validateEdits: (Map<Coord, ModuleValue>) -> Boolean,
) {
    private val initial = restoredDraft?.settings ?: initialSettings
    val settings = PreprocessDialogState(initial)
    val cells = (restoredDraft?.cellEdits ?: savedCellEdits)?.copyForEditing(validateEdits)
        ?: PreRecoveryCellEditState(initial.preRecoveryEdits, initial.preRecoveryPrioritySearch,
            priorityLimit = initial.prioritySearchLimit, validateEdits = validateEdits,
            initialSoftEdits = initial.effectiveSoftEdits)
    private val changes = restoredDraft?.changes?.copyForEditing() ?: PreprocessDraftState(initial)
    private val sampler = PreRecoveryPreviewSampler()
    class ObservationRequest(val input: PreRecoveryPreviewSampler.ObservationInput)
    @Volatile private var observationRequest: ObservationRequest? = null
    var samplingFailed = false
        private set
    val correction = DistortionPreviewState()
    val lm = DistortionPreviewState(lmOnly = true)
    var lmEnabled = restoredDraft?.lmRequested ?: initial.lmCorrectionEnabled
    var usesCurveSeed = initial.lmCorrectionEnabled && initial.distortionCorrection && initial.previewGeometry != null && initial.lmGeometry == null
        private set
    var lmUnavailable = false
        private set
    private var restoreLm = initial.lmGeometry
    fun selectDistortion(enabled: Boolean) {
        if (settings.distortionCorrection == enabled) return
        settings.distortionCorrection = enabled
        usesCurveSeed = false
        restoreCorrection = null
        savedCorrection = null
        correction.invalidate()
        invalidateSampling()
    }

    fun selectLm(enabled: Boolean) {
        if (enabled && !lmEnabled && settings.distortionCorrection && correction.enableJointRefinement()) {
            usesCurveSeed = true
            lmEnabled = true
            lmUnavailable = false
            restoreLm = null
            restoreCorrection = null
            savedCorrection = null
            invalidateSampling()
            return
        }
        usesCurveSeed = false
        lmEnabled = enabled
        lmUnavailable = false
        restoreLm = null
        restoreCorrection = null
        savedCorrection = null
        if (lm.failed || (!enabled && !lm.complete)) lm.invalidate()
        correction.invalidate()
        invalidateSampling()
    }
    fun disableLm() {
        lmEnabled = false
        invalidateCorrections()
    }

    fun invalidateCorrections() {
        usesCurveSeed = false
        lmUnavailable = false
        restoreCorrection = null
        savedCorrection = null
        restoreLm = null
        lm.invalidate()
        correction.invalidate()
        invalidateSampling()
    }
    fun resetDetectedGrid() {
        restoreLm = null
        restoreCorrection = null
        savedCorrection = null
        usesCurveSeed = false
        invalidateCorrections()
    }

    fun requestLm(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): DistortionPreviewState.Request? {
        if (!lmEnabled || !grid.logicalGridAssigned) return null
        val input = previewInput(controls, grid, useLm = false) ?: run {
            lmUnavailable = true
            return null
        }
        lmUnavailable = false
        if (usesCurveSeed) {
            val matches = correction.matches(input.copy(jointRefinement = true)) ||
                (correction.candidates.isEmpty() && initial.manualQuad == grid.quad && initial.version == controls.version &&
                    initial.polarity == controls.polarity && initial.confirmedFinderPolarity == grid.confirmedFinderPolarity)
            if (matches) return null
            usesCurveSeed = false
        }
        val request = lm.request(input) ?: return null
        restoreLm?.let {
            restoreLm = null
            if (initial.manualQuad == grid.quad && initial.version == controls.version) {
                lm.accept(request, listOf(it))
                return null
            }
        }
        return request
    }
    fun acceptLm(request: DistortionPreviewState.Request, result: Result<DistortionPreviewState.Calculation>): Boolean {
        if (!lmEnabled || !lm.isCurrent(request)) return false
        val candidates = result.getOrNull()?.candidates.orEmpty()
        lm.accept(request, candidates, result.isFailure || candidates.isEmpty())
        correction.invalidate()
        invalidateSampling()
        return true
    }
    private var restoreCorrection = initial.previewGeometry
    private var savedCorrection: SavedCorrectionPreview? = null
    fun restoreCorrectionPreview(saved: SavedCorrectionPreview?) {
        savedCorrection = saved?.takeIf {
            initial.distortionCorrection && it.referenceQuad == initial.manualQuad && it.imageKey == SavedCorrectionPreview.ImageKey.from(initial, working.luma.width, working.luma.height) &&
                it.correction.candidates.getOrNull(it.correction.selectedIndex) == initial.previewGeometry
        }
    }
    private var provisionalImage = initialWorking
    var working = initialWorking
        private set

    init { cells.priorityLimit = initial.prioritySearchLimit }

    fun replaceWorking(replacement: BitmapUtils.Prepared) {
        invalidateCorrections()
        val previous = working
        working = replacement
        releaseIfTemporary(previous, replacement)
    }

    fun release() {
        disableLm()
        invalidateSampling()
        correction.invalidate()
        releaseIfTemporary(working, source)
    }

    private fun releaseIfTemporary(previous: BitmapUtils.Prepared, replacement: BitmapUtils.Prepared) {
        if (previous !== source && !retainsImage(previous) && previous.bitmap !== replacement.bitmap &&
            !previous.bitmap.isRecycled
        ) previous.bitmap.recycle()
    }

    data class Preview(
        val geometry: GridGeometry,
        val matrix: QrMatrix,
        val profile: SamplingProfile,
        val stats: MatrixSampler.SamplingStats,
    )

    private fun previewInput(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot, useLm: Boolean = true): DistortionPreviewState.Input? {
        val q = grid.quad
        val dimension = 17 + 4 * controls.version
        val pitch = ((q.topLeft.distanceTo(q.topRight) + q.topLeft.distanceTo(q.bottomLeft)) /
            (2.0 * (dimension - 1))).coerceAtLeast(.25)
        val geometry = runCatching {
            GridGeometry(controls.version, FinderRole.TOP_LEFT, q.topLeft.x, q.topLeft.y,
                pitch, 0.0, q, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        }.getOrNull() ?: return null
        if (working !== provisionalImage) {
            settings.updateProvisionalThresholds(InitialThresholdEstimator.estimate(working.bitmap))
            provisionalImage = working
        }
        val profile = SamplingProfile(settings.previewSettings(controls).copy(
            manualCorners = grid.manualCornerPoints, logicalGridAssigned = grid.logicalGridAssigned), inverted = when (grid.confirmedFinderPolarity) {
            FinderPolarity.INVERTED -> true
            FinderPolarity.NORMAL -> false
            else -> controls.polarity == PolarityMode.INVERTED
        })
        // In automatic mode use provisional thresholds for the initial candidate ranking.
        val normalized = if (profile.settings.automaticThresholds) profile.copy(settings = profile.settings.copy(
            blackMax = profile.provisionalThresholds.blackMax, whiteMin = profile.provisionalThresholds.whiteMin,
        )) else profile
        val input = DistortionPreviewState.Input(working.luma, geometry, normalized, followed = normalized.settings.followedGrid(q))
        if (useLm && lmEnabled && usesCurveSeed) return input.copy(jointRefinement = true)
        return if (useLm && lmEnabled && lm.complete && !lm.failed && lm.matches(input)) input.copy(
            base = lm.selected ?: geometry, jointRefinement = lm.selected != null,
        ) else input
    }

    fun requestCorrection(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): DistortionPreviewState.Request? {
        if (!settings.distortionCorrection || !grid.logicalGridAssigned) {
            correction.invalidate()
            restoreCorrection = null
            return null
        }
        val input = previewInput(controls, grid) ?: return null
        val request = correction.request(input) ?: return null
        val cached = savedCorrection
        savedCorrection = null
        if (cached != null && cached.referenceQuad == grid.quad && cached.imageKey == SavedCorrectionPreview.ImageKey.from(
                settings.previewSettings(controls).copy(rotationDegrees = settings.rotationDegrees,
                    perspectiveCorrectionQuad = settings.perspectiveCorrectionQuad,
                    legacyImageRotationDegrees = settings.legacyImageRotationDegrees), working.luma.width, working.luma.height) &&
            correction.restoreCompleted(request, cached.correction)) {
            restoreCorrection = null
            return null
        }
        val restored = restoreCorrection
        restoreCorrection = null
        if (restored != null && initial.manualQuad == grid.quad && initial.version == controls.version &&
            initial.polarity == controls.polarity && initial.confirmedFinderPolarity == grid.confirmedFinderPolarity) {
            correction.restore(request, restored)
        }
        return request
    }

    fun correctionReady(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): Boolean =
        (!lmEnabled || lmUnavailable || usesCurveSeed || !grid.logicalGridAssigned || (lm.complete && previewInput(controls, grid, useLm = false)?.let(lm::matches) == true)) && (!settings.distortionCorrection || !grid.logicalGridAssigned ||
            (previewInput(controls, grid)?.let(correction::matches) == true && correction.complete && correction.refinementReady))

    private fun observationInput(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): PreRecoveryPreviewSampler.ObservationInput? {
        val input = previewInput(controls, grid) ?: return null
        val geometry = correction.selected?.takeIf { correction.matches(input) } ?: input.base
        return PreRecoveryPreviewSampler.ObservationInput.of(input.image, geometry, input.profile)
    }

    fun invalidateSampling() {
        observationRequest = null
        samplingFailed = false
    }

    /** Curved grids and blur correction are too slow to observe on the UI thread. */
    private fun PreRecoveryPreviewSampler.ObservationInput.observesAsynchronously() = geometry.warp != null || blurCorrection

    fun requestObservations(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): ObservationRequest? {
        val input = observationInput(controls, grid)
        if (input == null || !input.observesAsynchronously()) {
            invalidateSampling()
            return null
        }
        if (observationRequest?.input != input) invalidateSampling()
        if (sampler.hasObservations(input) || observationRequest?.input == input) return null
        samplingFailed = false
        return ObservationRequest(input).also { observationRequest = it }
    }

    fun calculateObservations(request: ObservationRequest): Array<ModuleObservation?> = request.input.let {
        it.observe { observationRequest !== request }
    }

    fun acceptObservations(request: ObservationRequest, result: Result<Array<ModuleObservation?>>): Boolean {
        if (observationRequest !== request) return false
        samplingFailed = result.isFailure
        result.getOrNull()?.let { sampler.acceptObservations(request.input, it) }
        return true
    }

    fun samplingReady(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): Boolean {
        val input = observationInput(controls, grid) ?: return true
        return !input.observesAsynchronously() || sampler.hasObservations(input)
    }

    fun sample(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): Preview? {
        val input = previewInput(controls, grid) ?: return null
        val geometry = correction.selected?.takeIf { correction.matches(input) } ?: input.base
        val observation = PreRecoveryPreviewSampler.ObservationInput.of(input.image, geometry, input.profile)
        if (observation.observesAsynchronously() && !sampler.hasObservations(observation)) return null
        val (matrix, stats) = sampler.sample(input.image, geometry, input.profile, grid.logicalGridAssigned)
        return Preview(geometry, matrix, input.profile, stats)
    }

    fun captureSettings(controls: PreprocessControlSnapshot, grid: PreprocessGeometrySnapshot): PreprocessSettings =
        settings.captureSettings(controls, grid, cells.edits.toMap(), cells.prioritySearch.toSet(), cells.softEdits.toSet()).copy(
            lmCorrectionEnabled = lmEnabled,
            lmGeometry = lm.selected?.takeIf {
                lmEnabled && !usesCurveSeed && lm.complete && !lm.failed && grid.logicalGridAssigned &&
                    previewInput(controls, grid, useLm = false)?.let(lm::matches) == true
            },
            previewGeometry = correction.selected?.takeIf {
                settings.distortionCorrection && grid.logicalGridAssigned && previewInput(controls, grid)?.let(correction::matches) == true
            },
        )

    fun captureDraft(current: PreprocessSettings, page: PreprocessPage): PreprocessEditorDraft =
        PreprocessEditorDraft(current, cells.copyForEditing(), changes.copyForEditing(), page, lmEnabled)

    fun hasUnsavedChanges(current: PreprocessSettings): Boolean = changes.hasUnsavedChanges(current)

    fun noteChange(key: String, label: String, detail: String, current: PreprocessSettings) =
        changes.note(key, label, detail, current)

    /** Validation belongs to the caller; committed edits must be independent of later draft edits. */
    fun commit(current: PreprocessSettings): PreprocessSave {
        val events = mutableListOf<PreprocessDraftEvent>()
        changes.commit(current, events::add)
        val preview = correction.snapshot()?.takeIf {
            current.distortionCorrection && it.candidates[it.selectedIndex] == current.previewGeometry
        }?.let { SavedCorrectionPreview(SavedCorrectionPreview.ImageKey.from(current, working.luma.width, working.luma.height), current.manualQuad, it) }
        return PreprocessSave(current, cells.copyForEditing(), working, events, preview)
    }
}
