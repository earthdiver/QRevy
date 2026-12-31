package io.github.earthdiver.qrrepair.core

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Symbols with random data cells that bend, fold or lift away from the Finders. */
class CellTrackerTest {
    private class Scene(val image: LumaImage, val finders: GridGeometry, val position: (Double, Double) -> PointD)

    private fun alignment(version: Int) = when (version) { 1 -> intArrayOf(); in 2..6 -> intArrayOf(6, 4 * version + 10)
        else -> { val count = version / 7 + 2; val step = if (version == 32) 26 else (version * 4 + count * 2 + 1) / (count * 2 - 2) * 2
            (listOf(6) + (count - 2 downTo 0).map { 4 * version + 10 - it * step }).toIntArray() } }

    /** Only the bottom-right area lifts. */
    private fun corner(size: Double): (Double, Double) -> PointD = { u, v -> PointD(size, -.6 * size) * (max(0.0, u) * max(0.0, u) * max(0.0, v) * max(0.0, v)) }
    /** Flat up to a diagonal line and tilted behind it. */
    private fun fold(slope: Double, cells: Int): (Double, Double) -> PointD = { u, v -> PointD(slope, slope * .7) * (max(0.0, (u + v) / 2 - .62) * cells) }

    /** [shift] gives the displacement in modules at (u, v), which run from 0 to 1 across the symbol. */
    private fun scene(version: Int, inverted: Boolean = false, pitch: Double = 7.0, blur: Double = 0.0, light: (Int, Int) -> Boolean = { _, _ -> false },
        shift: (Double, Double) -> PointD): Scene {
        val n = 17 + 4 * version; val random = Random(version); val margin = 7; val side = ((n + 2 * margin) * pitch).roundToInt()
        val template = UniformRegionDetector.fixedPatternTemplate(n, alignment(version))
        val dark = BooleanArray(n * n) { when (template[it]) { UniformRegionDetector.DARK -> true; UniformRegionDetector.LIGHT -> false
            else -> random.nextBoolean() && !light(it % n, it / n) } }
        fun moved(x: Double, y: Double) = shift((x + .5) / n, (y + .5) / n)
        fun position(x: Double, y: Double) = moved(x, y).let { PointD((x + it.x + margin + .5) * pitch - .5, (y + it.y + margin + .5) * pitch - .5) }
        fun isDark(px: Double, py: Double): Boolean {
            val tx = (px + .5) / pitch - margin - .5; val ty = (py + .5) / pitch - margin - .5; var x = tx; var y = ty
            repeat(20) { val s = moved(x, y); x = tx - s.x; y = ty - s.y }
            val mx = floor(x + .5).toInt(); val my = floor(y + .5).toInt()
            return mx in 0 until n && my in 0 until n && dark[my * n + mx]
        }
        var tones = FloatArray(side * side) { i -> 200f - 35f * listOf(-.25, .25).sumOf { dy -> listOf(-.25, .25).count { dx -> isDark(i % side + dx, i / side + dy) } } }
        if (blur > 0) {
            val r = ceil(blur * pitch * 3).toInt(); val k = DoubleArray(2 * r + 1) { exp(-(it - r.toDouble()) * (it - r) / (2 * blur * blur * pitch * pitch)) }; val sum = k.sum()
            // Each pass blurs the rows and turns the image, so two passes restore the orientation.
            repeat(2) { val from = tones; tones = FloatArray(side * side) { i -> ((-r..r).sumOf { d -> k[d + r] * from[i % side * side + (i / side + d).coerceIn(0, side - 1)] } / sum).toFloat() } }
        }
        val noise = Random(7)
        val image = LumaImage(side, side, IntArray(side * side) { val value = (tones[it].roundToInt() + noise.nextInt(-6, 7)).coerceIn(0, 255); if (inverted) 255 - value else value })
        // The start knows the three Finders only.
        val last = n - 1.0; val modules = DeformationTracker.finderModules(n)
        val flat = FinderCornerFit.leastSquares(modules, modules.map { position(it.x, it.y) })!!
        val quad = ImageQuad(flat.map(0.0, 0.0), flat.map(last, 0.0), flat.map(last, last), flat.map(0.0, last))
        return Scene(image, GridGeometry(version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored(), ::position)
    }

    /** The starting grid with its bottom-right corner moved to [corner]. */
    private fun GridGeometry.withBentCorner(corner: PointD): GridGeometry {
        val last = dimension - 1.0; val modules = DeformationTracker.finderModules(dimension)
        return copy(model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp(modules.map { WarpLandmark(PointD(it.x / last, it.y / last), PointD(0.0, 0.0)) } +
            WarpLandmark(PointD(1.0, 1.0), corner - moduleToImage(last, last)))).reanchored()
    }
    private fun track(scene: Scene, inverted: Boolean = false, start: GridGeometry = scene.finders, stopped: () -> Boolean = { false }) =
        CellTracker(scene.image, inverted, stopped).track(start, alignment(start.version))
    private fun errors(scene: Scene, result: CellTracker.Result, pitch: Double = 7.0) = result.cells.map { (cell, point) -> point.distanceTo(scene.position(cell.x, cell.y)) / pitch }
    private fun check(label: String, scene: Scene, result: CellTracker.Result?, share: Double = .95, limit: Double = .35) {
        assertNotNull(result, label); val errors = errors(scene, result)
        assertTrue(result.share >= share, "$label share=${result.share}")
        assertTrue(errors.max() < limit, "$label error=${errors.max()}")
    }

    @Test fun cellsFollowALiftedCorner() {
        for (version in listOf(1, 3, 7)) for (inverted in listOf(false, true)) {
            val scene = scene(version, inverted, shift = corner(2.5)); val last = scene.finders.dimension - 1.0
            assertTrue(scene.finders.moduleToImage(last, last).distanceTo(scene.position(last, last)) > 1.2 * 7, "version=$version")
            val result = track(scene, inverted); check("version=$version inverted=$inverted", scene, result)
            assertTrue(result!!.cells.any { it.first.x + it.first.y >= 2 * last - 2 }, "version=$version inverted=$inverted")
        }
    }

    @Test fun cellsFollowAFold() {
        for (version in listOf(3, 7)) { val n = 17 + 4 * version; val scene = scene(version, shift = fold(.2, n)); check("version=$version", scene, track(scene)) }
    }

    @Test fun largeSymbolsAreFollowed() {
        // Far more bending than one smooth formula of low degree describes.
        val scene = scene(20, pitch = 5.0) { u, v -> PointD(1.2 * sin(3 * PI * v) * u, 1.2 * sin(3 * PI * u) * v) }
        val result = track(scene); assertNotNull(result)
        assertTrue(result.share > .95, "share=${result.share}")
        assertTrue(errors(scene, result, 5.0).max() < .35, "error=${errors(scene, result, 5.0).max()}")
    }

    @Test fun blurDoesNotPullCellsAside() {
        for (version in listOf(2, 5)) { val scene = scene(version, blur = .5, shift = corner(1.0)); check("version=$version", scene, track(scene), share = .9) }
    }

    @Test fun lightCellsAlongTheEdgesDoNotAttractTheGrid() {
        // The last three columns and rows are light near the corner, so only the cells further inside show where they are.
        for (version in listOf(2, 3, 5)) for (size in listOf(0.0, 1.0)) {
            val n = 17 + 4 * version; val scene = scene(version, light = { x, y -> (x >= n - 3 && y >= n - 9) || (y >= n - 3 && x >= n - 9) }, shift = corner(size))
            check("version=$version size=$size", scene, track(scene), share = .8, limit = .5)
        }
    }

    @Test fun aCornerThatIsOffByOneCellDoesNoHarm() {
        for (version in listOf(1, 3, 5)) {
            val scene = scene(version, shift = corner(1.5)); val last = scene.finders.dimension - 1.0
            for (at in listOf(last, last + 1)) {
                val start = scene.finders.withBentCorner(scene.position(at, at))
                check("version=$version corner=$at", scene, track(scene, start = start))
            }
        }
    }

    /** The scene cut to the given numbers of cells beyond the right and bottom edges; negative numbers cut into the symbol. */
    private fun Scene.cut(right: Double, bottom: Double): Scene {
        val n = finders.dimension; val width = ((n + 7 + right) * 7).roundToInt(); val height = ((n + 7 + bottom) * 7).roundToInt()
        return Scene(LumaImage(width, height, IntArray(width * height) { image.luma(it % width, it / width) }), finders, position)
    }

    @Test fun nothingIsConcludedFromOutsideTheImage() {
        for (version in listOf(2, 5)) for (inverted in listOf(false, true)) for (blur in listOf(0.0, .5)) {
            val scene = scene(version, inverted, blur = blur, shift = corner(1.0))
            // Without a margin the cells at the edges are still followed, and without the last cells the others stay in place.
            for ((right, bottom, share) in listOf(Triple(1.0, 1.0, .9), Triple(-2.0, 3.0, .6), Triple(3.0, -4.0, .6)))
                check("version=$version inverted=$inverted blur=$blur right=$right bottom=$bottom", scene.cut(right, bottom), track(scene.cut(right, bottom), inverted), share)
        }
    }

    @Test fun invertedImagesGiveTheSameCells() {
        for (version in listOf(1, 3, 7)) for (blur in listOf(0.0, .5)) {
            val scene = scene(version, blur = blur, shift = fold(.15, 17 + 4 * version)).cut(1.0, 3.0)
            val inverted = Scene(LumaImage(scene.image.width, scene.image.height, IntArray(scene.image.pixels.size) { 255 - scene.image.pixels[it] }), scene.finders, scene.position)
            val expected = assertNotNull(track(scene)); val result = assertNotNull(track(inverted, inverted = true))
            assertEquals(expected.share, result.share); assertEquals(expected.cells, result.cells, "version=$version blur=$blur")
        }
    }

    @Test fun cellsBehindAWideGapAreNotGuessed() {
        // Nobody can count the covered cells, so a corner that is off by one cell must not place the area behind them.
        val open = scene(7, shift = corner(1.0)); val last = open.finders.dimension - 1.0; val width = open.image.width
        val pixels = IntArray(open.image.pixels.size) { i -> val x = (i % width + .5) / 7 - 7.5; val y = (i / width + .5) / 7 - 7.5
            if ((y > 13 && y < 28 && x > 8) || (x > 13 && x < 28 && y > 8)) 128 else open.image.pixels[i] }
        val scene = Scene(LumaImage(width, open.image.height, pixels), open.finders, open.position)
        for (at in listOf(last - 1, last, last + 1)) {
            val result = track(scene, start = scene.finders.withBentCorner(scene.position(at, at))) ?: continue
            assertTrue(result.cells.none { (cell, _) -> cell.x > 28 && cell.y > 28 }, "corner=$at")
            assertTrue(errors(scene, result).max() < .5, "corner=$at error=${errors(scene, result).max()}")
        }
    }

    /** What hides a Finder: an even tone, dark and light blocks, or an even tone over its outer half only. */
    private enum class Cover { EVEN, BLOCKS, OUTER_HALF }

    /** The scene with the [hidden] Finders covered, and a start that fits at the others but is off by [shift] modules there. */
    private fun Scene.hiding(hidden: Set<FinderRole>, shift: PointD, cover: Cover = Cover.EVEN): Scene {
        val n = finders.dimension; val last = n - 1.0; val width = image.width
        val pixels = IntArray(image.pixels.size) { i -> val x = (i % width + .5) / 7 - 7; val y = (i / width + .5) / 7 - 7
            val left = x > -1.5 && x < 8; val top = y > -1.5 && y < 8; val right = x > n - 8 && x < n + 1.5; val bottom = y > n - 8 && y < n + 1.5
            val role = if (left && top) FinderRole.TOP_LEFT else if (right && top) FinderRole.TOP_RIGHT else if (left && bottom) FinderRole.BOTTOM_LEFT else null
            if (role !in hidden) image.pixels[i] else when (cover) {
                Cover.EVEN -> 128
                Cover.BLOCKS -> if ((floor(x / 1.7).toInt() * 31 + floor(y / 1.7).toInt() * 17) * 2654435761L ushr 7 and 1L == 0L) 60 else 200
                Cover.OUTER_HALF -> if (if (role == FinderRole.BOTTOM_LEFT) y > n - 3.5 else if (role == FinderRole.TOP_RIGHT) x > n - 3.5 else x < 3.5) 128 else image.pixels[i]
            } }
        fun corner(role: FinderRole?, x: Double, y: Double) = finders.moduleToImage(x, y) + if (role in hidden) shift * 7.0 else PointD(0.0, 0.0)
        val quad = ImageQuad(corner(FinderRole.TOP_LEFT, 0.0, 0.0), corner(FinderRole.TOP_RIGHT, last, 0.0), corner(null, last, last), corner(FinderRole.BOTTOM_LEFT, 0.0, last))
        val base = finders.copy(imageQuad = quad).reanchored()
        val start = base.copy(model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp(DeformationTracker.finderModules(n).map { module ->
            val role = if (module.y > 7) FinderRole.BOTTOM_LEFT else if (module.x > 7) FinderRole.TOP_RIGHT else FinderRole.TOP_LEFT
            WarpLandmark(PointD(module.x / last, module.y / last), if (role in hidden) PointD(0.0, 0.0) else position(module.x, module.y) - base.moduleToImage(module.x, module.y)) })).reanchored()
        return Scene(LumaImage(width, image.height, pixels), start, position)
    }

    @Test fun aHiddenFinderIsNoStart() {
        for (role in FinderRole.entries) for (version in listOf(2, 5)) for (inverted in listOf(false, true)) for (shift in listOf(PointD(0.0, 0.0), PointD(.9, -.7), PointD(-.8, .8))) {
            val label = "hidden=$role version=$version inverted=$inverted shift=$shift"
            val scene = scene(version, inverted, shift = corner(1.0)).hiding(setOf(role), shift); val result = track(scene, inverted)
            // The cells grow from the other Finders to those around the hidden one, wherever the start expects it.
            check(label, scene, result, share = .8, limit = .5)
            assertEquals(FinderRole.entries.toSet() - role, result!!.finders, label)
        }
    }

    @Test fun aCoverWithItsOwnPatternDoesNotLeadAstray() {
        for (role in FinderRole.entries) for (version in listOf(2, 5, 15)) for (blur in listOf(0.0, .5)) for (cover in listOf(Cover.BLOCKS, Cover.OUTER_HALF)) {
            val label = "hidden=$role version=$version blur=$blur cover=$cover"; val n = 17 + 4 * version
            val scene = scene(version, blur = blur, shift = corner(1.0)).hiding(setOf(role), PointD(.9, -.7), cover)
            val result = assertNotNull(track(scene), label); assertEquals(FinderRole.entries.toSet() - role, result.finders, label)
            // Nothing shows the place of the covered cells themselves.
            val visible = result.cells.filterNot { (cell, _) -> (if (role == FinderRole.TOP_RIGHT) n - 1 - cell.x else cell.x) <= 7 && (if (role == FinderRole.BOTTOM_LEFT) n - 1 - cell.y else cell.y) <= 7 }
            check(label, scene, CellTracker.Result(visible, result.share, result.finders), share = .75, limit = .5)
        }
    }

    @Test fun aFinderThatTheImageCutsOffIsNoStart() {
        for (version in listOf(2, 5, 15)) for (cut in listOf(.5, 1.5, 3.0, 4.0)) {
            val scene = scene(version, shift = corner(1.0)); val expected = if (cut < 2) FinderRole.entries.toSet() else setOf(FinderRole.TOP_LEFT, FinderRole.TOP_RIGHT)
            val result = track(scene.cut(2.0, -cut)); check("version=$version cut=$cut", scene, result, share = .6, limit = .5)
            assertEquals(expected, result!!.finders, "version=$version cut=$cut")
        }
    }

    @Test fun oneVisibleFinderIsEnough() {
        for (role in FinderRole.entries) for (version in listOf(2, 5)) {
            val scene = scene(version, shift = corner(.5)).hiding(FinderRole.entries.toSet() - role, PointD(.5, -.5)); val result = track(scene)
            check("visible=$role version=$version", scene, result, share = .7, limit = .5)
            assertEquals(setOf(role), result!!.finders)
        }
        assertNull(track(scene(3, shift = corner(.5)).hiding(FinderRole.entries.toSet(), PointD(0.0, 0.0))))
    }

    @Test fun imagesWithoutCellsGiveNoResult() {
        val scene = scene(3) { _, _ -> PointD(0.0, 0.0) }; val size = scene.image.pixels.size; val random = Random(3)
        for (pixels in listOf(IntArray(size) { 128 }, IntArray(size) { random.nextInt(256) }))
            assertNull(track(Scene(LumaImage(scene.image.width, scene.image.height, pixels), scene.finders, scene.position)))
        assertNull(track(Scene(LumaImage(1, 1, intArrayOf(0)), scene.finders, scene.position)))
    }

    @Test fun stopsAndMemoryAreBounded() {
        val scene = scene(3, shift = corner(1.0)); var checks = 0
        assertNotNull(track(scene, stopped = { checks++; false })); val needed = checks
        for (limit in listOf(0, 1, 10, needed / 2, needed - 1)) { checks = 0; assertNull(track(scene, stopped = { ++checks > limit }), "limit=$limit") }
        // The browser allows 16 MiB for every version.
        assertTrue(CellTracker.workingBytes(177) <= 16L * 1024 * 1024)
        assertEquals((1..40).map { CellTracker.workingBytes(17 + 4 * it) }, (1..40).map { CellTracker.workingBytes(17 + 4 * it) }.sorted())
    }
}
