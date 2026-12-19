package io.github.earthdiver.qrrepair.ui

import android.graphics.Bitmap
import android.view.MotionEvent
import io.github.earthdiver.qrrepair.core.FinderRole
import io.github.earthdiver.qrrepair.core.ImageQuad
import io.github.earthdiver.qrrepair.core.Homography
import io.github.earthdiver.qrrepair.core.PointD
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
class FinderInteractionTest {
    @Test fun projectiveFinderCentersReachRefinement() {
        val bitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        try {
            val quad = ImageQuad(PointD(220.0, 20.0), PointD(420.0, 20.0), PointD(620.0, 620.0), PointD(20.0, 620.0))
            val view = PreprocessOverlayView(RuntimeEnvironment.getApplication()).apply {
                setBitmap(bitmap); setVersion(7); setImageQuad(quad); layout(0, 0, 640, 640)
            }
            val mapping = Homography.fromCorrespondences(
                listOf(PointD(0.0, 0.0), PointD(44.0, 0.0), PointD(44.0, 44.0), PointD(0.0, 44.0)), quad.asList())
            val hints = mutableListOf<FinderRole>()
            view.onFinderHintPlaced = { role, _, _, _ -> hints += role }
            view.onFinderPlacementRejected = { fail("A projective Finder center must not be rejected") }
            for ((role, module) in listOf(FinderRole.TOP_LEFT to PointD(3.0, 3.0),
                FinderRole.TOP_RIGHT to PointD(41.0, 3.0), FinderRole.BOTTOM_LEFT to PointD(3.0, 41.0))) {
                view.finderPlacementRole = role
                tap(view, mapping.map(module))
            }
            assertEquals(FinderRole.entries.toSet(), hints.toSet())
            assertEquals(quad, view.imageQuad())
        } finally { bitmap.recycle() }
    }

    @Test fun unmeasuredRolesUseProjectiveFinderCentersWithoutRotatingTheGrid() {
        val bitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        try {
            val quad = ImageQuad(PointD(20.0, 20.0), PointD(620.0, 20.0), PointD(120.0, 620.0), PointD(20.0, 620.0))
            val view = PreprocessOverlayView(RuntimeEnvironment.getApplication()).apply {
                setBitmap(bitmap); setVersion(1); layout(0, 0, 640, 640)
            }
            val mapping = Homography.fromCorrespondences(
                listOf(PointD(0.0, 0.0), PointD(20.0, 0.0), PointD(20.0, 20.0), PointD(0.0, 20.0)), quad.asList())
            repeat(3) {
                for ((role, module) in listOf(FinderRole.TOP_LEFT to PointD(3.0, 3.0),
                    FinderRole.TOP_RIGHT to PointD(17.0, 3.0), FinderRole.BOTTOM_LEFT to PointD(3.0, 17.0))) {
                    view.clearFinders(); view.setPhysicalImageQuad(quad)
                    assertEquals(PreprocessOverlayView.RoleAssignment.ASSIGNED, view.assignFinderRole(role, mapping.map(module)))
                    assertEquals(quad, view.imageQuad())
                    assertEquals(role, view.visibleFinderRole)
                    assertTrue(view.finderPoints().isEmpty())
                }
            }
        } finally { bitmap.recycle() }
    }

    @Test fun degenerateGridRejectsFinderPlacementWithoutCrashing() = withOverlay { view ->
        val line = ImageQuad(PointD(20.0, 20.0), PointD(60.0, 20.0), PointD(100.0, 20.0), PointD(140.0, 20.0))
        view.clearFinders(); view.setImageQuad(line)
        var rejections = 0
        view.onFinderPlacementRejected = { rejections++ }
        view.finderPlacementRole = FinderRole.TOP_RIGHT
        tap(view, PointD(60.0, 20.0))
        assertEquals(1, rejections)
        view.setPhysicalImageQuad(line)
        assertEquals(PreprocessOverlayView.RoleAssignment.NO_GRID, view.assignFinderRole(FinderRole.TOP_LEFT, PointD(20.0, 20.0)))
    }

    @Test fun gridPreviewAvailabilityCannotBeSetExternally() {
        assertFalse(PreprocessOverlayView::class.java.methods.any { it.name == "setGridPreviewAvailable" })
    }

    private fun withOverlay(block: (PreprocessOverlayView) -> Unit) {
        val bitmap = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        try {
            val view = PreprocessOverlayView(RuntimeEnvironment.getApplication()).apply {
                setBitmap(bitmap)
                setVersion(1)
                setImageQuad(ImageQuad(PointD(20.0, 20.0), PointD(220.0, 20.0),
                    PointD(220.0, 220.0), PointD(20.0, 220.0)))
                assertTrue(setFinderPoint(FinderRole.TOP_LEFT, PointD(50.0, 50.0)))
                layout(0, 0, 240, 240)
            }
            block(view)
        } finally {
            bitmap.recycle()
        }
    }

    private fun touch(view: PreprocessOverlayView, action: Int, point: PointD) {
        MotionEvent.obtain(0, 10, action, point.x.toFloat(), point.y.toFloat(), 0).also {
            view.onTouchEvent(it)
            it.recycle()
        }
    }

    private fun tap(view: PreprocessOverlayView, point: PointD) {
        touch(view, MotionEvent.ACTION_DOWN, point)
        touch(view, MotionEvent.ACTION_UP, point)
    }

    @Test fun choosingRemovalCancelsPendingPlacement() = withOverlay { view ->
        var hints = 0
        view.onFinderHintPlaced = { _, _, _, _ -> hints++ }
        view.finderPlacementRole = FinderRole.TOP_LEFT
        assertTrue(view.beginFinderRemoval())
        tap(view, PointD(50.0, 50.0))
        assertEquals(0, hints)
        assertNull(view.finderPlacementRole)
        assertTrue(view.finderPoints().isEmpty())
        assertFalse(view.isLogicalGridAssigned())
    }

    @Test fun choosingPlacementCancelsRemovalAndKeepsCornersEditable() = withOverlay { view ->
        assertTrue(view.beginFinderRemoval())
        view.finderPlacementRole = FinderRole.TOP_LEFT
        view.onFinderHintPlaced = { role, point, _, _ -> assertTrue(view.placeFinder(role, point)) }
        tap(view, PointD(50.0, 50.0))
        assertEquals(setOf(FinderRole.TOP_LEFT), view.finderPoints().keys)
        assertNull(view.finderPlacementRole)
        touch(view, MotionEvent.ACTION_DOWN, PointD(220.0, 220.0))
        touch(view, MotionEvent.ACTION_MOVE, PointD(200.0, 200.0))
        touch(view, MotionEvent.ACTION_UP, PointD(200.0, 200.0))
        assertEquals(PointD(200.0, 200.0), view.imageQuad().bottomRight)
    }

    @Test fun removalWithoutConfirmedFindersStillCancelsPendingPlacement() = withOverlay { view ->
        assertTrue(view.removeConfirmedFinder(FinderRole.TOP_LEFT))
        var hints = 0
        view.onFinderHintPlaced = { _, _, _, _ -> hints++ }
        view.finderPlacementRole = FinderRole.TOP_LEFT
        assertFalse(view.beginFinderRemoval())
        tap(view, PointD(50.0, 50.0))
        assertEquals(0, hints)
        assertNull(view.finderPlacementRole)
        assertTrue(view.finderPoints().isEmpty())
    }

    @Test fun repeatedModeChangesPreserveConstraintsAndReleaseTheNextCornerGesture() = withOverlay { view ->
        var hints = 0
        view.onFinderHintPlaced = { role, point, _, _ ->
            hints++
            assertTrue(view.placeFinder(role, point))
        }
        repeat(10) { cycle ->
            val before = view.imageQuad()
            view.finderPlacementRole = FinderRole.TOP_RIGHT
            assertTrue(view.beginFinderRemoval())
            tap(view, PointD(50.0, 50.0))
            assertEquals(cycle * 2, hints)
            assertTrue(view.finderPoints().isEmpty())
            assertEquals(before, view.imageQuad())
            view.finderPlacementRole = FinderRole.TOP_LEFT
            tap(view, PointD(50.0, 50.0))
            assertTrue(view.beginFinderRemoval())
            view.finderPlacementRole = FinderRole.TOP_LEFT
            tap(view, PointD(50.0, 50.0))
            assertEquals((cycle + 1) * 2, hints)
            assertEquals(mapOf(FinderRole.TOP_LEFT to PointD(50.0, 50.0)), view.finderPoints())
            val destination = if (cycle % 2 == 0) PointD(200.0, 200.0) else PointD(220.0, 220.0)
            touch(view, MotionEvent.ACTION_DOWN, view.imageQuad().bottomRight)
            touch(view, MotionEvent.ACTION_MOVE, destination)
            touch(view, MotionEvent.ACTION_UP, destination)
            assertEquals(destination, view.imageQuad().bottomRight)
            assertTrue(view.isLogicalGridAssigned())
        }
    }

    @Test fun onlyUserPlacedCornersAreReportedAndTheyFollowTheLogicalOrientation() = withOverlay { view ->
        assertTrue(view.removeConfirmedFinder(FinderRole.TOP_LEFT))
        assertTrue(view.manualCorners().isEmpty())
        val physical = view.imageQuad()
        view.setPhysicalImageQuad(physical)
        // A tap selects a corner without placing it.
        tap(view, physical.topLeft)
        assertTrue(view.manualCorners().isEmpty())
        val destination = physical.topLeft + PointD(20.0, 20.0)
        touch(view, MotionEvent.ACTION_DOWN, physical.topLeft)
        touch(view, MotionEvent.ACTION_MOVE, destination)
        touch(view, MotionEvent.ACTION_UP, destination)
        assertEquals(setOf(0), view.manualCorners())
        // Naming the physically bottom-right corner as the top-left Finder makes the placed corner the bottom-right.
        val hint = view.previewGeometry()!!.moduleToImage(17.0, 17.0)
        assertEquals(PreprocessOverlayView.RoleAssignment.ASSIGNED, view.assignFinderRole(FinderRole.TOP_LEFT, hint))
        assertEquals(setOf(2), view.manualCorners())
        assertEquals(destination, view.imageQuad().bottomRight)
        view.setMirroredInput(true)
        assertEquals(setOf(2), view.manualCorners())
        // Aligning a Finder moves its own corner only.
        assertTrue(view.placeFinder(FinderRole.TOP_LEFT, view.expectedFinderCenter(FinderRole.TOP_LEFT) + PointD(2.0, 1.0)))
        assertEquals(setOf(2), view.manualCorners())
        // A newly estimated grid replaces the placement.
        view.setImageQuad(view.imageQuad().copy(bottomRight = destination + PointD(1.0, 0.0)))
        assertTrue(view.manualCorners().isEmpty())
    }
}
