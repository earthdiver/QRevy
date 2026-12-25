package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.Version
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Codeword, timing and format cells: image-only evidence outside the patterns used by joint fitting. */
internal fun geometryRankingCells(version: Int): List<Coord> {
    val n = 17 + 4 * version
    val regions = QrCellRegions(version)
    return (0 until n).flatMap { y -> (0 until n).map { x -> Coord(x, y) } }.filter { coord ->
        val region = regions.structureAt(coord)
        coord in regions.codewordCoordinates || region == RepairReasonKind.TIMING_PATTERN ||
            region == RepairReasonKind.FORMAT_INFORMATION
    }
}

internal fun imageUnknownCountForGeometryRanking(matrix: QrMatrix, version: Int): Int =
    geometryRankingCells(version).count { (x, y) ->
        matrix[x, y].source == ModuleSource.IMAGE && matrix[x, y].value == ModuleValue.ERASED
    }

internal fun geometryRankingUnknownCount(
    image: LumaImage,
    geometry: GridGeometry,
    profile: SamplingProfile,
    stopped: () -> Boolean,
): Int {
    val observations = observeModules(image, geometry, profile, stopped)
    val matrix = MatrixSampler(image, profile).sampleObserved(geometry, profile, observations).first
    return imageUnknownCountForGeometryRanking(matrix, geometry.version)
}

/**
 * A faster estimate of [geometryRankingUnknownCount] for comparing many curved grids. Grids offered to the user
 * or to decoding are still sampled and ranked exactly.
 */
internal fun approximateUnknownCount(
    image: LumaImage, geometry: GridGeometry, profile: SamplingProfile, stopped: () -> Boolean,
): Int {
    if (profile.settings.blurCorrection || geometry.warp == null) return geometryRankingUnknownCount(image, geometry, profile, stopped)
    val observations = GridThresholdEstimator.observeInterpolated(image, geometry, profile.inverted, stopped)
    val matrix = MatrixSampler(image, profile).sampleObserved(geometry, profile, observations).first
    return imageUnknownCountForGeometryRanking(matrix, geometry.version)
}

/** The Finder beside each [ImageQuad] corner; none marks the bottom-right. */
internal val cornerFinderRoles = listOf(FinderRole.TOP_LEFT, FinderRole.TOP_RIGHT, null, FinderRole.BOTTOM_LEFT)

/**
 * User-placed corners that grid corrections must respect, by [ImageQuad] index. A readable Finder measures
 * its own corner better than a hand can, so such a corner counts only while its Finder cannot be measured.
 */
internal fun cornerReferences(
    image: LumaImage,
    geometry: GridGeometry,
    profile: SamplingProfile,
    stopped: () -> Boolean,
): Map<Int, PointD> = if (!profile.settings.logicalGridAssigned) emptyMap() else
    profile.settings.manualCorners.filterKeys { corner ->
        val role = cornerFinderRoles[corner]
        role == null || !finderIsMeasurable(image, geometry, profile, role, stopped)
    }

/**
 * Compares the Finder and its in-symbol separator with the image around the expected position. The search
 * spans more than a correction may move a corner, so a misplaced corner does not make its Finder unmeasurable.
 */
private fun finderIsMeasurable(
    image: LumaImage, geometry: GridGeometry, profile: SamplingProfile, role: FinderRole, stopped: () -> Boolean,
): Boolean {
    val center = geometry.finderModulePoint(role)
    val last = geometry.dimension - 1.0
    val cells = (-4..4).flatMap { dy -> (-4..4).map { dx -> PointD(center.x + dx, center.y + dy) } }
        .filter { it.x in 0.0..last && it.y in 0.0..last }
    val light = DoubleArray(cells.size) {
        val ring = max(abs(cells[it].x - center.x), abs(cells[it].y - center.y)).toInt()
        if (ring == 2 || ring == 4) 1.0 else 0.0
    }
    val mean = light.average()
    val lightVariance = mean * (1 - mean)
    for (iy in -16..16) {
        if (stopped()) return true
        for (ix in -16..16) {
            var sum = 0.0; var squared = 0.0; var covariance = 0.0; var count = 0
            for (i in cells.indices) {
                // Outside a steep grid, a searched position can lie on the vanishing line and has no image point.
                val p = try { geometry.moduleToImage(cells[i].x + ix * .25, cells[i].y + iy * .25) }
                    catch (_: IllegalArgumentException) { break }
                val value = profile.normalize(image.sampleMean(p.x, p.y, 0.0) ?: break)
                sum += value; squared += value * value; covariance += value * (light[i] - mean); count++
            }
            if (count != cells.size) continue
            val variance = squared / count - (sum / count) * (sum / count)
            if (variance >= 400.0 && covariance / count / sqrt(variance * lightVariance) >= MEASURABLE_FINDER_CORRELATION) return true
        }
    }
    return false
}

private const val MEASURABLE_FINDER_CORRELATION = .75

/** Replaces one existing candidate only when fitting and independent image readings agree. */
internal fun jointlyRefinedGeometry(
    image: LumaImage,
    geometry: GridGeometry,
    profile: SamplingProfile,
    stopped: () -> Boolean,
): GridGeometry? {
    val refined = JointPatternRefiner.refine(image, geometry,
        Version.getVersionForNumber(geometry.version).alignmentPatternCenters, profile.inverted, stopped,
        cornerReferences = cornerReferences(image, geometry, profile, stopped))?.geometry
        ?: return null
    if (stopped()) return null
    val before = geometryRankingUnknownCount(image, geometry, profile, stopped)
    val after = geometryRankingUnknownCount(image, refined, profile, stopped)
    return refined.takeIf { !stopped() && after <= before }
}

/**
 * Curved [candidates] in order of [unknown] cells after the joint fit of the first one. Without candidates the fit
 * starts from the flat [base] instead. Otherwise that fit competes too, and comes first when it leaves fewer unknown
 * cells than all of them: a poor curved candidate must not hide it.
 */
internal fun jointlyRefinedCandidates(candidates: List<GridGeometry>, base: GridGeometry,
    unknown: (GridGeometry) -> Int, refine: (GridGeometry) -> GridGeometry?): List<GridGeometry> {
    if (candidates.isEmpty()) return listOfNotNull(refine(base))
    val fitted = refine(candidates.first())
    val curved = (listOf(fitted ?: candidates.first()) + candidates.drop(1)).distinct()
    val flat = refine(base) ?: return curved
    val count = unknown(flat)
    // Only the first grid counts as fitted, so the other candidates keep their unfitted form.
    return if (curved.all { count < unknown(it) }) (listOf(flat) + candidates).distinct() else curved
}
