package com.myAllVideoBrowser.util

/** Match explicitly tagged ads and collapse only wrappers that contain ads alone. */
object PageAdCleaner {
    val JAVASCRIPT = """
        (function applyPageAdStyle() {
            if (window !== window.top) return;
            if (!document.documentElement) {
                document.addEventListener('DOMContentLoaded', applyPageAdStyle, {once: true});
                return;
            }
            var id = 'superx-page-ad-style';
            var style = document.getElementById(id);
            var enabled = false;
            try {
                enabled = window.AndroidBridge && window.AndroidBridge.shouldCleanPageAds(location.hostname);
            } catch (_) {}
            if (!enabled) {
                if (style) style.remove();
                return;
            }
            if (style) return;
            var banner = 'a[data-event="ad_click"][data-ad_type="banner"]:is(' +
                '[data-ad_slot_key="article_top_ads"],[data-ad_slot_key="article_bottom_ads"],' +
                '[data-ad_slot_key="horizontal_ads"][data-page_key="home_bottom"])';
            var block = 'section.horizontal-block';
            var otherContent = ':not(' + banner + ',script,style)';
            var section = block + ':has(> ' + banner + '):not(:has(> ' + otherContent + '))';
            var wrapper = 'div:has(> ' + block + ':only-child > ' + banner +
                '):not(:has(> ' + block + ' > ' + otherContent + '))';
            var markedAd = 'a[data-event="ad_click"][data-ad_type="banner"]';
            var topText = markedAd + '[data-ad_slot_key="article_top_txt"][data-page_key="text_top_apps"]';
            var bottomApps = markedAd + '[data-ad_slot_key="article_bottom_btn_ads"][data-page_key="article_bottom_apps"]';
            var listAd = markedAd + '[data-ad_slot_key="post_list"][data-page_key="post_list"]';
            var listCard = 'article.ad-item:has(> ' + listAd + ' > .post-card[id^="ad-card-"])' +
                ':not(:has(> :not(' + listAd + ')))';
            var promotionGroups = [
                '.txt-apps:has(> ' + topText + '):not(:has(> :not(' + topText + ')))',
                '.article-bottom-apps:has(> ' + bottomApps + '):not(:has(> :not(' + bottomApps + ')))',
                '.ads-title:has(+ .article-bottom-apps > ' + bottomApps + ')' +
                    ':not(:has(+ .article-bottom-apps > :not(' + bottomApps + ')))'
            ];
            var popup = '.recommend-layer:has(> .recommend-wrapper .recommend-card .media-box > ' +
                'img[data-event="ad_click"][data-ad_slot_key="home_pop_ads"])';
            style = document.createElement('style');
            style.id = id;
            // CSS also handles dynamically added ads without rescanning the page.
            style.textContent = [banner, section, wrapper, popup, '#adFloat.xqbj-component-adfloat',
                '.txt-apps > ' + topText, '.article-bottom-apps > ' + bottomApps, listCard
            ].concat(promotionGroups).map(function (selector) {
                return selector + ' { display: none !important; }';
            }).join('\n');
            (document.head || document.documentElement).appendChild(style);
        })();
    """.trimIndent()
}
