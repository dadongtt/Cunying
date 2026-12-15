package com.myAllVideoBrowser.ui.main.player

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.Window
import android.view.WindowManager
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.model.LocalVideo
import com.myAllVideoBrowser.ui.main.base.BaseActivity
import com.myAllVideoBrowser.util.ext.addFragment
import com.myAllVideoBrowser.util.SharedPrefHelper
import java.util.UUID
import javax.inject.Inject

internal data class DownloadedVideo(val uri: Uri, val name: String)

class VideoPlayerActivity : BaseActivity() {
    companion object {
        private const val DOWNLOAD_QUEUE_ID = "download_queue_id"
        // Keep the library out of the intent. Only the launch in progress owns this snapshot.
        private var pendingQueue: Pair<String, List<DownloadedVideo>>? = null

        internal fun openDownload(context: Context, selected: LocalVideo, files: List<LocalVideo>) {
            val id = UUID.randomUUID().toString()
            val videos = if (files.any { it.uri == selected.uri }) files else listOf(selected)
            pendingQueue = id to videos.map { DownloadedVideo(it.uri, it.name) }
            try {
                context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
                    putExtra(DOWNLOAD_QUEUE_ID, id)
                    putExtra(VideoPlayerFragment.VIDEO_URL, selected.uri.toString())
                    putExtra(VideoPlayerFragment.VIDEO_NAME, selected.name)
                })
            } catch (error: RuntimeException) {
                pendingQueue = null
                throw error
            }
        }
    }

    @Inject lateinit var sharedPrefHelper: SharedPrefHelper
    private var playerOrientation: Int? = null

    internal fun takeDownloadQueue(): List<DownloadedVideo> {
        val pending = pendingQueue ?: return emptyList()
        if (intent.getStringExtra(DOWNLOAD_QUEUE_ID) != pending.first) return emptyList()
        pendingQueue = null
        return pending.second
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        playerOrientation = savedInstanceState?.takeIf { it.containsKey("player_orientation") }
            ?.getInt("player_orientation")
        requestedOrientation = playerOrientation ?: if (sharedPrefHelper.getIsLockPortrait()) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.player_content_frame)) { view, insets ->
            // Video keeps the whole black viewport. Only controls avoid cutouts/system bars.
            view.setPadding(0, 0, 0, 0)
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.findViewById<android.view.View>(R.id.toolbar)?.let { toolbar ->
                toolbar.setPadding(safe.left, 0, safe.right, 0)
                (toolbar.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.apply {
                    topMargin = safe.top
                    toolbar.layoutParams = this
                }
            }
            view.findViewById<android.view.View>(R.id.player_controls)?.let { controls ->
                (controls.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.apply {
                    leftMargin = safe.left; rightMargin = safe.right; bottomMargin = safe.bottom
                    controls.layoutParams = this
                }
            }
            insets
        }

        if (savedInstanceState == null) intent.extras?.let { addFragment(R.id.player_content_frame, it, ::VideoPlayerFragment) }
    }

    fun toggleOrientation() {
        val target = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        playerOrientation = target
        requestedOrientation = target
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) (supportFragmentManager.findFragmentById(R.id.player_content_frame) as? VideoPlayerFragment)?.restoreSystemBars()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        playerOrientation?.let { outState.putInt("player_orientation", it) }
        super.onSaveInstanceState(outState)
    }
}
