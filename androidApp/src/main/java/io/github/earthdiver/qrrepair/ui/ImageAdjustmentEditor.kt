package io.github.earthdiver.qrrepair.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import io.github.earthdiver.qrrepair.AppLanguageManager
import io.github.earthdiver.qrrepair.R
import io.github.earthdiver.qrrepair.PrecisionStyle
import io.github.earthdiver.qrrepair.core.ImageAdjustment
import io.github.earthdiver.qrrepair.core.LumaImage
import io.github.earthdiver.qrrepair.core.PointD
import io.github.earthdiver.qrrepair.core.RecoveryCancellation
import io.github.earthdiver.qrrepair.core.RecoveryCancelledException
import io.github.earthdiver.qrrepair.createIndependentCrop
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** One shared crop/tone editor for camera imports, file imports, and later tone changes.
 * The caller owns [original]; this view owns composites and temporary rotations.
 *
 * With cropping, the frame starts at the content extent, which also bounds the analysis scale.
 * [automaticFrame] then runs on a reduced copy in the background; a detected symbol moves the frame
 * (fractions of the image) unless the user has started changing it. Rotation restarts detection;
 * applying, a manual change, and disposal stop it. */
class ImageAdjustmentEditor(
    context: Context,
    private val original: Bitmap,
    initial: ImageAdjustment = ImageAdjustment(),
    private val allowCrop: Boolean = true,
    cancelLabel: Int = R.string.cancel,
    private val applyLabel: Int = R.string.crop_and_analyze,
    private val onCancel: () -> Unit,
    private val onApply: (ImageAdjustment) -> Unit,
    private val automaticFrame: ((Bitmap, LumaImage, RecoveryCancellation) -> DoubleArray?)? =
        io.github.earthdiver.qrrepair.InitialGridDetection::cropFrame,
    private val automaticFrameExecutor: Executor = AUTOMATIC_FRAME_EXECUTOR,
    /** Full-resolution pixels when [original] is a reduced copy; small crops are read from them. */
    private val originalPixels: OriginalPixels? = null,
) : LinearLayout(context) {
    private val whiteSource = BitmapUtils.onWhiteBackground(original)
    val preview = CropOverlayView(context).apply { cropEnabled = allowCrop; setBitmap(whiteSource, initialCrop(whiteSource)) }
    var adjustment: ImageAdjustment = initial
        private set
    var showingBefore: Boolean = false
        private set
    private var rotated: Bitmap = whiteSource
    private var rotation = 0f
    private var editing = false
    private var contrastSelected = true
    private var busy = false
    private var wideControls = false
    private val actions = LinearLayout(context)
    private val tools = LinearLayout(context).apply { isBaselineAligned = false }
    private val compare = action(R.string.image_before) { showingBefore = !showingBefore; refreshPreview() }
    private val applyButton = action(applyLabel) { stopAutomaticFrame(); onApply(adjustment) }
    private val status = TextView(context).apply { visibility = View.GONE; setPadding(dp(12), 0, dp(12), 0) }
    private var itemButton: Button? = null
    private var slider: SeekBar? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Changed on the UI thread; the worker only compares it to decide whether to continue. */
    private val automaticGeneration = AtomicInteger()
    @Volatile private var disposed = false
    private var manualCrop = false
    private var detectedFrame: RectF? = null

    init {
        orientation = VERTICAL
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        io.github.earthdiver.qrrepair.PrecisionStyle.button(applyButton, primary = true)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                setText(if (allowCrop) R.string.crop_editor_title else R.string.image_adjustment)
                textSize = 17f
                setPadding(dp(12), 0, 0, 0)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(compare, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(action(R.string.image_help) {
                AlertDialog.Builder(context).setTitle(R.string.image_adjustment)
                    .setMessage(context.getString(R.string.crop_help) + "\n\n" + context.getString(R.string.image_adjustment_help))
                    .setPositiveButton(R.string.close, null).show()
            }.apply { text = "?" }, LayoutParams(dp(48), LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(status)
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(tools, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(actions.apply {
            gravity = Gravity.TOP
            isBaselineAligned = false
            setPadding(dp(8), 0, dp(8), dp(4))
            addView(action(cancelLabel, onCancel), buttonParams(0, 1f))
            addView(applyButton, buttonParams(0, 2f))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        rebuildTools()
        refreshPreview()
        preview.onUserCrop = {
            manualCrop = true
            stopAutomaticFrame()
        }
        startAutomaticFrame(rotated)
    }

    private fun action(label: Int, block: () -> Unit) = Button(context).apply {
        setText(label)
        contentDescription = context.getString(label)
        isAllCaps = false
        textSize = if (AppLanguageManager.isJapanese) 12f else 11f
        minWidth = dp(48); minimumWidth = dp(48)
        minHeight = dp(36); minimumHeight = dp(36)
        setSingleLine(false)
        maxLines = Int.MAX_VALUE
        ellipsize = null
        if (io.github.earthdiver.qrrepair.AppStylePreferences.isModern(context)) includeFontPadding = false
        setPadding(dp(4), dp(2), dp(4), dp(2))
        io.github.earthdiver.qrrepair.PrecisionStyle.button(this)
        setOnClickListener { if (!busy) block() }
    }

    private fun buttonParams(width: Int, weight: Float = 0f) =
        LayoutParams(width, LayoutParams.WRAP_CONTENT, weight).apply {
            if (io.github.earthdiver.qrrepair.AppStylePreferences.isModern(context)) {
                setMargins(dp(2), dp(PrecisionStyle.ACTION_TOP_MARGIN_DP), dp(2), dp(PrecisionStyle.ACTION_BOTTOM_MARGIN_DP))
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val next = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight < dp(350) || resources.configuration.fontScale > 1.2f
        if (next != wideControls) {
            wideControls = next
            rebuildTools()
        }
        fun buttons(view: View): List<Button> = when (view) {
            is Button -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
            else -> emptyList()
        }
        val footerButtons = buttons(tools) + buttons(actions)
        // First measure complete labels at their actual widths, then give every action
        // the tallest required height. Recompute so wider layouts can shrink again.
        footerButtons.forEach { it.layoutParams.height = LayoutParams.WRAP_CONTENT }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val height = footerButtons.maxOf { it.measuredHeight }
        footerButtons.forEach { it.layoutParams.height = height }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun rebuildTools() {
        tools.removeAllViews()
        tools.orientation = if (wideControls && editing) VERTICAL else HORIZONTAL
        tools.gravity = if (editing) Gravity.CENTER_VERTICAL else Gravity.BOTTOM
        tools.setPadding(dp(8), 0, dp(8), 0)
        // Reserve only the visible controls; a second row exists only while editing on a
        // narrow screen. Empty slider space must not separate the tools from the actions.
        tools.minimumHeight = 0
        itemButton = null
        slider = null
        if (!editing) {
            if (allowCrop) tools.addView(action(R.string.image_rotate) { rotationMenu(tools.getChildAt(0)) },
                buttonParams(0, 1f))
            detectedFrame?.takeIf { allowCrop }?.let { frame ->
                tools.addView(action(R.string.crop_detected_frame) { preview.showCrop(frame) }, buttonParams(0, 1f))
            }
            tools.addView(action(R.string.image_invert) {
                setAdjustment(adjustment.copy(inverted = !adjustment.inverted)); rebuildTools()
            }.apply { isSelected = adjustment.inverted; text = context.getString(R.string.image_invert) + if (adjustment.inverted) " ✓" else "" },
                buttonParams(0, 1f))
            tools.addView(action(R.string.image_adjustment) { editing = true; rebuildTools() },
                buttonParams(0, 1f))
            return
        }
        val name = if (contrastSelected) R.string.image_contrast else R.string.image_brightness
        val item = action(name) { itemButton?.let(::adjustmentMenu) }.apply { textSize = 12f }
        itemButton = item
        val seek = SeekBar(context).apply {
            max = 200
            progress = selectedValue() + 100
            minimumHeight = dp(36)
            contentDescription = context.getString(name)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) updateValue(progress - 100)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        slider = seek
        val done = action(R.string.image_done) { editing = false; rebuildTools() }.apply { textSize = 12f }
        if (wideControls) {
            tools.addView(LinearLayout(context).apply {
                isBaselineAligned = false
                addView(item, buttonParams(0, 1f))
                addView(done, buttonParams(dp(64)))
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            tools.addView(seek, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))
        } else {
            tools.addView(item, buttonParams(dp(112)))
            tools.addView(seek, LayoutParams(0, dp(36), 1f).apply {
                if (io.github.earthdiver.qrrepair.AppStylePreferences.isModern(context)) {
                    topMargin = dp(PrecisionStyle.ACTION_TOP_MARGIN_DP)
                    bottomMargin = dp(PrecisionStyle.ACTION_BOTTOM_MARGIN_DP)
                }
            })
            tools.addView(done, buttonParams(dp(48)))
        }
        updateValueLabel()
    }

    private fun selectedValue() = if (contrastSelected) adjustment.contrast else adjustment.brightness
    private fun updateValue(value: Int) {
        setAdjustment(if (contrastSelected) adjustment.copy(contrast = value) else adjustment.copy(brightness = value))
    }

    fun setAdjustment(value: ImageAdjustment) {
        adjustment = value
        // Editing always returns to the result that will be analyzed.
        showingBefore = false
        slider?.progress = selectedValue() + 100
        updateValueLabel()
        refreshPreview()
    }

    private fun updateValueLabel() {
        val name = context.getString(if (contrastSelected) R.string.image_contrast else R.string.image_brightness)
        val value = selectedValue().let { if (it > 0) "+$it" else "$it" }
        itemButton?.text = "$name ▾\n$value"
        itemButton?.contentDescription = "$name $value"
    }

    private fun adjustmentMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            listOf(R.string.image_contrast, R.string.image_brightness, R.string.image_enter_value,
                R.string.image_reset_current, R.string.image_reset_all).forEachIndexed { index, label ->
                menu.add(0, index, index, label)
            }
            setOnMenuItemClickListener {
                when (it.itemId) {
                    0, 1 -> { contrastSelected = it.itemId == 0; rebuildTools() }
                    2 -> enterValue()
                    3 -> updateValue(0)
                    4 -> setAdjustment(ImageAdjustment())
                }
                true
            }
            show()
        }
    }

    private fun enterValue() {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(selectedValue().toString()); selectAll()
        }
        val dialog = AlertDialog.Builder(context).setTitle(R.string.image_enter_value).setView(input)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.image_apply, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().toIntOrNull()
                if (value == null || value !in -100..100) input.error = context.getString(R.string.image_value_error)
                else { updateValue(value); dialog.dismiss() }
            }
        }
        dialog.show()
    }

    private fun rotationMenu(anchor: View) {
        val degrees = listOf(-90f, -5f, -1f, -.1f, .1f, 1f, 5f, 90f)
        PopupMenu(context, anchor).apply {
            degrees.forEachIndexed { index, value ->
                val label = when (value) {
                    -90f -> context.getString(R.string.rotate_left_90)
                    90f -> context.getString(R.string.rotate_right_90)
                    else -> "${if (value > 0) "+" else ""}${RotationAngleDialog.format(value)}°"
                }
                menu.add(0, index, index, label)
            }
            menu.add(0, degrees.size, degrees.size, R.string.rotate_enter_angle)
            setOnMenuItemClickListener { item ->
                if (item.itemId == degrees.size) enterRotation()
                else runCatching { rotateTo(rotation + degrees[item.itemId]) }.onFailure(::showError)
                true
            }
            show()
        }
    }

    /** Sets the absolute rotation, like the browser's angle field; the menu steps are relative. */
    private fun enterRotation() {
        RotationAngleDialog.show(context, rotation) { value -> runCatching { rotateTo(value) }.onFailure(::showError) }
    }

    private fun rotateTo(degrees: Float) {
        val normalized = ((degrees + 180f) % 360f + 360f) % 360f - 180f
        val next = if (normalized == 0f) whiteSource else BitmapUtils.rotate(whiteSource, normalized).bitmap
        if (rotated !== whiteSource && rotated !== next) rotated.recycle()
        rotated = next
        rotation = normalized
        preview.setBitmap(next, initialCrop(next))
        refreshPreview()
        startAutomaticFrame(next)
    }

    /** Stops any detection in progress; its result, if it still arrives, is discarded. */
    private fun stopAutomaticFrame() {
        automaticGeneration.incrementAndGet()
    }

    /** Detects the symbol on a reduced copy of [source] and moves the frame to it when found. */
    private fun startAutomaticFrame(source: Bitmap) {
        val generation = automaticGeneration.incrementAndGet()
        manualCrop = false
        if (detectedFrame != null) {
            detectedFrame = null
            status.visibility = View.GONE
            rebuildTools()
        }
        val detect = automaticFrame?.takeIf { allowCrop } ?: return
        // The editor may recycle [source] on rotation or disposal, so the worker gets its own copy.
        val reduced = try {
            BitmapUtils.prepare(source, automaticFrameDimension()).let {
                if (it.bitmap !== source) it else BitmapUtils.Prepared(source.copy(Bitmap.Config.ARGB_8888, false) ?: return, it.luma)
            }
        } catch (_: Exception) { return } catch (_: OutOfMemoryError) { return }
        val stale = RecoveryCancellation { disposed || automaticGeneration.get() != generation }
        val width = source.width; val height = source.height
        try {
            automaticFrameExecutor.execute {
                val frame = try {
                    if (stale.isCancelled()) null else detect(reduced.bitmap, reduced.luma, stale)
                } catch (_: RecoveryCancelledException) { null } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                finally { if (!reduced.bitmap.isRecycled) reduced.bitmap.recycle() }
                if (frame != null && frame.size == 4 && !stale.isCancelled())
                    mainHandler.post { applyAutomaticFrame(generation, frame, width, height) }
            }
        } catch (_: RejectedExecutionException) {
            reduced.bitmap.recycle()
        }
    }

    private fun applyAutomaticFrame(generation: Int, frame: DoubleArray, width: Int, height: Int) {
        if (disposed || manualCrop || generation != automaticGeneration.get()) return
        if (rotated.width != width || rotated.height != height) return
        // Snap outward to whole pixels so a frame covering the image keeps every edge pixel.
        val rect = RectF(kotlin.math.floor(frame[0] * width).toFloat(), kotlin.math.floor(frame[1] * height).toFloat(),
            kotlin.math.ceil(frame[2] * width).toFloat(), kotlin.math.ceil(frame[3] * height).toFloat())
        if (!preview.showCrop(rect)) return
        detectedFrame = preview.cropRect()
        status.text = context.getString(R.string.crop_auto_frame_applied)
        status.visibility = View.VISIBLE
        rebuildTools()
    }

    private fun refreshPreview() {
        preview.setAdjustment(if (showingBefore) ImageAdjustment() else adjustment)
        compare.setText(if (showingBefore) R.string.image_before_showing else R.string.image_before)
        compare.contentDescription = compare.text
        compare.isSelected = showingBefore
        applyButton.setText(if (!showingBefore) applyLabel else if (allowCrop) R.string.image_analyze_after else R.string.image_apply_after)
        applyButton.contentDescription = applyButton.text
    }

    private fun initialCrop(source: Bitmap): RectF? = if (allowCrop) BitmapUtils.symbolInitialCrop(source) else null

    /**
     * The selected pixels. A selection that covers at most the analysis size of the original image is
     * read from [originalPixels] at full resolution; otherwise the shown image is cropped and reduced
     * by [BitmapUtils.analysisCropScale] when the selection exceeds the analysis size.
     */
    fun createCrop(): Bitmap {
        val selection = preview.cropRect()
        val basis = preview.initialCropRect()
        originalCrop(selection)?.let { return it }
        if (rotated !== whiteSource) return createRotatedCrop(selection, basis)
        val cropped = createIndependentCrop(rotated, selection).getOrThrow()
        val scale = BitmapUtils.analysisCropScale(cropped.width.toFloat(), cropped.height.toFloat(), basis.width(), basis.height())
        if (scale >= 1.0) return cropped
        return try {
            BitmapUtils.resample(cropped, (cropped.width * scale).roundToInt().coerceAtLeast(1),
                (cropped.height * scale).roundToInt().coerceAtLeast(1)).also { if (it !== cropped) cropped.recycle() }
        } catch (error: Throwable) {
            cropped.recycle()
            throw error
        }
    }

    /**
     * The selection read from the original image, or null to crop the shown image. Editor pixel edges
     * scale by the sample about the upright image; a rotation is the same at both resolutions, so the
     * selection stays an axis-aligned rectangle. Its edges are rounded inward.
     */
    private fun originalCrop(selection: RectF): Bitmap? {
        val source = originalPixels?.takeIf { it.sample > 1 } ?: return null
        val sample = source.sample.toDouble()
        return try {
            if (rotated === whiteSource) {
                val region = OriginalCrop.inward(selection.left * sample + source.originX, selection.top * sample + source.originY,
                    selection.right * sample + source.originX, selection.bottom * sample + source.originY, source.width, source.height)
                    ?.takeIf(OriginalCrop::fits) ?: return null
                return source.decode(region)
            }
            val shown = BitmapUtils.fullRotation(whiteSource, rotation)
            val full = BitmapUtils.fullRotation(source.width, source.height, rotation)
            val sx = shown.width.toDouble() / rotated.width
            val sy = shown.height.toDouble() / rotated.height
            val toShownSource = shown.sourceToImage.inverse()
            // Pixel edges to pixel centers (-0.5), through the upright images, and back (+0.5).
            fun edge(x: Double, y: Double): PointD {
                val p = toShownSource.map(x * sx - .5, y * sy - .5)
                return full.sourceToImage.map((p.x + .5) * sample + source.originX - .5, (p.y + .5) * sample + source.originY - .5)
                    .let { PointD(it.x + .5, it.y + .5) }
            }
            val corners = listOf(edge(selection.left.toDouble(), selection.top.toDouble()),
                edge(selection.right.toDouble(), selection.top.toDouble()),
                edge(selection.right.toDouble(), selection.bottom.toDouble()),
                edge(selection.left.toDouble(), selection.bottom.toDouble()))
            val region = OriginalCrop.inward(maxOf(corners[0].x, corners[3].x), maxOf(corners[0].y, corners[1].y),
                minOf(corners[1].x, corners[2].x), minOf(corners[2].y, corners[3].y), full.width, full.height)
                ?.takeIf(OriginalCrop::fits) ?: return null
            // The upright pixels that the rotated region samples, with a margin for bilinear filtering.
            val toSource = full.sourceToImage.inverse()
            val needed = listOf(region.left to region.top, region.right to region.top, region.right to region.bottom,
                region.left to region.bottom).map { (x, y) -> toSource.map(x - .5, y - .5) }
            val area = android.graphics.Rect(
                (kotlin.math.floor(needed.minOf { it.x }).toInt() - 2).coerceAtLeast(0),
                (kotlin.math.floor(needed.minOf { it.y }).toInt() - 2).coerceAtLeast(0),
                (kotlin.math.ceil(needed.maxOf { it.x }).toInt() + 3).coerceAtMost(source.width),
                (kotlin.math.ceil(needed.maxOf { it.y }).toInt() + 3).coerceAtMost(source.height))
            if (area.isEmpty) return null
            val pixels = source.decode(area) ?: return null
            try {
                BitmapUtils.renderRegion(pixels, BitmapUtils.regionTransform(full, area),
                    region.left, region.top, region.width(), region.height())
            } finally { pixels.recycle() }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /**
     * The rotated preview is reduced for display, so the selection is rendered from the source at
     * its own resolution, as without rotation. Frame and basis scale with the preview size ratio.
     */
    private fun createRotatedCrop(selection: RectF, basis: RectF): Bitmap {
        val transform = BitmapUtils.fullRotation(whiteSource, rotation)
        val sx = transform.width.toFloat() / rotated.width
        val sy = transform.height.toFloat() / rotated.height
        // Integer bounds, truncated like createIndependentCrop.
        val left = (selection.left * sx).toInt().coerceIn(0, transform.width - 1)
        val top = (selection.top * sy).toInt().coerceIn(0, transform.height - 1)
        val right = (selection.right * sx).toInt().coerceIn(left + 1, transform.width)
        val bottom = (selection.bottom * sy).toInt().coerceIn(top + 1, transform.height)
        val width = right - left
        val height = bottom - top
        val cropped = BitmapUtils.renderRegion(whiteSource, transform, left, top, width, height)
        val scale = BitmapUtils.analysisCropScale(width.toFloat(), height.toFloat(), basis.width() * sx, basis.height() * sy)
        if (scale >= 1.0) return cropped
        return try {
            BitmapUtils.resample(cropped, (width * scale).roundToInt().coerceAtLeast(1),
                (height * scale).roundToInt().coerceAtLeast(1)).also { if (it !== cropped) cropped.recycle() }
        } catch (error: Throwable) {
            cropped.recycle()
            throw error
        }
    }

    fun setBusy(value: Boolean) {
        busy = value
        fun enable(view: View) {
            view.isEnabled = !value
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) enable(view.getChildAt(i))
        }
        enable(this)
    }

    /** Test and diagnostic view of the frame applied from detection. */
    internal fun detectedFrameRect(): RectF? = detectedFrame?.let(::RectF)

    fun showError(error: Throwable) {
        status.text = context.getString(R.string.image_adjustment_failed, error.message ?: error.javaClass.simpleName)
        status.visibility = View.VISIBLE
    }

    fun saveState() = Bundle().apply {
        putInt("contrast", adjustment.contrast); putInt("brightness", adjustment.brightness)
        putBoolean("inverted", adjustment.inverted); putFloat("rotation", rotation)
        putFloatArray("crop", preview.cropRect().let { floatArrayOf(it.left, it.top, it.right, it.bottom) })
        putBoolean("editing", editing); putBoolean("contrastSelected", contrastSelected)
        putBoolean("before", showingBefore)
        putBoolean("manualCrop", manualCrop)
    }

    fun restoreState(state: Bundle) {
        rotateTo(state.getFloat("rotation"))
        state.getFloatArray("crop")?.takeIf { it.size == 4 }?.let { preview.restoreCrop(RectF(it[0], it[1], it[2], it[3])) }
        // A restored manual selection stays; otherwise the restarted detection may still fit the frame.
        if (state.getBoolean("manualCrop", true)) {
            manualCrop = true
            stopAutomaticFrame()
        }
        setAdjustment(ImageAdjustment(state.getInt("contrast"), state.getInt("brightness"), state.getBoolean("inverted")))
        editing = state.getBoolean("editing"); contrastSelected = state.getBoolean("contrastSelected", true)
        showingBefore = state.getBoolean("before")
        rebuildTools(); refreshPreview()
    }

    fun dispose() {
        disposed = true
        stopAutomaticFrame()
        mainHandler.removeCallbacksAndMessages(null)
        if (rotated !== whiteSource && !rotated.isRecycled) rotated.recycle()
        if (whiteSource !== original && !whiteSource.isRecycled) whiteSource.recycle()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        /** One low-priority worker; stale detections stop at their next cancellation check. */
        val AUTOMATIC_FRAME_EXECUTOR: Executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "QRevy-crop-frame").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }

        /** The analysis size when memory allows, otherwise the reduced size used for the content extent. */
        fun automaticFrameDimension(): Int {
            val runtime = Runtime.getRuntime()
            val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
            return if (available >= 128L * 1024 * 1024) BitmapUtils.MAX_PREPARED_DIMENSION else 1_024
        }
    }
}
