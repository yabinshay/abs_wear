package dev.koit.abs_wear

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import io.flutter.plugin.common.MethodChannel

/** Native Wear OS editor; its real InputConnection keeps Samsung IME in sync. */
internal object NativeWatchText {
    private var active: AlertDialog? = null

    fun edit(
        activity: Activity,
        initial: String,
        label: String,
        kind: String,
        result: MethodChannel.Result,
    ) {
        if (activity.isFinishing || activity.isDestroyed || active?.isShowing == true) {
            result.success(null)
            return
        }

        val password = kind == "password"
        val action = if (kind == "search") EditorInfo.IME_ACTION_SEARCH else EditorInfo.IME_ACTION_DONE
        val field = EditText(activity).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or when (kind) {
                "password" -> InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                "url" -> InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                "email" -> InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                "search" -> InputType.TYPE_TEXT_VARIATION_NORMAL
                else -> InputType.TYPE_TEXT_VARIATION_NORMAL or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            imeOptions = action or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            hint = label
            setText(initial)
            setSelection(text.length)
            isSaveEnabled = false
        }
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val frame = FrameLayout(activity).apply {
            setPadding(pad, 0, pad, 0)
            addView(field, FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(frame)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        var confirmed = false
        var value: String? = null
        fun confirm() {
            if (!confirmed) {
                confirmed = true
                value = field.text.toString()
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(field.windowToken, 0)
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            if (active === dialog) active = null
            result.success(value)
        }
        field.setOnEditorActionListener { _, id, _ ->
            if (id == action || id == EditorInfo.IME_ACTION_DONE) {
                confirm()
                true
            } else false
        }
        active = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { confirm() }
        dialog.window?.apply {
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            if (password) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        field.requestFocus()
        field.postDelayed({
            if (dialog.isShowing) {
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 120)
    }
}
