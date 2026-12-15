package com.myAllVideoBrowser.util

import kotlin.math.abs

/** Recognizes one intentional horizontal swipe, with no history or page loading of its own. */
class HistorySwipeGesture(private val slop: Float, private val distance: Float) {
    private var startX = 0f
    private var startY = 0f
    private var startTime = 0L
    private var active = false
    private var rejected = false
    private var claimedOffset: Int? = null
    var vertical = false
        private set

    fun start(x: Float, y: Float, time: Long) {
        startX=x; startY=y; startTime=time; active=true; rejected=false; claimedOffset=null; vertical=false
    }

    fun move(x: Float, y: Float, time: Long, pointers: Int, targetAllowed: () -> Boolean,
        historyAvailable: (Int) -> Boolean): Boolean {
        if (!active || rejected) return false
        if (pointers != 1 || time-startTime > 900) { cancel(); return false }
        val dx=x-startX; val dy=y-startY
        if (claimedOffset != null) return true
        if (abs(dy)>slop && abs(dy)>=abs(dx)) { vertical=true; rejected=true; return false }
        if (abs(dx)<=slop || abs(dx)<abs(dy)*1.8f || !targetAllowed()) return false
        val offset=if(dx>0)-1 else 1
        if (!historyAvailable(offset)) return false
        claimedOffset=offset
        return true
    }

    fun end(x: Float, y: Float, time: Long): Int? {
        val dx=x-startX; val dy=y-startY
        val offset=claimedOffset?.takeIf {
            active && !rejected && time-startTime<=900 && abs(dx)>=distance && abs(dx)>=abs(dy)*1.8f &&
                it==if(dx>0)-1 else 1
        }
        cancel()
        return offset
    }

    fun cancel() { active=false; rejected=true; claimedOffset=null }

    companion object {
        /** Read only the hit target; never install a second gesture listener in the webpage. */
        fun targetGuardScript(x: Float, y: Float, width: Int) = """
            (function(){
                if(!document.documentElement || (window.visualViewport&&window.visualViewport.scale>1.05))return true;
                if(document.documentElement.scrollWidth>innerWidth+8)return true;
                var scale=innerWidth/$width,el=document.elementFromPoint($x*scale,$y*scale);
                if(!el)return true;
                for(var i=0;el&&i<40;i++,el=el.parentElement){
                    if(el.matches('video,audio,input,textarea,select,button,iframe,[contenteditable]:not([contenteditable="false"]),[role="slider"],[role="tablist"],.dplayer,.artplayer,.video-js,.plyr,.xgplayer,.jwplayer,.prism-player,.media-player,.swiper,.swiper-container,.slick-slider,.carousel'))return true;
                    var s=getComputedStyle(el);
                    if(s.touchAction==='none'||s.touchAction.indexOf('pan-x')>=0)return true;
                    if(el.scrollWidth>el.clientWidth+8 && /auto|scroll|overlay/.test(s.overflowX))return true;
                }
                return false;
            })()
        """.trimIndent()
    }
}
