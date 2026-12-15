package com.myAllVideoBrowser.ui.main.video

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.model.LocalVideo
import com.myAllVideoBrowser.ui.component.widget.ZoomImageView

class ImagePreviewDialog : DialogFragment() {
    private var image: ZoomImageView? = null
    private lateinit var photo: Bundle

    override fun onCreateDialog(savedInstanceState: Bundle?) = Dialog(requireContext(), R.style.Theme_Cunying_ImagePreview).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE); setCanceledOnTouchOutside(false)
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val density = resources.displayMetrics.density
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (48*density).toInt()
        }
        bar.addView(AppCompatImageButton(context).apply {
            setPadding((12*density).toInt(), (12*density).toInt(), (12*density).toInt(), (12*density).toInt())
            setImageResource(R.drawable.arrow_back24px); contentDescription = "关闭图片"
            scaleType = ImageView.ScaleType.CENTER
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            val feedback = android.util.TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, feedback, true))
                setBackgroundResource(feedback.resourceId)
            setOnClickListener { dismiss() }
        }, LinearLayout.LayoutParams((48*density).toInt(), (48*density).toInt()))
        val title = TextView(context).apply {
            setTextColor(Color.WHITE); maxLines = 1
            textSize = 14f
            setPadding(0, 0, (12*density).toInt(), 0)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        photo = state?.getBundle("photo") ?: requireArguments()
        image = ZoomImageView(context) { offset ->
            val files = (parentFragment as? VideoFragment)?.completedImages().orEmpty()
            val current = files.indexOfFirst { it.uri.toString() == photo.getString("uri") }
            val next = if (current >= 0) files.getOrNull(current + offset) else null
            if (next == null) {
                false
            } else {
                photo = photoArguments(next)
                image?.let { showPhoto(it, title) }
                true
            }
        }.also { preview ->
            root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
            showPhoto(preview, title)
        }
        return root
    }

    private fun showPhoto(preview: ZoomImageView, title: TextView) {
        val name = photo.getString("name")
        title.text = name
        preview.contentDescription = name
        val metrics = resources.displayMetrics
        Glide.with(this).load(Uri.parse(photo.getString("uri")))
            .signature(ObjectKey(photo.getString("signature").orEmpty())).dontAnimate()
            .fitCenter().override(metrics.widthPixels.coerceAtMost(2048), metrics.heightPixels.coerceAtMost(3072))
            .error(R.drawable.ic_video_24dp).into(preview)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::photo.isInitialized) outState.putBundle("photo", photo)
    }
    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
            window.setLayout(-1, -1)
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                window.isNavigationBarContrastEnforced = false
                window.isStatusBarContrastEnforced = false
            }
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
                show(WindowInsetsCompat.Type.systemBars())
            }
            view?.let(ViewCompat::requestApplyInsets)
        }
    }
    override fun onDestroyView() { image?.let { Glide.with(this).clear(it) }; image = null; super.onDestroyView() }
    companion object {
        private fun photoArguments(file: LocalVideo) = Bundle().apply {
            putString("uri", file.uri.toString())
            putString("name", file.name)
            putString("signature", "${file.uri}|${file.sizeBytes}|${file.modifiedAt}")
        }

        fun show(manager: FragmentManager, file: LocalVideo) {
            if (manager.isStateSaved || manager.findFragmentByTag("download-image") != null) return
            ImagePreviewDialog().apply { arguments = photoArguments(file) }.show(manager, "download-image")
        }
    }
}
