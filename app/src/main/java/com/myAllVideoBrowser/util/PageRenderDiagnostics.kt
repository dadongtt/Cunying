package com.myAllVideoBrowser.util

import android.os.Build
import android.os.SystemClock
import android.view.View
import android.webkit.WebView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/** Counters and sample limits share one document generation across UI and request threads. */
internal class BrowserDiagnosticBudget {
    private var url = ""
    private var generation = 0L
    private val samples = mutableMapOf<String, Int>()
    private val blocked = mutableMapOf<String, Int>()
    @Synchronized fun document(value: String, force: Boolean = false): Long {
        if (force || value != url) { url = value; generation++; samples.clear(); blocked.clear() }
        return generation
    }
    @Synchronized fun current() = generation
    @Synchronized fun take(category: String, limit: Int): Boolean {
        val count = samples[category] ?: 0
        if (count >= limit) return false
        samples[category] = count + 1
        return true
    }
    @Synchronized fun sampleBlock(type: String, mainFrame: Boolean): Boolean {
        blocked[type] = (blocked[type] ?: 0) + 1
        if (mainFrame) return take("main_block", 3)
        return when (type) {
            "script", "stylesheet", "image", "media" -> take("ad_sample:$type", 1)
            else -> false
        }
    }
    @Synchronized fun blockedCounts() = blocked.toMap()
    fun takeDomSnapshot(event: String): Boolean = when (event) {
        "attach", "visited_history", "page_commit", "page_finish" -> false
        "resume" -> take("dom_resume", 1)
        else -> true
    }
    fun takeResourceError(url: String, main: Boolean?): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(java.util.Locale.ROOT)
        val core = path.endsWith(".js") || path.endsWith(".css")
        return take(when { main == true -> "main_errors"; core -> "core_errors"; else -> "resource_errors" }, 6)
    }
}

/** Read-only, event-driven diagnostics. No page repair, reload, style changes or pixel polling. */
class PageRenderDiagnostics(private val tab: String) {
    private val budget = BrowserDiagnosticBudget()
    private val historyChecks = AtomicLong()
    private val trace = BrowserNavigationTrace { SystemClock.elapsedRealtime() }
    private val pending = mutableListOf<Pair<WebView, Runnable>>()
    private var inspectionToken = 0L
    private var viewId = 0
    private var routeAtPause: String? = null
    private var documentUrl = ""
    private var domInFlight = false
    private fun prefix(generation: Long = budget.current()) = "tab=$tab view=$viewId doc=$generation resume=${trace.resumeNumber()}"
    private fun route() = runCatching { DownloadDeviceState.networkSnapshot(ContextUtils.getApplicationContext()) }
        .getOrDefault("network=unknown")
    private fun device() = runCatching { DownloadDeviceState.snapshot(ContextUtils.getApplicationContext()) }
        .getOrDefault("deviceState=unknown")

    private fun cancelChecks(invalidateInspections: Boolean = true) {
        if (invalidateInspections) inspectionToken++
        historyChecks.incrementAndGet()
        pending.forEach { (view, task) -> view.removeCallbacks(task) }
        pending.clear()
    }

    private fun post(view: WebView, delay: Long, detailedOnly: Boolean = true, block: () -> Unit) {
        if (pending.size >= 10) return
        val token = inspectionToken
        lateinit var task: Runnable
        task = Runnable {
            pending.removeAll { it.second === task }
            if (token == inspectionToken && DiagnosticSettings.enabled &&
                (!detailedOnly || DiagnosticSettings.detailed) && trace.isActive() &&
                view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE) block()
        }
        pending.add(view to task)
        if (!view.postDelayed(task, delay)) pending.removeAll { it.second === task }
    }

    private fun waitChecks(view: WebView, delays: List<Long>) {
        val generation = budget.current()
        delays.forEach { delay -> post(view, delay, detailedOnly = false) {
            if (generation == budget.current() && view.progress < 100)
                capture(view, "loading_check_$delay", detail = "inspectionOnly=true completedResourcesOnly=true")
        } }
    }

    fun action(reason: String, source: String? = null, view: WebView? = null, targetHost: String? = null) {
        cancelChecks()
        if (!DiagnosticSettings.enabled) return
        trace.noteAction(reason, source)
        val target = targetHost?.let { " targetHost=$it" }.orEmpty()
        AppLogger.browserSummary { "${prefix()} event=navigation_action reason=$reason$target ${trace.summary()}" }
        if (view != null) post(view, 8000L, detailedOnly = false) {
            AppLogger.browserSummary { "${prefix()} event=waiting_for_page_start$target progress=${view.progress} ${trace.summary()}" }
        }
    }

    fun begin(view: WebView, url: String) {
        cancelChecks()
        if (!DiagnosticSettings.enabled) return
        if (DiagnosticSettings.detailed) {
            val blocked = budget.blockedCounts()
            if (blocked.isNotEmpty()) AppLogger.browser("${prefix()} event=previous_document blocked=$blocked")
        }
        budget.document(url, force = true)
        documentUrl = url
        trace.begin()
        viewId = System.identityHashCode(view)
        capture(view, "page_start", expected = url, dom = false)
        waitChecks(view, listOf(8000L, 30000L))
    }

    fun blocked(url: String, source: String, type: String, mainFrame: Boolean) {
        if (!DiagnosticSettings.detailed) return
        if (budget.sampleBlock(type, mainFrame))
            AppLogger.browser("${prefix()} event=ad_block main=$mainFrame type=$type source=$source request=$url")
    }

    fun resourceError(url: String, mainFrame: Boolean?, description: String) {
        if (!DiagnosticSettings.enabled) return
        val path = url.substringBefore('?').lowercase(java.util.Locale.ROOT)
        if (!DiagnosticSettings.detailed && mainFrame == false && !path.endsWith(".js") && !path.endsWith(".css")) return
        if (mainFrame == true) trace.failed()
        if (budget.takeResourceError(url, mainFrame))
            AppLogger.browserError { "${prefix()} event=request_error main=$mainFrame request=$url " +
                "${DiagnosticRedactor.resourceLabel(url)} reportedCancellation=${description.contains("ERR_ABORTED")} " +
                "attribution=callback_context ${trace.summary()} detail=${description.take(350)}" }
    }

    fun console(level: String, message: String, source: String, line: Int) {
        if (!DiagnosticSettings.enabled || !DiagnosticSettings.detailed && level != "ERROR") return
        if (budget.take("console:$level", if (level == "ERROR") 6 else 3))
            if (level == "ERROR") AppLogger.browserError { "${prefix()} event=console level=$level source=$source line=$line message=${message.take(450)}" }
            else AppLogger.browser("${prefix()} event=console level=$level source=$source line=$line message=${message.take(450)}")
    }

    fun history(view: WebView, expected: String) {
        if (!DiagnosticSettings.detailed) return
        val token = historyChecks.incrementAndGet()
        AppLogger.browser("${prefix()} event=history_requested expected=$expected")
        for (delay in listOf(600L, 2200L)) post(view, delay) {
            if (!DiagnosticSettings.detailed || token != historyChecks.get() || !view.isAttachedToWindow) return@post
            capture(view, "history_check_$delay", expected, visual = true)
        }
    }

    fun capture(view: WebView, event: String, expected: String = "", dom: Boolean = true, visual: Boolean = false, detail: String = "") {
        if (!DiagnosticSettings.enabled) { cancelChecks(); return }
        val lifecycle = event in setOf("pause", "detach", "resume")
        var gap: Long? = null
        if (lifecycle) cancelChecks()
        // A commit snapshot may still be in flight when the same document finishes loading.
        if (event == "page_finish") cancelChecks(invalidateInspections = false)
        when (event) {
            "pause", "detach" -> trace.pause()
            "resume" -> gap = trace.resume()
            "page_finish" -> trace.finish()
        }
        val milestone = event in setOf("page_start", "page_commit", "page_finish")
        val loadingCheck = event.startsWith("loading_check_")
        if (event == "page_commit") {
            AppLogger.browserSummary { "${prefix()} event=page_commit url=${expected.ifEmpty { documentUrl }} " +
                "progress=${view.progress} ${trace.summary()}" }
        } else if (lifecycle || milestone) {
            val route = route()
            val changed = if (event == "resume" && routeAtPause != null &&
                route != "network=unknown" && routeAtPause != "network=unknown") (routeAtPause != route).toString() else "unknown"
            AppLogger.browserSummary { "${prefix()} event=${event}_summary url=${expected.ifEmpty { documentUrl }} " +
                "progress=${view.progress} ${trace.summary()} sincePauseMs=${gap ?: -1} networkChangedAtSamples=$changed $route ${device()}" }
            if (event == "pause" || event == "detach") routeAtPause = route
        }
        if (!DiagnosticSettings.detailed) {
            if (loadingCheck) AppLogger.browserSummary {
                "${prefix()} event=$event url=$documentUrl progress=${view.progress} ${trace.summary()}"
            }
            if (event == "resume") waitChecks(view, listOf(2000L))
            return
        }
        runCatching {
        // Resuming the same document must retain its navigation identity and resource error budget.
        val generation = budget.document(if (event == "page_start") expected else view.url.orEmpty())
        if (!lifecycle && !loadingCheck && !budget.take("event:$event", 3)) return
        viewId = System.identityHashCode(view)
        val callbackToken = inspectionToken
        if (!milestone) {
            val history = view.copyBackForwardList()
            AppLogger.browser("${prefix(generation)} event=$event url=${view.url} expected=$expected " +
                "readyProgress=${view.progress} attached=${view.isAttachedToWindow} shown=${view.isShown} " +
                "visibility=${view.visibility} window=${view.windowVisibility} layer=${view.layerType} hw=${view.isHardwareAccelerated} " +
                "size=${view.width}x${view.height} contentHeight=${view.contentHeight} scale=${view.scale} " +
                "scroll=${view.scrollX},${view.scrollY} nativeHistory=${history.currentIndex}/${history.size} " +
                "blocked=${budget.blockedCounts()} domPending=$domInFlight ${trace.summary()} detail=${detail.take(300)}")
        }
        val visible = trace.isActive() && view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE
        if (dom && visible && !domInFlight && (expected.isEmpty() || expected == view.url) &&
            budget.takeDomSnapshot(event)) {
            val started = SystemClock.uptimeMillis()
            var received = false
            domInFlight = true
            val script = if (loadingCheck || event.startsWith("history_check_"))
                detailedSnapshot else normalSnapshot
            runCatching { view.evaluateJavascript(script) { result ->
                received = true
                domInFlight = false
                if (!DiagnosticSettings.detailed || generation != budget.current() || callbackToken != inspectionToken || !trace.isActive()) return@evaluateJavascript
                AppLogger.browser("${prefix(generation)} event=dom_$event elapsedMs=${SystemClock.uptimeMillis()-started} data=${result?.take(3200)}")
            } }.onFailure { received = true; domInFlight = false; AppLogger.browser("${prefix(generation)} event=dom_unavailable reason=${it.javaClass.simpleName}") }
            post(view, 2500) {
                if (DiagnosticSettings.detailed && !received && generation == budget.current() && view.isAttachedToWindow)
                    AppLogger.browser("${prefix(generation)} event=dom_timeout trigger=$event requestPending=true suppressedFurtherSnapshots=true")
            }
        }
        if (visual && visible && Build.VERSION.SDK_INT >= 23 && budget.take("visual", 3)) {
            var received = false
            runCatching { view.postVisualStateCallback(SystemClock.uptimeMillis(), object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    received = true
                }
            }) }.onFailure { received = true; AppLogger.browser("${prefix(generation)} event=visual_unavailable reason=${it.javaClass.simpleName}") }
            post(view, 2500) {
                if (DiagnosticSettings.detailed && !received && generation == budget.current() && view.isAttachedToWindow)
                    AppLogger.browser("${prefix(generation)} event=visual_timeout trigger=$event")
            }
        }
        if (event == "resume") waitChecks(view, listOf(2000L))
        }.onFailure { AppLogger.browser("${prefix()} event=diagnostic_unavailable trigger=$event reason=${it.javaClass.simpleName}") }
    }

    suspend fun captureForExport(view: WebView) {
        if (!DiagnosticSettings.enabled || !view.isAttachedToWindow || !view.isShown ||
            view.windowVisibility != View.VISIBLE) return
        val url = view.url ?: return
        if (!PageVisitHistory.valid(url)) return
        val generation = budget.current()
        val token = inspectionToken
        val identity = "tab=$tab view=${System.identityHashCode(view)} doc=$generation resume=${trace.resumeNumber()}"
        AppLogger.browserSummary {
            "$identity event=export_page url=$url progress=${view.progress} scroll=${view.scrollX},${view.scrollY} " +
                "size=${view.width}x${view.height} contentHeight=${view.contentHeight} " +
                "pixels=unmeasured ${trace.summary()}"
        }
        val snapshot = withTimeoutOrNull(300L) {
            suspendCancellableCoroutine<String> { result ->
                runCatching {
                    view.evaluateJavascript(exportSnapshot) { data ->
                        if (result.isActive) result.resume(data.orEmpty())
                    }
                }.onFailure { if (result.isActive) result.resume("") }
            }
        }
        if (!DiagnosticSettings.enabled) return
        AppLogger.browserSummary {
            val outcome = when {
                token != inspectionToken || generation != budget.current() || url != view.url -> "page_changed"
                snapshot == null -> "timeout"
                !snapshot.startsWith("{") -> "unavailable"
                else -> "complete data=${snapshot.take(3200)}"
            }
            "$identity event=export_page_snapshot result=$outcome"
        }
    }

    fun rendererGone(crashed: Boolean?, priority: Int?) {
        cancelChecks()
        if (!DiagnosticSettings.enabled) return
        trace.failed()
        AppLogger.browserError { "${prefix()} event=renderer_gone crashed=$crashed priority=$priority blocked=${budget.blockedCounts()} ${trace.summary()} ${device()}" }
    }

    companion object {
        private val snapshotFunction = """
            (function(detailed, captureImages){
                function shape(e){
                    if(!e)return null;
                    var s=getComputedStyle(e),r=e.getBoundingClientRect();
                    return {tag:e.tagName,id:e.id.slice(0,80),classes:typeof e.className==='string'?e.className.slice(0,80):'',
                        display:s.display,visibility:s.visibility,opacity:s.opacity,position:s.position,z:s.zIndex,
                        contentVisibility:s.contentVisibility,background:s.backgroundColor,
                        rect:[Math.round(r.x),Math.round(r.y),Math.round(r.width),Math.round(r.height)]};
                }
                var body=document.body,root=document.documentElement;
                var nodes=[root,body,document.getElementById('wrap'),document.getElementById('body'),
                    document.querySelector('main'),document.querySelector('article:not(.ad-item)')].filter(Boolean);
                var own=document.getElementById('superx-page-ad-style'),hits=[];
                if(own&&own.sheet)try{
                    Array.from(own.sheet.cssRules).forEach(function(rule){
                        if(!rule.selectorText)return;
                        nodes.forEach(function(node){
                            for(var e=node;e&&e.nodeType===1;e=e.parentElement){
                                if(e.matches(rule.selectorText)){
                                    if(hits.length<3)hits.push({node:node.id||node.tagName,hiddenBy:rule.selectorText.slice(0,150)});
                                    break;
                                }
                            }
                        });
                    });
                }catch(_){}
                var nav=performance.getEntriesByType('navigation')[0];
                function offset(n){return n>0?Math.round(n):-1;}
                function span(a,b){return typeof a==='number'&&typeof b==='number'&&b>0&&b>=a?Math.round((b-a)*10)/10:-1;}
                var timing=nav?{type:nav.type,origin:performance.timeOrigin,redirects:nav.redirectCount,
                    fetchStartMs:nav.fetchStart,requestStartMs:nav.requestStart,responseStartMs:nav.responseStart,
                    dnsStartMs:offset(nav.domainLookupStart),dnsEndMs:offset(nav.domainLookupEnd),
                    connectStartMs:offset(nav.connectStart),connectEndMs:offset(nav.connectEnd),
                    tlsStartMs:offset(nav.secureConnectionStart),
                    protocol:nav.nextHopProtocol||'unknown',dnsMs:span(nav.domainLookupStart,nav.domainLookupEnd),
                    connectMs:span(nav.connectStart,nav.connectEnd),tlsMs:nav.secureConnectionStart>0?span(nav.secureConnectionStart,nav.connectEnd):-1,
                    ttfbMs:span(nav.requestStart,nav.responseStart),htmlMs:span(nav.responseStart,nav.responseEnd),
                    responseEndMs:nav.responseEnd||-1,domMs:nav.domInteractive||-1,loadMs:nav.loadEventEnd||-1,
                    transfer:nav.transferSize,encoded:nav.encodedBodySize,status:nav.responseStatus||0,
                    timingUnavailableValue:-1}:null;
                var slowest=[];
                performance.getEntriesByType('resource').forEach(function(r){
                    if(r.responseEnd<=0||(!/\.(js|css)([?#]|$)/i.test(r.name)&&r.duration<=1000))return;
                    if(slowest.length===4&&r.duration<=slowest[3].duration)return;
                    slowest.push(r);
                    slowest.sort(function(a,b){return b.duration-a.duration;});
                    if(slowest.length>4)slowest.pop();
                });
                var resources=slowest.map(function(r){
                    var p='',host='';
                    try{
                        var address=new URL(r.name);
                        if(address.protocol==='https:'||address.protocol==='http:'){
                            p=address.pathname;
                            host=address.hostname.slice(0,253);
                        }
                    }catch(_){}
                    var core=/\.(js|css)$/i.test(p);
                    return {name:core?p.split('/').pop().replace(/[^A-Za-z0-9._-]/g,'_').slice(0,96):'hidden',
                        host:host,type:r.initiatorType,startMs:Math.round(r.startTime),endMs:Math.round(r.responseEnd),
                        ms:Math.round(r.duration),transfer:r.transferSize,status:r.responseStatus||0};
                });
                var result={url:/^https?:$/.test(location.protocol)?location.href.slice(0,512):location.protocol,
                    ready:document.readyState,hidden:document.hidden,bodyPresent:!!body,
                    viewport:[innerWidth,innerHeight],scroll:[scrollX,scrollY],
                    articles:document.querySelectorAll('article:not(.ad-item)').length,
                    images:document.images.length,adStyle:!!own,cleanerHidesContent:hits,
                    timing:timing,resources:resources,resourcesScope:'completed_only_transfer_zero_not_proof_of_cache',
                    covering:document.elementsFromPoint(innerWidth/2,innerHeight/2).slice(0,detailed?3:1).map(shape)};
                if(detailed){
                    result.children=body?body.children.length:0;
                    result.nodes=nodes.map(shape);
                    while(JSON.stringify(result).length>3000&&result.nodes.length>2)result.nodes.splice(2,1);
                    if(JSON.stringify(result).length>3000)result.covering=result.covering.slice(0,1);
                }
                if(captureImages){
                    var count={loaded:0,waiting:0,noSource:0,failed:0,scanned:0,scanLimitReached:false};
                    var images=document.images,limit=Math.min(images.length,1000);
                    for(var i=0;i<limit;i++){
                        var img=images[i],rect=img.getBoundingClientRect();
                        if(rect.width<=0||rect.height<=0||rect.right<=0||rect.bottom<=0||
                            rect.left>=innerWidth||rect.top>=innerHeight)continue;
                        var visibility=getComputedStyle(img).visibility;
                        if(visibility==='hidden'||visibility==='collapse')continue;
                        if(!img.currentSrc&&!img.getAttribute('src')&&!img.getAttribute('srcset'))count.noSource++;
                        else if(!img.complete)count.waiting++;
                        else if(img.naturalWidth>0)count.loaded++;
                        else count.failed++;
                    }
                    count.scanned=limit;
                    count.scanLimitReached=limit<images.length;
                    result.viewportImages=count;
                }
                while(JSON.stringify(result).length>3000&&result.resources.length)result.resources.pop();
                return result;
            })
        """.trimIndent()
        private val normalSnapshot = "$snapshotFunction(false, false)"
        private val detailedSnapshot = "$snapshotFunction(true, false)"
        private val exportSnapshot = "$snapshotFunction(false, true)"
    }
}
