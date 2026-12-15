package com.myAllVideoBrowser.ui.main.player

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.widget.ImageButton
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView.SHOW_BUFFERING_ALWAYS
import com.myAllVideoBrowser.databinding.FragmentPlayerBinding
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.ui.main.base.BaseFragment
import com.myAllVideoBrowser.util.AppUtil
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.launch
import javax.inject.Inject
import androidx.core.net.toUri
import androidx.activity.addCallback
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat


@androidx.annotation.OptIn(UnstableApi::class)
class VideoPlayerFragment : BaseFragment() {

    companion object {
        const val VIDEO_URL = "video_url"
        const val VIDEO_HEADERS = "video_headers"
        const val VIDEO_NAME = "video_name"
        private const val FAST_FORWARD_SPEED = 3f
    }

    @Inject
    lateinit var viewModelFactory: ViewModelProvider.Factory

    @Inject
    lateinit var appUtil: AppUtil

    @Inject
    lateinit var okHttpClient: OkHttpProxyClient

    @Inject
    lateinit var sharedPrefHelper: SharedPrefHelper

    private var player: ExoPlayer? = null

    private lateinit var videoPlayerViewModel: VideoPlayerViewModel

    private lateinit var dataBinding: FragmentPlayerBinding
    private var isFullscreen = false
    private var audibleVolume = 1f
    private var playerMuted = false
    private var playbackBeforeFastForward: PlaybackParameters? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        videoPlayerViewModel =
            ViewModelProvider(this, viewModelFactory)[VideoPlayerViewModel::class.java]
        dataBinding = FragmentPlayerBinding.inflate(inflater, container, false)
        if (videoPlayerViewModel.downloadQueue.isEmpty()) {
            videoPlayerViewModel.downloadQueue = (activity as? VideoPlayerActivity)?.takeDownloadQueue().orEmpty()
        }

        arguments?.getString(VIDEO_HEADERS)?.let { rawHeaders ->
            try {
                val headers =
                    Json.parseToJsonElement(rawHeaders).jsonObject.mapValues { (_, value) ->
                        value.toString().removeSurrounding("\"")
                    }
                videoPlayerViewModel.videoHeaders.set(headers)
            } catch (_: Throwable) {
                videoPlayerViewModel.videoHeaders.set(emptyMap())
            }
        }
        val videoName = savedInstanceState?.getString(VIDEO_NAME) ?: arguments?.getString(VIDEO_NAME)
        videoName?.let { videoPlayerViewModel.videoName.set(it) }

        val videoUrlStr = savedInstanceState?.getString(VIDEO_URL) ?: arguments?.getString(VIDEO_URL)
        if (videoUrlStr.isNullOrEmpty()) {
            Toast.makeText(context, "Invalid Video URL", Toast.LENGTH_SHORT).show()
            handleClose()
            return dataBinding.root
        }

        val iUrl = try {
            val parsedUri = videoUrlStr.toUri()
            if (parsedUri.scheme == null) {
                throw Exception("Invalid URI scheme")
            }
            parsedUri
        } catch (_: Throwable) {
            Toast.makeText(context, "Malformed Video URL", Toast.LENGTH_SHORT).show()
            handleClose()
            return dataBinding.root
        }
        videoPlayerViewModel.videoUrl.set(iUrl)

        val url = videoPlayerViewModel.videoUrl.get() ?: Uri.EMPTY
        // The "Cookie" header will be passed here, but OkHttp using CookieJar
        val headers = videoPlayerViewModel.videoHeaders.get() ?: emptyMap()

        val mediaFactory = createMediaFactory(headers, url.toString().startsWith("http"))

        player = ExoPlayer.Builder(requireContext())
            .setRenderersFactory(createRenderFactory())
            .setMediaSourceFactory(mediaFactory)
            .build()
        audibleVolume = savedInstanceState?.getFloat("player_audible_volume", 1f) ?: 1f
        playerMuted = savedInstanceState?.getBoolean("player_muted") == true
        applyMuteState()
        player?.playbackParameters = PlaybackParameters(
            savedInstanceState?.getFloat("player_speed", 1f) ?: 1f,
            savedInstanceState?.getFloat("player_pitch", 1f) ?: 1f
        )

        dataBinding.apply {
            val currentBinding = this

            currentBinding.viewModel = videoPlayerViewModel
            currentBinding.toolbar.setNavigationOnClickListener(navigationIconClickListener)
            currentBinding.videoView.player = player
            currentBinding.playerControls.player = player
            currentBinding.playerControls.findViewById<ImageButton>(R.id.player_mute).setOnClickListener {
                val currentPlayer = player ?: return@setOnClickListener
                if (sharedPrefHelper.browserMuted.value) return@setOnClickListener
                if (!playerMuted && currentPlayer.volume > 0f) audibleVolume = currentPlayer.volume
                playerMuted = !playerMuted
                applyMuteState()
            }
            currentBinding.videoView.setShowBuffering(SHOW_BUFFERING_ALWAYS)
            currentBinding.playerControls.setOnFullScreenModeChangedListener { fullscreen ->
                setFullscreen(fullscreen)
            }
            currentBinding.playerControls.addVisibilityListener { visibility ->
                currentBinding.toolbar.visibility = visibility
            }
            currentBinding.playerControls.findViewById<ImageButton>(R.id.player_rotate).setOnClickListener {
                stopFastForward()
                (activity as? VideoPlayerActivity)?.toggleOrientation()
            }
            updateDownloadNavigation()
            bindVideoGestures()

            player?.addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady) stopFastForward()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                        stopFastForward()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (videoPlayerViewModel.videoUrl.get().toString().startsWith("http")) {
                        AlertDialog.Builder(requireContext())
                            .setTitle("Download Only")
                            .setMessage("This video supports only download.")
                            .setPositiveButton("OK") { dialog, _ ->
                                dialog.dismiss()
                                handleClose()
                            }
                            .show()
                    }
                    Toast.makeText(context, error.message, Toast.LENGTH_LONG).show()
                }
            })

            if (url != Uri.EMPTY) {
                try {
                    val mediaItem: MediaItem = MediaItem.fromUri(url)
                    val position = savedInstanceState?.getLong("player_position", C.TIME_UNSET) ?: C.TIME_UNSET
                    player?.setMediaItem(mediaItem, position)
                    player?.prepare()
                    player?.playWhenReady = savedInstanceState?.getBoolean("player_play_when_ready", true) ?: true
                } catch (e: Throwable) {
                    Toast.makeText(context, "Error loading video: ${e.message}", Toast.LENGTH_LONG).show()
                    handleClose()
                }
            }
        }

        return dataBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            sharedPrefHelper.browserMuted.collect { applyMuteState() }
        }
        handleBackPressed()
        handlePlayerEvents()
        setFullscreen(savedInstanceState?.getBoolean("player_fullscreen") == true)
        videoPlayerViewModel.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindVideoGestures() {
        val video = dataBinding.videoView
        val controls = dataBinding.playerControls
        video.setOnClickListener {
            if (controls.isFullyVisible) controls.hide() else controls.show()
        }
        val detector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent) = video.performClick()

            override fun onLongPress(e: MotionEvent) {
                val current = player ?: return
                val previous = current.playbackParameters
                if (!isResumed || !current.isPlaying || previous.speed >= FAST_FORWARD_SPEED) return
                playbackBeforeFastForward = previous
                current.playbackParameters = previous.withSpeed(FAST_FORWARD_SPEED)
                dataBinding.playerFastForwardHint.visibility = View.VISIBLE
            }
        })
        detector.setOnDoubleTapListener(null)
        video.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> stopFastForward()
            }
            true
        }
    }

    private fun stopFastForward() {
        val previous = playbackBeforeFastForward ?: return
        playbackBeforeFastForward = null
        player?.playbackParameters = previous
        dataBinding.playerFastForwardHint.visibility = View.GONE
    }

    override fun onPause() {
        stopFastForward()
        super.onPause()
    }

    override fun onDestroyView() {
        stopFastForward()
        activity?.let { appUtil.showSystemUI(it.window, dataBinding.root) }
        dataBinding.videoView.setOnTouchListener(null)
        videoPlayerViewModel.stop()
        dataBinding.playerControls.player = null
        dataBinding.videoView.player = null
        player?.release()
        player = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(VIDEO_URL, videoPlayerViewModel.videoUrl.get()?.toString())
        outState.putString(VIDEO_NAME, videoPlayerViewModel.videoName.get())
        outState.putBoolean("player_fullscreen", isFullscreen)
        outState.putBoolean("player_muted", playerMuted)
        outState.putFloat("player_audible_volume", audibleVolume)
        player?.let { current ->
            val parameters = playbackBeforeFastForward ?: current.playbackParameters
            outState.putLong("player_position", current.currentPosition)
            outState.putBoolean("player_play_when_ready", current.playWhenReady)
            outState.putFloat("player_speed", parameters.speed)
            outState.putFloat("player_pitch", parameters.pitch)
        }
        super.onSaveInstanceState(outState)
    }

    private fun updateDownloadNavigation() {
        val queue = videoPlayerViewModel.downloadQueue
        val current = queue.indexOfFirst { it.uri == videoPlayerViewModel.videoUrl.get() }
        val previous = queue.getOrNull(current - 1)
        val next = if (current >= 0) queue.getOrNull(current + 1) else null
        bindDownloadNavigation(R.id.player_previous_video, current >= 0, previous)
        bindDownloadNavigation(R.id.player_next_video, current >= 0, next)
    }

    private fun bindDownloadNavigation(buttonId: Int, visible: Boolean, target: DownloadedVideo?) {
        dataBinding.playerControls.findViewById<ImageButton>(buttonId).apply {
            visibility = if (visible) View.VISIBLE else View.GONE
            isEnabled = target != null
            alpha = if (isEnabled) 1f else .33f
            setOnClickListener(if (target == null) null else View.OnClickListener { playDownload(target) })
        }
    }

    private fun playDownload(video: DownloadedVideo) {
        val current = player ?: return
        stopFastForward()
        videoPlayerViewModel.videoUrl.set(video.uri)
        videoPlayerViewModel.videoName.set(video.name)
        current.setMediaItem(MediaItem.fromUri(video.uri))
        current.prepare()
        current.playWhenReady = true
        updateDownloadNavigation()
    }

    private fun applyMuteState() {
        val current = player ?: return
        val browserMuted = sharedPrefHelper.browserMuted.value
        val muted = browserMuted || playerMuted
        current.volume = if (muted) 0f else audibleVolume.coerceIn(0.01f, 1f)
        dataBinding.playerControls.findViewById<ImageButton>(R.id.player_mute).apply {
            setImageResource(if (muted) R.drawable.player_volume_off else R.drawable.player_volume_on)
            contentDescription = getString(when {
                browserMuted -> R.string.player_muted_by_browser
                muted -> R.string.player_unmute
                else -> R.string.player_mute
            })
            isEnabled = !browserMuted
            isSelected = muted
        }
    }

    private val navigationIconClickListener = View.OnClickListener {
        handleClose()
    }

    private fun handlePlayerEvents() {
        videoPlayerViewModel.stopPlayerEvent.observe(viewLifecycleOwner) {
            player?.stop()
        }
    }

    private fun createRenderFactory(): RenderersFactory {
        return DefaultRenderersFactory(requireContext().applicationContext)
            .setExtensionRendererMode(EXTENSION_RENDERER_MODE_PREFER)
            .setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                var decoderInfos =
                    MediaCodecSelector.DEFAULT
                        .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                if (MimeTypes.VIDEO_H264 == mimeType) {
                    decoderInfos = ArrayList(decoderInfos)
                    decoderInfos.reverse()
                }
                decoderInfos
            }
    }

    private fun createMediaFactory(
        headers: Map<String, String>,
        isHttp: Boolean
    ): DefaultMediaSourceFactory {
        val dataSourceFactory: DataSource.Factory = if (isHttp) {
            OkHttpDataSource.Factory(okHttpClient.getProxyOkHttpClient())
                .setDefaultRequestProperties(headers)
        } else {
            DefaultDataSource.Factory(requireContext())
        }

        return DefaultMediaSourceFactory(requireContext()).setDataSourceFactory(dataSourceFactory)
    }

    private fun handleBackPressed() {
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) {
            if (isFullscreen) setFullscreen(false) else handleClose()
        }
    }

    private fun handleClose() {
        videoPlayerViewModel.stop()
        activity?.finish()
    }

    fun restoreSystemBars() {
        if (view == null) return
        val window = requireActivity().window
        if (isFullscreen) {
            WindowInsetsControllerCompat(window, dataBinding.root).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        } else {
            appUtil.hideSystemUI(window, dataBinding.root)
        }
        androidx.core.view.ViewCompat.requestApplyInsets(requireActivity().findViewById(R.id.player_content_frame))
    }

    private fun setFullscreen(fullscreen: Boolean) {
        isFullscreen = fullscreen
        restoreSystemBars()
        dataBinding.playerControls.updateIsFullscreen(fullscreen)
        dataBinding.playerControls.showTimeoutMs = if (fullscreen) 3000 else 0
        dataBinding.playerControls.show()
    }
}
