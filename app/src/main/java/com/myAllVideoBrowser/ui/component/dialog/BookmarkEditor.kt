package com.myAllVideoBrowser.ui.component.dialog

import android.content.Context
import android.content.DialogInterface
import android.text.InputType
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.myAllVideoBrowser.R
import java.net.URI

internal fun showBookmarkEditor(
    context: Context,
    title: Int,
    name: String,
    link: String,
    saveBookmark: (name: String, link: String, complete: (error: Int?) -> Unit) -> Unit,
) {
    val padding = (24 * context.resources.displayMetrics.density).toInt()
    val fields = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding / 2, padding, 0)
    }
    fun addField(label: Int, value: String, input: Int): Pair<TextInputLayout, TextInputEditText> {
        val layout = TextInputLayout(context).apply { hint = context.getString(label) }
        val edit = TextInputEditText(context).apply {
            inputType = input
            setText(value)
            setSingleLine()
        }
        layout.addView(edit)
        fields.addView(layout, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return layout to edit
    }
    val (_, nameInput) = addField(R.string.bookmark_name, name, InputType.TYPE_CLASS_TEXT)
    val (addressField, address) = addField(
        R.string.bookmark_address, link, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
    )
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setView(fields)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.save_proxy, null)
        .create()
    dialog.setOnShowListener {
        val save = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        save.setOnClickListener {
            val input = address.text.toString().trim()
            val url = if (input == link || input.contains("://")) input else "https://$input"
            val parsed = runCatching { URI(url) }.getOrNull()
            if (url != link && (parsed?.host.isNullOrEmpty() ||
                    parsed.scheme?.lowercase() !in setOf("http", "https") || parsed.rawUserInfo != null ||
                    (parsed.port != -1 && parsed.port !in 1..65535))
            ) {
                addressField.error = context.getString(R.string.bookmark_invalid_address)
                return@setOnClickListener
            }
            addressField.error = null
            nameInput.isEnabled = false
            address.isEnabled = false
            save.isEnabled = false
            saveBookmark(nameInput.text.toString().trim().ifBlank { parsed?.host ?: url }, url) { error ->
                if (dialog.isShowing) {
                    if (error == null) {
                        dialog.dismiss()
                    } else {
                        nameInput.isEnabled = true
                        address.isEnabled = true
                        save.isEnabled = true
                        addressField.error = context.getString(error)
                    }
                }
            }
        }
    }
    dialog.show()
}
