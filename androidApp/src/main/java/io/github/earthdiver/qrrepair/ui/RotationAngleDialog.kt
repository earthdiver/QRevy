package io.github.earthdiver.qrrepair.ui

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import io.github.earthdiver.qrrepair.R

/** Absolute rotation entry shared by the crop editor and detailed settings; their step buttons are relative. */
internal object RotationAngleDialog {
    private const val LIMIT = 360f

    /** The entered angle in degrees, or null unless it is a finite number from −360 to 360. */
    fun parse(text: String): Float? =
        text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it >= -LIMIT && it <= LIMIT }

    fun format(value: Float): String = if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()

    /** Shows [current]; [onApply] receives a valid angle, and an invalid one keeps the dialog open. */
    fun show(context: Context, current: Float, onApply: (Float) -> Unit): AlertDialog {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(format(current))
            selectAll()
        }
        val dialog = AlertDialog.Builder(context).setTitle(R.string.rotate_angle_title).setView(input)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.image_apply, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = parse(input.text.toString())
                if (value == null) input.error = context.getString(R.string.rotate_angle_error)
                else {
                    dialog.dismiss()
                    onApply(value)
                }
            }
        }
        dialog.show()
        return dialog
    }
}
