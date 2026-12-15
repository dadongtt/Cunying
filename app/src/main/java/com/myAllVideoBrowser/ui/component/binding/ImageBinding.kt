package com.myAllVideoBrowser.ui.component.binding

import androidx.databinding.BindingAdapter
import android.graphics.Bitmap
import android.widget.ImageView
import com.bumptech.glide.Glide
import com.myAllVideoBrowser.R

object ImageBinding {

    @BindingAdapter("imageUrl")
    @JvmStatic
    fun ImageView.loadImage(url: String?) {
        Glide.with(context).load(url).into(this)
    }

    @BindingAdapter("favicon")
    @JvmStatic
    fun ImageView.loadFavicon(url: String?) {
        Glide.with(context)
            .load(url)
            .placeholder(R.drawable.ic_browser)
            .error(R.drawable.ic_browser)
            .circleCrop()
            .into(this)
    }

    @BindingAdapter("bitmap")
    @JvmStatic
    fun ImageView.setImageBitmap(bitmap: Bitmap?) {
        bitmap?.let { setImageBitmap(it) }
    }

    @BindingAdapter("android:src")
    @JvmStatic
    fun setImageResource(imageView: ImageView, resource: Int) {
        imageView.setImageResource(resource)
    }

    @BindingAdapter("srcCompat")
    @JvmStatic
    fun setSrcCompatResource(imageView: ImageView, resource: Int) {
        imageView.setImageResource(resource)
    }
}
