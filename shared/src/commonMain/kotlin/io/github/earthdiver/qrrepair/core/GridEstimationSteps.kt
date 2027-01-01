package io.github.earthdiver.qrrepair.core

/** What a grid is estimated for decides which methods run and in which order. */
enum class GridSearchOrder {
    /** Quick repair: fast methods first, because its preparation time is short. */
    QUICK_REPAIR,
    /** Detailed repair: Finder outlines first, because they also show the orientation. */
    OUTLINES_FIRST,
    /** Detailed repair without that preference: Finder outlines only after the other methods. */
    OUTLINES_LAST,
    /** Crop frame: only methods whose position is certain enough without a repair to confirm it. */
    CROP;

    /** Detailed repair also searches the copies of an image that gives no grid or only a cell period; quick repair does so in its retries. */
    val forDetailedRepair: Boolean get() = this == OUTLINES_FIRST || this == OUTLINES_LAST
}

/** The computations of grid estimation whose results do not depend on the order in which they run. */
enum class GridEstimationStep {
    THRESHOLDS, COLORS, BOUNDARIES, ADJUSTED_BOUNDARIES, BOUNDARY_GRIDS, LOCAL_CONTRAST, OUTLINES, CURVED_PAIR, PARTIAL_FINDERS,
    NORMAL_FINDERS, INVERTED_FINDERS, THREE_FINDERS, NORMAL_PERIODICITY, INVERTED_PERIODICITY, WHOLE_IMAGE, SYMBOL_WINDOW,
}

/** Copies derived from the pixels of an image alone, so that equal images have equal copies. */
enum class GridImageCopy { LOCAL_CONTRAST, HALF_SIZE }

/**
 * Finished computations on one image, so that detailed repair does not repeat those of quick repair.
 * "Nothing found" is a result too. An interrupted computation throws or is not kept, and runs again.
 * Never share an instance between images; a corrected or reduced copy has its own ([ofCopy]), and a window
 * of the image names itself in the input of its steps.
 */
class GridEstimationSteps {
    private data class Key(val step: GridEstimationStep, val input: Any?)
    private val finished = HashMap<Key, Any?>()
    private val copies = HashMap<GridImageCopy, GridEstimationSteps>()

    /** The steps of a copy of this image. They last as long as those of the image, without its pixels. */
    fun ofCopy(copy: GridImageCopy): GridEstimationSteps = copies.getOrPut(copy) { GridEstimationSteps() }

    /** [input] is everything besides the image that the result of [step] depends on. */
    fun <T> once(step: GridEstimationStep, cancellation: RecoveryCancellation, input: Any? = null,
        trace: GridEstimationTrace? = null, compute: () -> T): T {
        val key = Key(step, input)
        if (key in finished) {
            trace?.record("REUSED", "step=$step")
            @Suppress("UNCHECKED_CAST")
            return finished[key] as T
        }
        val result = compute()
        if (!cancellation.isCancelled()) finished[key] = result
        return result
    }
}

/**
 * Keeps the steps of the image estimated last; an image with other pixels starts afresh. The same instance
 * is not compared again, so the pixel arrays of an image must not change once it was passed here.
 */
class GridEstimationMemory {
    private var image: LumaImage? = null
    private var steps = GridEstimationSteps()

    fun of(next: LumaImage): GridEstimationSteps {
        val known = image
        if (known !== next && (known == null || known.width != next.width || known.height != next.height ||
                !known.pixels.contentEquals(next.pixels) || !known.rgbPixels.contentEquals(next.rgbPixels))) steps = GridEstimationSteps()
        image = next
        return steps
    }
}
