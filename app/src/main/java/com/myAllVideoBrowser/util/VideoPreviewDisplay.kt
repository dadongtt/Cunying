package com.myAllVideoBrowser.util

/** Display an already buffered paused frame. Network failures remain the website player's responsibility. */
object VideoPreviewDisplay {
    val JAVASCRIPT = """
        (function () {
            if (window !== window.top) return;
            if (window.__superxVideoPreviewDisplay) { window.__superxVideoPreviewDisplay.scan(); return; }
            var shown = new WeakMap();
            function reveal(player) {
                var video = player && player.video, hls = player && player.hls;
                if (!video || !hls || document.hidden || video.isConnected === false || player.__inPreRollAd ||
                    !video.paused || video.seeking || video.readyState < 2 || !Number.isFinite(video.duration) ||
                    video.poster || (player.options && player.options.video && player.options.video.pic)) return;
                var source = video.currentSrc || video.src, previous = shown.get(video);
                if (previous && previous.source === source && previous.hls === hls) return;
                var time = video.currentTime;
                for (var i = 0; i < video.buffered.length; i++) {
                    if (time < video.buffered.start(i) || time >= video.buffered.end(i)) continue;
                    shown.set(video, {source: source, hls: hls});
                    // Same-position seek removes WebView's default poster only after a frame exists.
                    try { video.currentTime = time; } catch (_) { shown.delete(video); }
                    return;
                }
            }
            function scan(video) {
                if (document.hidden || !window.PlayerLoader || typeof window.PlayerLoader.getInstances !== 'function') return;
                try {
                    window.PlayerLoader.getInstances().forEach(function (player) {
                        if (!video || (player && player.video === video)) reveal(player);
                    });
                } catch (_) {}
            }
            function ready(event) { if (event.target && event.target.tagName === 'VIDEO') scan(event.target); }
            document.addEventListener('loadedmetadata', function (event) {
                if (event.target && event.target.tagName === 'VIDEO') { shown.delete(event.target); scan(event.target); }
            }, true);
            document.addEventListener('loadeddata', ready, true);
            document.addEventListener('canplay', ready, true);
            document.addEventListener('seeked', ready, true);
            document.addEventListener('visibilitychange', function () { scan(); });
            document.addEventListener('DOMContentLoaded', function () { scan(); }, {once: true});
            window.__superxVideoPreviewDisplay = {scan: scan};
            scan();
        })();
    """.trimIndent()
}
