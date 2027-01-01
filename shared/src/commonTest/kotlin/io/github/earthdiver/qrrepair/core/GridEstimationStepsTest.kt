package io.github.earthdiver.qrrepair.core

import kotlin.test.*

class GridEstimationStepsTest {
    @Test fun finishedResultsIncludingMissingOnesAreNotComputedAgain() {
        val steps = GridEstimationSteps()
        val events = mutableListOf<String>()
        val trace = GridEstimationTrace { stage, detail -> events += "$stage $detail" }
        var runs = 0
        repeat(2) {
            assertNull(steps.once(GridEstimationStep.OUTLINES, RecoveryCancellation.NONE, trace = trace) { runs++; null })
        }
        assertEquals(1, runs)
        assertEquals(listOf("REUSED step=OUTLINES"), events)
        // Another input is another computation.
        assertEquals(2, steps.once(GridEstimationStep.OUTLINES, RecoveryCancellation.NONE, input = 5) { ++runs })
    }

    @Test fun anInterruptedComputationIsNotKept() {
        val steps = GridEstimationSteps()
        var stop = false
        assertFailsWith<RecoveryCancelledException> {
            steps.once(GridEstimationStep.PARTIAL_FINDERS, RecoveryCancellation { stop }) { throw RecoveryCancelledException() }
        }
        // A computation that ends after the stop may have left something out.
        assertEquals("cut short", steps.once(GridEstimationStep.PARTIAL_FINDERS, RecoveryCancellation { stop }) { stop = true; "cut short" })
        assertEquals("complete", steps.once(GridEstimationStep.PARTIAL_FINDERS, RecoveryCancellation.NONE) { "complete" })
    }

    private val rgb = IntArray(4) { 0x808080 }
    private fun image(pixels: IntArray = IntArray(4) { 128 }, width: Int = 2, colors: IntArray = rgb) =
        LumaImage(width, pixels.size / width, pixels, colors)

    @Test fun theSamePixelsKeepTheirStepsInAnotherInstanceToo() {
        val memory = GridEstimationMemory()
        val first = image()
        val steps = memory.of(first)
        assertSame(steps, memory.of(first))
        val copy = image(first.pixels.copyOf(), colors = first.rgbPixels!!.copyOf())
        assertNotSame(first, copy)
        assertSame(steps, memory.of(copy))
        assertSame(steps, memory.of(first))
    }

    @Test fun anyOtherImageStartsAfresh() {
        val others = mapOf(
            "luminance" to image(IntArray(4) { if (it == 3) 129 else 128 }),
            "color at the same luminance" to image(colors = IntArray(4) { if (it == 3) 0x80807f else 0x808080 }),
            "shape with the same pixels" to image(width = 4),
        )
        for ((difference, other) in others) {
            val memory = GridEstimationMemory()
            val first = image()
            val steps = memory.of(first)
            val fresh = memory.of(other)
            assertNotSame(steps, fresh, difference)
            assertSame(fresh, memory.of(other), difference)
            // Only the image estimated last is kept.
            assertNotSame(steps, memory.of(first), difference)
        }
    }
}
