package com.myAllVideoBrowser.util

/** Skip DPlayer's separate preroll and reveal the paused main video at its existing position. */
object PrerollAdBlocker {
    val JAVASCRIPT = """
        (function() {
            if (window !== window.top) return;
            function enabled() {
                try { return !!(window.AndroidBridge && window.AndroidBridge.shouldSkipPreroll(location.hostname)); }
                catch (_) { return false; }
            }
            function preparePreview(video) {
                if (!video) return;
                video.preload = 'auto';
                if (window.__superxVideoPreviewDisplay) window.__superxVideoPreviewDisplay.scan();
            }
            if (!window.__superxPrerollHook) {
                var wrapped = new WeakSet();
                function wrap(api) {
                    if (!api || typeof api.pickAdConfig !== 'function' ||
                        typeof api.attachPreRollAd !== 'function' ||
                        typeof api.patchVideoInline !== 'function' || wrapped.has(api)) return api;
                    try {
                        var pick = api.pickAdConfig, attach = api.attachPreRollAd;
                        api.pickAdConfig = function() {
                            var ad = pick.apply(this, arguments);
                            if (!ad || !enabled()) return ad;
                            var config = arguments[0];
                            if (config) {
                                config.autoplay = false;
                                config.preload = 'auto';
                            }
                            return ad;
                        };
                        api.attachPreRollAd = function(player) {
                            if (!enabled()) return attach.apply(this, arguments);
                            if (player) preparePreview(player.video);
                            return player;
                        };
                        wrapped.add(api);
                    } catch (_) {}
                    return api;
                }
                var descriptor = Object.getOwnPropertyDescriptor(window, 'DPLAYER_PREROLL_AD');
                if (!descriptor || (descriptor.configurable && !descriptor.get && !descriptor.set)) {
                    var current = wrap(window.DPLAYER_PREROLL_AD);
                    try {
                        Object.defineProperty(window, 'DPLAYER_PREROLL_AD', {
                            configurable: true, enumerable: true,
                            get: function() { return current; },
                            set: function(value) { current = wrap(value); }
                        });
                    } catch (_) { wrap(window.DPLAYER_PREROLL_AD); }
                } else wrap(window.DPLAYER_PREROLL_AD);
                window.__superxPrerollHook = true;
            }
            // Fallback for WebViews without document-start support or an already loaded page.
            if (enabled() && window.PlayerLoader && typeof window.PlayerLoader.getInstances === 'function') {
                try {
                    window.PlayerLoader.getInstances().forEach(function(player) {
                        if (!player || !player.__inPreRollAd || typeof player.__killAd !== 'function') return;
                        var video = player.video;
                        if (video) video.pause();
                        player.__killAd();
                        preparePreview(video);
                    });
                } catch (_) {}
            }
        })();
    """.trimIndent()
}
