package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/** Synthetic image regressions for timing phase ambiguity and global image polarity. */
class CurvedTimingPolarityTest {
    /** The default follows the free heap, which other tests in the same process change. */
    private val contourBytes = CurvedFinderContours.DEFAULT_WORKING_BYTES
    private val text="Joint surface study 0123456789"
    private val encoded=Encoder.encode(text,ErrorCorrectionLevel.M,mapOf(EncodeHintType.QR_VERSION to 4,
        EncodeHintType.QR_MASK_PATTERN to 2)).matrix
    private val n=encoded.width
    private val last=n-1.0
    private val pitch=6.0
    private val size=280
    private val logical=listOf(PointD(0.0,0.0),PointD(last,0.0),PointD(last,last),PointD(0.0,last))
    private val quad=ImageQuad(PointD(37.0,35.0),PointD(235.0,42.0),PointD(224.0,237.0),PointD(31.0,225.0))
    private val projective=Homography.fromCorrespondences(logical,quad.asList())
    private val inverse=projective.inverse()
    private data class Shape(val name: String,val amplitude: Double)
    private val shapes=listOf(Shape("flat",0.0),Shape("sine",1.4),Shape("sine",2.8),
        Shape("bowl",1.4),Shape("cross",1.4),Shape("double",1.4))
    private fun dy(shape: Shape,x: Double): Double = shape.amplitude*when(shape.name) {
        "bowl" -> 4*(x/last)*(1-x/last)
        "double" -> sin(2*PI*x/last)
        else -> sin(PI*x/last)
    }
    private fun dx(shape: Shape,y: Double)=if(shape.name=="cross") .45*shape.amplitude*sin(PI*y/last) else 0.0
    private fun truth(shape: Shape,x: Double,y: Double): PointD {
        val u=x+dx(shape,y)
        return projective.map(u,y+dy(shape,u))
    }
    private fun render(shape: Shape,damage: String): LumaImage {
        // Supersampling avoids locking the fixture to the optimizer's bilinear interpolator.
        val pixels=IntArray(size*size) { index ->
            var sum=0.0
            for(sy in 0..1) for(sx in 0..1) {
                val p=inverse.map(index%size+(sx-.5)*.5,index/size+(sy-.5)*.5)
                val y=p.y-dy(shape,p.x); val x=p.x-dx(shape,y)
                val mx=floor(x+.5).toInt(); val my=floor(y+.5).toInt()
                val inside=mx in 0 until n && my in 0 until n
                val timingDamage=(my==6 && mx in 10..22) || (mx==6 && my in 10..22)
                val value=if(damage=="timing-erased" && timingDamage) 128
                    else if(damage=="timing-phase-flip" && timingDamage) {
                        if(encoded[mx,my].toInt()==1) 235 else 20
                    }
                    else if(damage=="missing-finder" && mx>=n-8 && mx<n && my in 0..7) 128
                    else if(inside && encoded[mx,my].toInt()==1) 20 else 235
                sum+=value
            }
            (sum/4).roundToInt()
        }
        if(damage!="blur-noise") return LumaImage(size,size,pixels)
        val blurred=IntArray(pixels.size) { index ->
            val x=index%size; val y=index/size
            var sum=0
            for(j in -1..1) for(i in -1..1) sum+=pixels[(y+j).coerceIn(0,size-1)*size+(x+i).coerceIn(0,size-1)]
            val noise=((index.toLong()*1103515245+12345) ushr 16).toInt().and(15)-7
            (sum/9+noise).coerceIn(0,255)
        }
        return LumaImage(size,size,blurred)
    }
    private fun seed(shift: Double): GridGeometry {
        val offsets=listOf(PointD(.8,-.4),PointD(-.5,.7),PointD(.4,-.8),PointD(-.7,-.3))
        val p=quad.asList().mapIndexed { i,v -> v+offsets[i]*(shift*pitch) }
        return GridGeometry(4,FinderRole.TOP_LEFT,55.0,55.0,pitch,0.0,
            ImageQuad(p[0],p[1],p[2],p[3]),GeometryModel.MANUAL_PROJECTIVE).reanchored()
    }
    @Test fun locallyReversedTimingDoesNotBecomeAOneModuleShift() {
        for(shape in listOf(shapes[1],shapes[3],shapes[5])) for(inverted in listOf(false,true)) {
            val normal=render(shape,"timing-phase-flip")
            val image=if(inverted) LumaImage(size,size,IntArray(size*size) { 255-normal.pixels[it] }) else normal
            val base=seed(0.0)
            val profile=SamplingProfile(PreprocessSettings(version=4,manualQuad=base.imageQuad,
                distortionCorrection=true,blackMax=80,whiteMin=175),inverted)
            val lm=projectivePatternHypothesis(image,profile,
                listOf(GeometryHypothesis(emptyList(),base,quickGeometryScore(image,base,profile)))) { false }?.geometry ?: base
            val candidates=CurvedGridDetector(image,profile).candidates(lm)
            assertTrue("Finder/alignment candidates must remain available",candidates.isNotEmpty())
            val falseAnchors=candidates.flatMap { g ->
                val planar=g.copy(model=GeometryModel.PROJECTIVE,warp=null)
                g.warp!!.landmarks.filter { it.smoothing==1e-3 }.filter { a ->
                    val x=a.position.x*last; val y=a.position.y*last
                    (planar.moduleToImage(x,y)+a.displacement).distanceTo(truth(shape,x,y))>pitch*.5
                }
            }
            assertTrue("Locally reversed timing must not create shifted anchors: ${shape.name}, inverted=$inverted, count=${falseAnchors.size}",falseAnchors.isEmpty())
        }
    }

    @Test fun automaticRecoveryReachesRefinedCurvesWithoutSavingTemporaryOptions() {
        val image = render(shapes[4], "blur-noise")
        val base = seed(0.0)
        val saved = PreprocessSettings(version = 4, manualQuad = base.imageQuad,
            lmCorrectionEnabled = false, blackMax = 80, whiteMin = 175, photographicSource = true,
            automaticThresholds = true)
        val profile = SamplingProfile(saved, false)
        val curves = CurvedGridDetector(image, profile).candidates(base)
        assertTrue(curves.size > 2)
        val firstMatrix = MatrixSampler(image, profile).sample(curves.first()).first
        assertTrue(RecoveryEngine().recoverWithDiagnostics(firstMatrix, maxKnownDataEccMismatches = 40,
            executionPolicy = RecoveryExecutionPolicy.AUTOMATIC_BASIC).candidates.isEmpty())
        val progressive = CurvedGridDetector(image, profile, maxContourWorkingBytes = 0)
        var evaluated = 0
        val found = progressive.progressiveCandidates(base).firstOrNull { candidate ->
            evaluated++
            RecoveryEngine().recoverWithDiagnostics(MatrixSampler(image, profile).sample(candidate).first,
            maxKnownDataEccMismatches = 40, executionPolicy = RecoveryExecutionPolicy.AUTOMATIC_BASIC)
            .candidates.any { it.text == text }
        }
        assertNotNull("Patch-based correction must reach a usable candidate before contour extraction", found)
        assertFalse(progressive.contourMemoryLimited)
        assertTrue(evaluated < curves.size)
        val result = QuickAutoRecovery().run(image, saved, AutomaticScanBudget(clockMillis = { 0L }, trace = AutomaticScanTrace()))
        assertEquals(text, result.selected?.text)
        assertTrue(result.diagnosticReport!!.contains("CURVE_GENERATION: CANDIDATE"))
        assertTrue(result.diagnosticReport.contains("CURVE_RANKING:"))
        assertTrue(result.diagnosticReport.contains("curved=true"))
        assertTrue(result.recovery.testedHypotheses.any { it.geometry.warp != null })
        assertFalse(saved.lmCorrectionEnabled)
        assertFalse(saved.distortionCorrection)
    }

    @Test fun progressiveOrderingKeepsDetailedCandidatesAndStopsBeforeUnusedContourWork() {
        for (inverted in listOf(false, true)) {
            val normal = render(shapes[4], "blur-noise")
            val image = if (inverted) LumaImage(size, size, IntArray(size * size) { 255 - normal.pixels[it] }) else normal
            val profile = SamplingProfile(PreprocessSettings(version = 4, automaticThresholds = true), inverted)
            val base = seed(0.0)
            val detailed = CurvedGridDetector(image, profile, maxContourWorkingBytes = contourBytes).candidates(base)
            val uncached = CurvedGridDetector(image, profile, cachePatternSamples = false, maxContourWorkingBytes = contourBytes).candidates(base)
            assertEquals("Cached image matching must preserve every landmark exactly", uncached, detailed)
            val progressive = CurvedGridDetector(image, profile, maxContourWorkingBytes = contourBytes).progressiveCandidates(base).toList()
            assertEquals(detailed.toSet(), progressive.toSet())
            val aligned = progressive.first().warp!!.landmarks
            val timed = progressive[1].warp!!.landmarks
            assertTrue("The first fit uses finder/alignment observations", aligned.none { it.smoothing == 1e-3 })
            assertTrue("Refine the aligned fit before trying the finder-only fallback", timed.containsAll(aligned))
            assertTrue("The next candidate must add timing observations", timed.any { it.smoothing == 1e-3 })
            assertEquals(detailed.take(1), CurvedGridDetector(image, profile, maxContourWorkingBytes = contourBytes).candidates(base, maxCandidates = 1))
            var stop = false
            val detector = CurvedGridDetector(image, profile, stopRequested = { stop }, maxContourWorkingBytes = 0)
            val iterator = detector.progressiveCandidates(base).iterator()
            assertTrue(iterator.hasNext())
            iterator.next()
            stop = true
            assertFalse(iterator.hasNext())
            assertFalse(detector.contourMemoryLimited)
        }
    }

    @Test fun unambiguousTimingStillImprovesCurvedSamplingInEitherImagePolarity() {
        val shape=shapes[4]
        for(inverted in listOf(false,true)) {
            val normal=render(shape,"blur-noise")
            val image=if(inverted) LumaImage(size,size,IntArray(size*size) { 255-normal.pixels[it] }) else normal
            val base=seed(0.0)
            val profile=SamplingProfile(PreprocessSettings(version=4,manualQuad=base.imageQuad,
                distortionCorrection=true,blackMax=80,whiteMin=175),inverted)
            val lm=projectivePatternHypothesis(image,profile,
                listOf(GeometryHypothesis(emptyList(),base,quickGeometryScore(image,base,profile)))) { false }?.geometry ?: base
            val candidates=CurvedGridDetector(image,profile).candidates(lm)
            val selected=candidates.minBy { quickGeometryScore(image,it,profile) }
            assertTrue("Useful timing observations must remain available",selected.warp!!.landmarks.any { it.smoothing==1e-3 })
            val recovered=RecoveryEngine().recover(MatrixSampler(image,profile).sample(selected).first,
                listDecodingBudget=ListDecodingBudget(0)).filter { it.payloadParsed }
            assertEquals("The exact payload must remain first",text,
                recovered.minWithOrNull(recoveryCandidateComparator)?.text)
        }
    }

    @Test fun jointReplacementRejectsMoreUnknownsDespiteImprovedPatternResiduals() {
        var rejected = 0
        var accepted = 0
        for (inverted in listOf(false, true)) {
            val normal = render(shapes[1], "blur-noise")
            val image = if (inverted) LumaImage(size, size, IntArray(size * size) { 255 - normal.pixels[it] }) else normal
            val base = seed(0.0)
            val profile = SamplingProfile(PreprocessSettings(version = 4, manualQuad = base.imageQuad,
                distortionCorrection = true, automaticThresholds = true), inverted)
            for (candidate in CurvedGridDetector(image, profile).candidates(base)) {
                val fit = JointPatternRefiner.refine(image, candidate, intArrayOf(6, 26), inverted) ?: continue
                assertTrue(fit.residualSumSquares < fit.initialResidualSumSquares)
                val before = geometryRankingUnknownCount(image, candidate, profile) { false }
                val after = geometryRankingUnknownCount(image, fit.geometry, profile) { false }
                val selected = jointlyRefinedGeometry(image, candidate, profile) { false }
                if (after > before) {
                    rejected++
                    assertNull("Unknowns increased from $before to $after", selected)
                } else {
                    accepted++
                    assertEquals(fit.geometry, selected)
                }
            }
        }
        assertTrue("The synthetic fixture must exercise rejection", rejected > 0)
        assertTrue("The synthetic fixture must retain useful refinements", accepted > 0)
    }

    @Test fun convergedJointFitImprovesTheSameImageResidualsInEitherPolarity() {
        for (inverted in listOf(false, true)) {
            val normal = render(shapes[1], "blur-noise")
            val image = if (inverted) LumaImage(size, size, IntArray(size * size) { 255 - normal.pixels[it] }) else normal
            val base = seed(0.0)
            val profile = SamplingProfile(PreprocessSettings(version = 4, manualQuad = base.imageQuad,
                distortionCorrection = true, blackMax = 80, whiteMin = 175), inverted)
            val lm = projectivePatternHypothesis(image, profile,
                listOf(GeometryHypothesis(emptyList(), base, quickGeometryScore(image, base, profile)))) { false }?.geometry ?: base
            val initial = CurvedGridDetector(image, profile).candidates(lm).minByOrNull {
                quickGeometryScore(image, it, profile)
            } ?: lm
            val result = JointPatternRefiner.refine(image, initial, intArrayOf(6, 26), inverted)
            assertNotNull("A supported curved image must converge: inverted=$inverted", result)
            result!!
            val state = io.github.earthdiver.qrrepair.DistortionPreviewState()
            val input = io.github.earthdiver.qrrepair.DistortionPreviewState.Input(image, lm, profile)
            val original = state.calculate(state.request(input)!!).candidates
            val replacement = state.calculate(state.request(input.copy(jointRefinement = true))!!).candidates
            fun unknown(geometry: GridGeometry) = geometryRankingUnknownCount(image, geometry, profile) { false }
            fun error(geometry: GridGeometry) = (0..32).maxOf { y -> (0..32).maxOf { x ->
                geometry.moduleToImage(x.toDouble(), y.toDouble()).distanceTo(truth(shapes[1], x.toDouble(), y.toDouble())) } } / pitch
            // The fit that starts from the LM grid is accurate here, so the first candidate must be at least as clear.
            val fromLm = requireNotNull(jointlyRefinedGeometry(image, lm, profile) { false })
            assertTrue(error(fromLm) < .5)
            assertEquals(jointlyRefinedCandidates(original, lm, ::unknown) { jointlyRefinedGeometry(image, it, profile) { false } }, replacement)
            assertTrue(unknown(replacement.first()) <= unknown(fromLm))
            assertTrue(error(replacement.first()) < .5)
            assertTrue(result.residualSumSquares < result.initialResidualSumSquares)
            assertTrue(result.geometry.hasUsableWarp())
            assertEquals(initial.version, result.geometry.version)
            assertEquals(initial.role, result.geometry.role)
            val recovered = RecoveryEngine().recover(MatrixSampler(image, profile).sample(result.geometry).first,
                listDecodingBudget = ListDecodingBudget(0)).filter { it.payloadParsed }
            assertEquals(text, recovered.minWithOrNull(recoveryCandidateComparator)?.text)
            assertNull(JointPatternRefiner.refine(image, initial, intArrayOf(6, 26), inverted,
                maxIterationsPerScale = 1))
            var checks = 0
            assertNull(JointPatternRefiner.refine(image, initial, intArrayOf(6, 26), inverted,
                stopped = { ++checks > 20 }))
            assertTrue(checks > 20)
        }
    }

    @Test fun userPlacedBottomRightAnchorsEveryCorrection() {
        for (inverted in listOf(false, true)) {
            val normal = render(shapes[1], "blur-noise")
            val image = if (inverted) LumaImage(size, size, IntArray(size * size) { 255 - normal.pixels[it] }) else normal
            val target = truth(shapes[1], last, last)
            val base = seed(0.4).let { it.copy(imageQuad = it.imageQuad!!.copy(bottomRight = target)).reanchored() }
            val plain = SamplingProfile(PreprocessSettings(version = 4, manualQuad = base.imageQuad,
                distortionCorrection = true, blackMax = 80, whiteMin = 175), inverted)
            val profile = plain.copy(settings = plain.settings.copy(manualCorners = mapOf(2 to target)))
            fun distance(geometry: GridGeometry) = geometry.moduleToImage(last, last).distanceTo(target) / pitch
            fun lm(p: SamplingProfile) = projectivePatternHypothesis(image, p,
                listOf(GeometryHypothesis(emptyList(), base, quickGeometryScore(image, base, p)))) { false }?.geometry
            val anchored = requireNotNull(lm(profile))
            assertTrue(distance(anchored) < .15)
            val curves = CurvedGridDetector(image, profile, trackDeformation = false).candidates(anchored)
            assertTrue(curves.isNotEmpty())
            assertTrue(curves.all { distance(it) < .05 })
            // Grids followed in the image need not pass through the placed corner. The preferred grid still does so,
            // because the corner was placed where the image shows it.
            val all = CurvedGridDetector(image, profile).candidates(anchored)
            assertEquals(curves, all.take(curves.size))
            assertTrue(distance(all.minBy { geometryRankingUnknownCount(image, it, profile) { false } }) < .05)
            val joint = JointPatternRefiner.refine(image, curves.first(), intArrayOf(6, 26), inverted,
                cornerReferences = mapOf(2 to target))
            joint?.let { assertTrue(distance(it.geometry) < .15) }
            val recovered = RecoveryEngine().recover(MatrixSampler(image, profile).sample(curves.minBy {
                quickGeometryScore(image, it, profile) }).first, listDecodingBudget = ListDecodingBudget(0))
            assertTrue(recovered.any { it.payloadParsed && it.text == text })
        }
    }

    /** Replaces one Finder and its separator with unrelated dark and light blocks. */
    private fun scrambled(image: LumaImage, corner: Int): LumaImage {
        val pixels = image.pixels.copyOf()
        for (i in pixels.indices) {
            val p = inverse.map((i % size).toDouble(), (i / size).toDouble())
            val x = if (corner == 1) last - p.x else p.x
            val y = if (corner == 3) last - p.y else p.y
            if (x < 7.5 && y < 7.5) {
                val block = floor((x + 2) / 1.7).toInt() * 31 + floor((y + 2) / 1.7).toInt() * 17
                pixels[i] = if ((block * 2654435761L ushr 7) and 1L == 0L) 20 else 235
            }
        }
        return LumaImage(size, size, pixels)
    }

    @Test fun placedCornerReplacesOnlyAFinderThatCannotBeMeasured() {
        for (corner in listOf(0, 1, 3)) for (damage in listOf("scrambled", "erased")) {
            val clean = render(shapes[0], "blur-noise")
            val image = if (damage == "scrambled") scrambled(clean, corner) else scrambled(clean, corner).let { damaged ->
                LumaImage(size, size, IntArray(size * size) { if (damaged.pixels[it] != clean.pixels[it] || run {
                    val p = inverse.map((it % size).toDouble(), (it / size).toDouble())
                    (if (corner == 1) last - p.x else p.x) < 7.5 && (if (corner == 3) last - p.y else p.y) < 7.5
                }) 128 else clean.pixels[it] })
            }
            val base = seed(0.0)
            val target = quad.asList()[corner]
            val plain = SamplingProfile(PreprocessSettings(version = 4, manualQuad = base.imageQuad,
                distortionCorrection = true, blackMax = 80, whiteMin = 175), false)
            val placed = plain.copy(settings = plain.settings.copy(manualCorners = mapOf(corner to target)))
            assertEquals(mapOf(corner to target), cornerReferences(image, base, placed) { false })
            fun distance(geometry: GridGeometry) = geometry.moduleToImage(logical[corner].x, logical[corner].y).distanceTo(target) / pitch
            val lm = projectivePatternHypothesis(image, placed,
                listOf(GeometryHypothesis(emptyList(), base, quickGeometryScore(image, base, placed)))) { false }?.geometry
            if (lm != null) assertTrue("$damage $corner lm=${distance(lm)}", distance(lm) < .15)
            // All three Finders are otherwise required, so the placement also makes curved candidates available.
            assertTrue(CurvedGridDetector(image, plain, trackDeformation = false).candidates(base).isEmpty())
            val curves = CurvedGridDetector(image, placed).candidates(lm ?: base)
            assertTrue("$damage $corner has no curves", curves.isNotEmpty())
            assertTrue("$damage $corner curves=${curves.map(::distance)}", curves.all { distance(it) < .15 })
        }
    }

    @Test fun readableFinderOverridesAMisplacedCorner() {
        for (inverted in listOf(false, true)) for (corner in listOf(0, 1, 3)) for (offset in listOf(1.0, 3.0)) {
            val normal = render(shapes[0], "blur-noise")
            val image = if (inverted) LumaImage(size, size, IntArray(size * size) { 255 - normal.pixels[it] }) else normal
            val truth = quad.asList()[corner]
            val wrong = truth + PointD(offset * pitch, -offset * pitch) * .7
            val base = seed(0.0).let { it.copy(imageQuad = it.imageQuad!!.withCorner(corner, wrong)).reanchored() }
            val profile = SamplingProfile(PreprocessSettings(version = 4, manualQuad = base.imageQuad,
                manualCorners = mapOf(corner to wrong), blackMax = 80, whiteMin = 175), inverted)
            assertTrue("corner=$corner offset=$offset", cornerReferences(image, base, profile) { false }.isEmpty())
            if (offset == 1.0) {
                val lm = projectivePatternHypothesis(image, profile,
                    listOf(GeometryHypothesis(emptyList(), base, quickGeometryScore(image, base, profile)))) { false }!!.geometry
                assertTrue(lm.moduleCenterQuad().asList()[corner].distanceTo(truth) / pitch < .15)
            }
        }
    }

    @Test fun placedCornerJoinsUsableLocalMeasurementsAndOtherwiseStandsAlone() {
        val clean = render(shapes[0], "blur-noise")
        // Reversing the outer quadrant hides the whole Finder pattern but leaves three local patches readable.
        val partial = LumaImage(size, size, IntArray(size * size) { i ->
            val p = inverse.map((i % size).toDouble(), (i / size).toDouble())
            if (p.x < 2.5 && p.y < 2.5) (if (clean.pixels[i] > 128) 20 else 235) else clean.pixels[i]
        })
        val base = seed(0.0)
        val profile = SamplingProfile(PreprocessSettings(version = 4, manualQuad = base.imageQuad,
            manualCorners = mapOf(0 to quad.topLeft), distortionCorrection = true, blackMax = 80, whiteMin = 175), false)
        val corner = PointD(0.0, 0.0)
        val patches = setOf(PointD(5.0, 1.0), PointD(5.0, 5.0), PointD(1.0, 5.0))
        for ((image, expected) in listOf(partial to patches + corner, scrambled(clean, 0) to setOf(corner))) {
            assertEquals(setOf(0), cornerReferences(image, base, profile) { false }.keys)
            val candidates = CurvedGridDetector(image, profile, maxContourWorkingBytes = 0).candidates(base)
            assertTrue(candidates.isNotEmpty())
            for (candidate in candidates) {
                val landmarks = candidate.warp!!.landmarks.map { PointD(Math.rint(it.position.x * last), Math.rint(it.position.y * last)) }
                assertEquals(expected, landmarks.filter { it.x < 8 && it.y < 8 }.toSet())
                assertTrue(candidate.moduleToImage(0.0, 0.0).distanceTo(quad.topLeft) / pitch < .05)
            }
        }
    }

    @Test fun finderSearchPastTheHorizonOfASteepGridKeepsThePlacedCorners() {
        // The grid narrows so strongly that its vanishing line lies exactly on searched positions outside it.
        val steep = ImageQuad(PointD(20.0, 20.0), PointD(620.0, 20.0), PointD(120.0, 620.0), PointD(20.0, 620.0))
        val base = GridGeometry(1, FinderRole.TOP_LEFT, 20.0, 20.0, 30.0, 0.0, steep, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        val corners = steep.asList().withIndex().associate { it.index to it.value }
        val profile = SamplingProfile(PreprocessSettings(version = 1, manualQuad = steep, manualCorners = corners,
            distortionCorrection = true), false)
        val image = LumaImage(640, 640, IntArray(640 * 640) { 128 })
        assertEquals(corners, cornerReferences(image, base, profile) { false })
        assertNull(projectivePatternHypothesis(image, profile,
            listOf(GeometryHypothesis(emptyList(), base, quickGeometryScore(image, base, profile)))) { false })
    }
}
