package io.github.earthdiver.qrrepair

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.google.zxing.Result
import io.github.earthdiver.qrrepair.core.GridBoundaries
import io.github.earthdiver.qrrepair.core.GridDetectionBackend
import io.github.earthdiver.qrrepair.core.GridEstimationMemory
import io.github.earthdiver.qrrepair.core.GridImageCopy
import io.github.earthdiver.qrrepair.core.GridEstimationStep
import io.github.earthdiver.qrrepair.core.GridSearchOrder
import io.github.earthdiver.qrrepair.core.ImageAdjustment
import io.github.earthdiver.qrrepair.core.InitialGridEstimate
import io.github.earthdiver.qrrepair.core.ZxingCppGridDetector
import io.github.earthdiver.qrrepair.core.ZxingJavaGridDetector
import io.github.earthdiver.qrrepair.core.InitialThresholdEstimator
import io.github.earthdiver.qrrepair.core.PreprocessSettings
import io.github.earthdiver.qrrepair.core.StandardQrDecoder
import io.github.earthdiver.qrrepair.core.AutomaticScanBudget
import io.github.earthdiver.qrrepair.core.AutomaticScanTrace
import io.github.earthdiver.qrrepair.core.QuickAutoRecovery
import io.github.earthdiver.qrrepair.core.QuickAutoRecoveryResult
import io.github.earthdiver.qrrepair.core.QuickAutoCompletionPolicy
import io.github.earthdiver.qrrepair.core.ImageQuad
import io.github.earthdiver.qrrepair.core.LumaImage
import io.github.earthdiver.qrrepair.core.LocalGridSearch
import io.github.earthdiver.qrrepair.core.EnhancedReadingCopies
import io.github.earthdiver.qrrepair.core.RecoveryCancellation
import io.github.earthdiver.qrrepair.core.RecoveryCancelledException
import io.github.earthdiver.qrrepair.ui.BitmapUtils
import io.github.earthdiver.qrrepair.ui.OriginalPixels
import io.github.earthdiver.qrrepair.ui.RegionOriginalPixels
import java.io.File
import java.util.concurrent.Executor

/** Images are owned by the import until delivered; the recipient then owns both prepared images. */
internal data class PreparedImageImport(
    val source: BitmapUtils.Prepared,
    val adjusted: BitmapUtils.Prepared,
    /** The settings of quick repair and its retries, or else those with which detailed repair opens. */
    val settings: PreprocessSettings,
    val initialGrid: InitialGridEstimate?,
    val standardResult: Result?,
    /** Detailed repair's own estimate; it waits until detailed repair opens when something else came first. */
    val initialization: InitialImageAnalysis,
    val automaticResult: QuickAutoRecoveryResult? = null,
    /** Where quick repair looked for its grid; null when that search did not run or was interrupted. */
    val quickBoundaries: GridBoundaries? = null,
    val memory: GridEstimationMemory = GridEstimationMemory(),
)

/**
 * The estimate with which detailed repair opens an image, however the image got there. It equals the
 * button that estimates the grid with Finder outlines first, and repeats no computation in [memory].
 */
internal fun detailedInitialAnalysis(source: BitmapUtils.Prepared, adjusted: BitmapUtils.Prepared, settings: PreprocessSettings,
    memory: GridEstimationMemory, nativeBoundaries: List<ImageQuad>? = null, trace: AutomaticScanTrace? = null,
    estimateGrid: ((LumaImage, List<ImageQuad>, RecoveryCancellation) -> InitialGridEstimate?)? = null) =
    InitialImageAnalysis(source, adjusted, settings, GridSearchOrder.OUTLINES_FIRST, memory, nativeBoundaries, trace, estimateGrid)

/** Estimates tones and grid of one image once; a missing grid is a result too. */
internal class InitialImageAnalysis(
    private val source: BitmapUtils.Prepared,
    private val adjusted: BitmapUtils.Prepared,
    initialSettings: PreprocessSettings,
    val order: GridSearchOrder,
    private val memory: GridEstimationMemory = GridEstimationMemory(),
    /** Boundaries of a native scan that already ran on [adjusted]. */
    private val nativeBoundaries: List<ImageQuad>? = null,
    private val trace: AutomaticScanTrace? = null,
    private val estimateGrid: ((LumaImage, List<ImageQuad>, RecoveryCancellation) -> InitialGridEstimate?)? = null,
) {
    /** Null until the detection of boundaries is complete. */
    var boundaries = nativeBoundaries?.takeIf { it.isNotEmpty() }?.let { GridBoundaries(it.toList(), GridDetectionBackend.ZXING_CPP) }
        private set
    var initialized = false
        private set
    var settings = initialSettings
        private set
    var initialGrid: InitialGridEstimate? = null
        private set

    fun initialize(cancellation: RecoveryCancellation = RecoveryCancellation.NONE) {
        if (initialized) return
        try {
            cancellation.check()
            val image = adjusted.displayedLuma
            val steps = memory.of(image)
            fun estimateThresholds(step: GridEstimationStep, bitmap: Bitmap) = steps.once(step, cancellation) {
                if (trace == null) InitialThresholdEstimator.estimate(bitmap)
                else trace.measure("INITIAL_THRESHOLDS") { InitialThresholdEstimator.estimate(bitmap) }
            }
            val thresholds = estimateThresholds(GridEstimationStep.THRESHOLDS, adjusted.bitmap)
            val original = if (adjusted === source) thresholds else estimateThresholds(GridEstimationStep.COLORS, source.bitmap)
            settings = settings.copy(blackMax = thresholds?.blackMax ?: 96, whiteMin = thresholds?.whiteMin ?: 160,
                provisionalBlackMax = thresholds?.blackMax ?: 96, provisionalWhiteMin = thresholds?.whiteMin ?: 160,
                unknownColorClusters = original?.unknownColorClusters.orEmpty())
            initialGrid = if (estimateGrid != null) estimateGrid.invoke(image, nativeBoundaries.orEmpty(), cancellation) else {
                val detected = steps.once(GridEstimationStep.BOUNDARIES, cancellation) {
                    boundaries ?: if (nativeBoundaries == null) ZxingCppGridDetector.detectWithBackend(adjusted.bitmap, image, cancellation)
                        else GridBoundaries(ZxingJavaGridDetector.detect(image, cancellation), GridDetectionBackend.ZXING_JAVA)
                }
                cancellation.check()
                boundaries = detected
                InitialGridDetection.estimate(image, detected, cancellation, order, trace?.gridObserver(), steps)
            }
        } catch (_: RecoveryCancelledException) {
            // No completed grid is available; the detailed editor remains usable without it.
        }
        settings = settings.withInitialGrid(initialGrid).copy(lmCorrectionEnabled = settings.lmCorrectionEnabled)
            .withInitialErrorLimits()
        initialized = true
    }
}

/** Owns decoding, preparation, and cleanup of obsolete image imports. UI/session changes stay with the host. */
internal class ImageImportController(
    private val contentResolver: ContentResolver,
    private val executor: Executor,
    private val dispatchToUi: (() -> Unit) -> Unit,
    private val currentGeneration: () -> Int,
    private val isDestroyed: () -> Boolean,
    private val onFinished: (Int) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val nativeScan: (Bitmap) -> ZxingCppGridDetector.Scan = ZxingCppGridDetector::scan,
    private val enhancedScan: (LumaImage, () -> Boolean) -> Result? = { image, allowed ->
        decodeEnhancedQr(image, allowed, ZxingCppGridDetector::scan, ::decodeStandardQr)
    },
    private val estimateGrid: ((LumaImage, List<ImageQuad>, RecoveryCancellation) -> InitialGridEstimate?)? = null,
    private val automaticScan: (LumaImage, PreprocessSettings, AutomaticScanBudget) -> QuickAutoRecoveryResult = QuickAutoRecovery()::run,
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val firstAutomaticRun: () -> Boolean = QuickAutoStartupState.process::claim,
    private val readRegion: (BitmapRegionDecoder, android.graphics.Rect) -> Bitmap? = { decoder, rect ->
        decoder.decodeRegion(rect, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
    },
) {
    /** [onDecoded] receives the bounded image and, when it was reduced, access to the original pixels. */
    fun load(token: Int, uri: Uri, cleanupFile: File?, onDecoded: (Bitmap, OriginalPixels?) -> Unit) {
        executor.execute {
            try {
                var original: OriginalPixels? = null
                val bitmap = decode(uri) { original = it }
                    ?: throw IllegalArgumentException(localizedText("画像をデコードできません", "Could not decode the image"))
                if (token != currentGeneration()) {
                    bitmap.recycle()
                    cleanupFile?.let { runCatching { it.delete() } }
                    return@execute
                }
                dispatchToUi {
                    if (token != currentGeneration()) {
                        bitmap.recycle()
                        cleanupFile?.let { runCatching { it.delete() } }
                    } else {
                        onFinished(token)
                        onDecoded(bitmap, original)
                    }
                }
            } catch (t: Throwable) {
                dispatchToUi {
                    onFinished(token)
                    if (token != currentGeneration() || isDestroyed()) return@dispatchToUi
                    onError(t)
                }
                cleanupFile?.let { runCatching { it.delete() } }
            } finally {
                dispatchToUi { onFinished(token) }
            }
        }
    }

    fun prepare(
        token: Int,
        bitmap: Bitmap,
        cleanupFile: File?,
        imageAdjustment: ImageAdjustment,
        distortionCorrection: Boolean = false,
        stopRequested: () -> Boolean = { false },
        automaticRepair: Boolean = true,
        diagnostics: Boolean = false,
        onPrepared: (PreparedImageImport) -> Unit,
    ) {
        val stopped = {
            stopRequested() || token != currentGeneration() || Thread.currentThread().isInterrupted
        }
        executor.execute {
            val trace = if (diagnostics) AutomaticScanTrace(clockMillis) else null
            trace?.event("DEVICE", "model=${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT} " +
                "heapMaxBytes=${Runtime.getRuntime().maxMemory()}")
            trace?.event("PREPARATION", "START")
            // Queueing and image preparation must not spend the separate repair allowance.
            val budget = AutomaticScanBudget.forImport(automaticRepair && firstAutomaticRun(),
                stopRequested = stopped, clockMillis = clockMillis, trace = trace)
            var candidate: BitmapUtils.Prepared? = null
            var adjustedCandidate: BitmapUtils.Prepared? = null
            var handedToUi = false
            try {
                val p = BitmapUtils.prepare(bitmap)
                candidate = p
                if (p.bitmap !== bitmap) bitmap.recycle()
                val adjusted = BitmapUtils.adjust(p, imageAdjustment)
                adjustedCandidate = adjusted
                trace?.event("IMAGE", "size=${adjusted.luma.width}x${adjusted.luma.height} adjustment=$imageAdjustment")
                val nativeStarted = trace?.elapsedMillis ?: 0L
                val native = nativeScan(adjusted.bitmap)
                trace?.event("NATIVE_SCAN", "durationMs=${trace.elapsedMillis - nativeStarted} decoded=${native.decoded != null} boundaries=${native.boundaries}")
                val standardStarted = trace?.elapsedMillis ?: 0L
                // Enhanced copies follow when the original image cannot be read.
                val standardResult = native.decoded ?: (if (!automaticRepair || !budget.stopped())
                    enhancedScan(adjusted.luma) { !automaticRepair || !budget.stopped() } else null)
                trace?.event("STANDARD_SCAN", "durationMs=${trace.elapsedMillis - standardStarted} decoded=${standardResult != null}")
                val memory = GridEstimationMemory()
                val initialSettings = PreprocessSettings(
                    photographicSource = true,
                    imageAdjustment = imageAdjustment,
                    distortionCorrection = distortionCorrection,
                    automaticThresholds = true,
                    lockCorners = true,
                    logicalGridAssigned = false,
                ).withInitialErrorLimits()
                val detailed = detailedInitialAnalysis(p, adjusted, initialSettings, memory, native.boundaries, estimateGrid = estimateGrid)
                // Quick repair has its own order of methods; detailed repair takes over only the results of equal computations.
                val quick = if (standardResult == null && automaticRepair) InitialImageAnalysis(p, adjusted, initialSettings,
                    GridSearchOrder.QUICK_REPAIR, memory, native.boundaries, trace, estimateGrid) else null
                val initialization = quick ?: detailed
                val automatic = if (standardResult == null) {
                    val gridStarted = trace?.elapsedMillis ?: 0L
                    initialization.initialize(RecoveryCancellation {
                        token != currentGeneration() || Thread.currentThread().isInterrupted ||
                            (automaticRepair && budget.stopped())
                    })
                    trace?.event("INITIAL_GRID", "durationMs=${trace.elapsedMillis - gridStarted} result=${initialization.initialGrid} stop=${budget.stopReason() ?: "NONE"}")
                    trace?.event("PREPARATION", "END")
                    if (automaticRepair && !stopped()) {
                        val repair = budget.repairAfterPreparation()
                        val original = automaticScan(adjusted.luma, initialization.settings, repair)
                        if (estimateGrid == null)
                            QuickAutoRecovery().retryLocalContrast(original, adjusted.luma, initialization.settings,
                                repair, memory.of(adjusted.luma), detect = InitialGridDetection::normalizedBoundaries)
                        else original
                    } else null
                } else null
                val completed = automatic?.let {
                    val first = QuickAutoCompletionPolicy.completePreparation(it, initialization.initialGrid != null, budget)
                    if (estimateGrid == null) QuickAutoRecovery().retryReducedCopy(first, adjusted.luma, initialization.settings,
                        budget.reducedCopyAfterImport(), { copy, stop ->
                            InitialGridDetection.reducedCopySettings(copy, initialization.settings, stop, trace?.gridObserver(),
                                memory.of(adjusted.luma).ofCopy(GridImageCopy.HALF_SIZE))
                        }, InitialGridDetection::normalizedBoundaries, memory.of(adjusted.luma))
                    else first
                }
                val result = PreparedImageImport(p, adjusted, initialization.settings, initialization.initialGrid,
                    standardResult, detailed, completed, quick?.boundaries, memory)
                if (token != currentGeneration()) {
                    p.bitmap.recycle()
                    if (adjusted !== p) adjusted.bitmap.recycle()
                    return@execute
                }
                dispatchToUi {
                    if (token != currentGeneration()) {
                        p.bitmap.recycle()
                        if (adjusted !== p) adjusted.bitmap.recycle()
                        return@dispatchToUi
                    }
                    onFinished(token)
                    onPrepared(result)
                }
                handedToUi = true
            } catch (t: Throwable) {
                dispatchToUi {
                    onFinished(token)
                    if (token != currentGeneration() || isDestroyed()) return@dispatchToUi
                    onError(t)
                }
            } finally {
                dispatchToUi { onFinished(token) }
                if (!handedToUi) {
                    adjustedCandidate?.bitmap?.takeIf { it !== candidate?.bitmap && !it.isRecycled }?.recycle()
                    candidate?.bitmap?.takeIf { !it.isRecycled }?.recycle()
                    bitmap.takeIf { it !== candidate?.bitmap && !it.isRecycled }?.recycle()
                }
                // CameraActivity hands us a private lossless cache image. It is only a hand-off artifact;
                // the durable session copy is lossless PNG under noBackupFilesDir.
                cleanupFile?.let { runCatching { it.delete() } }
            }
        }
    }

    private fun decode(uri: Uri, onOriginal: (OriginalPixels) -> Unit): Bitmap? {
        val orientation = contentResolver.openInputStream(uri)?.use { stream ->
            runCatching {
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        require(bounds.outWidth <= 65536 && bounds.outHeight <= 65536) { localizedText("画像の幅または高さが上限を超えています", "Image dimensions exceed the supported limit") }
        // Include neighboring JPEG chroma samples before trimming each decoded region.
        @Suppress("DEPRECATION")
        val decoder = contentResolver.openInputStream(uri)?.use {
            runCatching { BitmapRegionDecoder.newInstance(it, false) }.getOrNull()
        }
        if (decoder != null) {
            try {
                return decodeImportedTiles(decoder.width, decoder.height, orientation) { rect ->
                    readImportedRegion(decoder.width, rect) { padded -> readRegion(decoder, padded) }
                }.also {
                    val upright = if (orientation in 5..8) decoder.height to decoder.width else decoder.width to decoder.height
                    val sample = io.github.earthdiver.qrrepair.core.ImageResampling.importSample(upright.first, upright.second)
                    if (sample > 1) onOriginal(RegionOriginalPixels({ contentResolver.openInputStream(uri) },
                        decoder.width, decoder.height, orientation, sample))
                }
            } catch (_: ImageRegionDecodeException) {
                // Release partial output and the codec before trying a bounded full decode.
            } finally { decoder.recycle() }
        }
        // Unsupported or failed region codecs use bounded decoding before EXIF copies.
        // The codec may choose a different subsampling filter.
        val regionCodec = decoder != null
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = io.github.earthdiver.qrrepair.core.ImageResampling.importSample(bounds.outWidth, bounds.outHeight)
        }
        val decoded = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error(localizedText("画像をデコードできませんでした", "Could not decode the image"))
        return try {
            decodeImportedTiles(decoded.width, decoded.height, orientation) { rect ->
                Bitmap.createBitmap(decoded, rect.left, rect.top, rect.width(), rect.height())
                    .let { if (it === decoded) it.copy(Bitmap.Config.ARGB_8888, false) else it }
            }.also { shown ->
                // A region codec that failed on a tile may still read a small crop; its own checks
                // reject failed reads. Without a region codec, crops come from the reduced image.
                if (regionCodec) RegionOriginalPixels.sampledThenOriented({ contentResolver.openInputStream(uri) },
                    bounds.outWidth, bounds.outHeight, orientation, options.inSampleSize, shown.width, shown.height)?.let(onOriginal)
            }
        } finally { decoded.recycle() }
    }
}

/**
 * Both standard readers on a fixed set of enhanced copies, while the import allowance lasts.
 * The readers verify their own decoding; the copies are never shown or saved.
 */
internal fun decodeEnhancedQr(image: LumaImage, allowed: () -> Boolean,
    scan: (Bitmap) -> ZxingCppGridDetector.Scan, standard: (Bitmap) -> Result?): Result? {
    val stop = RecoveryCancellation { !allowed() }
    fun read(copy: LumaImage): Result? {
        val bitmap = Bitmap.createBitmap(LocalGridSearch.argbPixels(copy, stop), copy.width, copy.height, Bitmap.Config.ARGB_8888)
        return try { scan(bitmap).decoded ?: if (allowed()) standard(bitmap) else null } finally { bitmap.recycle() }
    }
    return try {
        for (copy in EnhancedReadingCopies.copies(image)) {
            if (!allowed()) break
            read(copy.create(stop))?.let { return it }
        }
        null
    } catch (_: RecoveryCancelledException) { null }
}

internal fun decodeStandardQr(bitmap: Bitmap): Result? = runCatching {
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    StandardQrDecoder.decode(bitmap.width, bitmap.height, pixels)
}.getOrNull()
