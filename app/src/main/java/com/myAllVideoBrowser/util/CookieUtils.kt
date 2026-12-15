package com.myAllVideoBrowser.util

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import com.google.common.net.InternetDomainName
import com.myAllVideoBrowser.ui.main.home.browser.BrowserFragment
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.util.Date


object CookieUtils {
    val chromeDefaultPathApi29More: String
        get() = "${ContextUtils.getApplicationContext().filesDir.parentFile}/app_webview/Default/"
    val chromeDefaultPathApi28Less: String
        get() = "${ContextUtils.getApplicationContext().filesDir.parentFile}/app_webview/"

    fun webResourceRequestToOkHttpRequest(
        webResourceRequest: WebResourceRequest,
        pageUrl: String? = null,
        pageUserAgent: String? = null,
        usesWebViewCookies: Boolean = false,
    ): Request? {
        val url = webResourceRequest.url.toString().toHttpUrlOrNull() ?: return null
        val method = webResourceRequest.method
        val requestHeaders = webResourceRequest.requestHeaders.toMutableMap()

        val referer = pageUrl ?: requestHeaders.entries.firstOrNull {
            it.key.equals(
                "Referer",
                ignoreCase = true
            )
        }?.value

        val requestBuilder = Request.Builder()
            .url(url)
            .headers(requestHeaders.toHeaders())

        // An absent Cookie header is also a valid result when WebView supplies request cookies.
        if (!usesWebViewCookies) {
            val cookies = legacyMediaCookies(url, referer)
            if (cookies.isNotEmpty()) requestBuilder.header("Cookie", cookies)
        }

        val existingUa = requestHeaders.entries.firstOrNull {
            it.key.equals(
                "User-Agent",
                ignoreCase = true
            )
        }?.value
        if (existingUa.isNullOrBlank()) {
            val uaToUse = if (!pageUserAgent.isNullOrBlank()) {
                pageUserAgent
            } else {
                BrowserFragment.MOBILE_USER_AGENT
            }
            requestBuilder.header("User-Agent", uaToUse)
        }

        if (requestBuilder.build().header("Referer") == null) {
            val refererToUse = when {
                !pageUrl.isNullOrBlank() -> pageUrl
                referer != null -> referer
                else -> "https://${url.host}/"
            }
            requestBuilder.header("Referer", refererToUse)
        }

        if (requestBuilder.build().header("Origin") == null) {
            val originHost =
                pageUrl?.toHttpUrlOrNull()?.host ?: referer?.toHttpUrlOrNull()?.host ?: url.host
            val originScheme =
                pageUrl?.toHttpUrlOrNull()?.scheme ?: referer?.toHttpUrlOrNull()?.scheme
                ?: url.scheme
            requestBuilder.header("Origin", "$originScheme://$originHost")
        }

        if (requestHeaders.entries.none { it.key.equals("Sec-Fetch-Site", ignoreCase = true) }) {
            requestBuilder.header("Sec-Fetch-Site", "cross-site")
        }
        if (requestHeaders.entries.none { it.key.equals("Sec-Fetch-Mode", ignoreCase = true) }) {
            requestBuilder.header("Sec-Fetch-Mode", "cors")
        }
        if (requestHeaders.entries.none { it.key.equals("Sec-Fetch-Dest", ignoreCase = true) }) {
            requestBuilder.header("Sec-Fetch-Dest", "empty")
        }
        if (requestHeaders.entries.none { it.key.equals("Accept-Language", ignoreCase = true) }) {
            requestBuilder.header("Accept-Language", "en-US,en;q=0.9")
        }

        requestBuilder.method(method, null)

        return requestBuilder.build()
    }

    private fun legacyMediaCookies(url: HttpUrl, referer: String?): String {
        val cookieManager = CookieManager.getInstance()
        val targetUrlStr = url.toString()
        val targetCookies = cookieManager.getCookie(targetUrlStr) ?: ""

        val refererCookies = referer?.let { cookieManager.getCookie(it) } ?: ""

        val targetHost = url.host
        val targetHostCookies = cookieManager.getCookie("https://$targetHost") ?: ""

        val refererHost = referer?.toHttpUrlOrNull()?.host
        val refererHostCookies = refererHost?.let { cookieManager.getCookie("https://$it") } ?: ""

        val topDomainCookies = runCatching {
            val domainToTry = refererHost ?: targetHost
            val topDomain = InternetDomainName.from(domainToTry).topPrivateDomain().toString()
            val c1 = cookieManager.getCookie("https://$topDomain") ?: ""
            val c2 = cookieManager.getCookie("http://$topDomain") ?: ""
            val c3 = cookieManager.getCookie("https://.$topDomain") ?: ""
            "$c1; $c2; $c3"
        }.getOrNull() ?: ""

        return listOf(
            targetCookies,
            refererCookies,
            targetHostCookies,
            refererHostCookies,
            topDomainCookies
        )
            .asSequence()
            .filter { it.isNotBlank() }
            .flatMap { it.split(";") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("; ")
    }

    fun addCookiesToRequest(
        url: String,
        request: YoutubeDLRequest,
        additionalUrl: String? = null
    ): File? {
        if (Build.VERSION.SDK_INT > 32) {
            val profileDirectory = File(chromeDefaultPathApi29More)
            if (profileDirectory.isDirectory) {
                request.addOption("--cookies-from-browser", "chrome:${profileDirectory.path}")
            }
            return null
        }

        val cache = YtDlpCookieCache.current
        val cookieFile = cache.create("cookies.txt")
        var handedOff = false
        try {
            var cookies = readCookiesForUrlFromDb(url)
            if (additionalUrl != null && cookies.split("\n").size <= 3) {
                cookies = readCookiesForUrlFromDb(additionalUrl)
            }
            cookieFile.writeText(cookies)
            request.addOption("--cookies", cookieFile.path)
            handedOff = true
            return cookieFile
        } finally {
            if (!handedOff) cache.release(cookieFile)
        }
    }

    private fun readCookiesForUrlFromDb(url: String): String {
        val cookiesDbFile = if (Build.VERSION.SDK_INT > 28) {
            File("${chromeDefaultPathApi29More}/Cookies")
        } else {
            File("${chromeDefaultPathApi28Less}/Cookies")
        }

        val chrome = ChromeBrowser()
        val cookies = chrome.getCookiesNetscapeForDomain(Uri.parse(url).host, cookiesDbFile)

        return cookies.trim()
    }

}

abstract class Cookie(
    var name: String,
    var encryptedValue: ByteArray,
    expires: Date,
    path: String,
    domain: String,
    secure: Boolean,
    httpOnly: Boolean,
    cookieStore: File
) {
    private var expires: Date
    var path: String
        protected set
    var domain: String
        protected set
    var isSecure: Boolean
        protected set
    var isHttpOnly: Boolean
        protected set
    var cookieStore: File
        protected set

    init {
        this.expires = expires
        this.path = path
        this.domain = domain
        isSecure = secure
        isHttpOnly = httpOnly
        this.cookieStore = cookieStore
    }

    fun getExpires(): Date {
        return expires
    }

    abstract val isDecrypted: Boolean
}

class DecryptedCookie(
    name: String,
    encryptedValue: ByteArray,
    val decryptedValue: String,
    expires: Date,
    path: String,
    domain: String,
    secure: Boolean,
    httpOnly: Boolean,
    cookieStore: File
) :
    Cookie(name, encryptedValue, expires, path, domain, secure, httpOnly, cookieStore) {

    override val isDecrypted: Boolean
        get() = true

    override fun toString(): String {
        return "Cookie [name=$name, value=$decryptedValue]"
    }
}

class EncryptedCookie(
    name: String,
    encryptedValue: ByteArray,
    expires: Date,
    path: String,
    domain: String,
    secure: Boolean,
    httpOnly: Boolean,
    cookieStore: File
) :
    Cookie(name, encryptedValue, expires, path, domain, secure, httpOnly, cookieStore) {
    override val isDecrypted: Boolean
        get() = false

    override fun toString(): String {
        return "Cookie [name=$name (encrypted)]"
    }
}

abstract class Browser {
    /**
     * A file that should be used to make a temporary copy of the browser's cookie store
     */
    protected var cookieStoreCopy =
        File("${ContextUtils.getApplicationContext().cacheDir}/cookies_${this.hashCode()}.db")

    val cookies: Set<Cookie>
        /**
         * Returns all cookies
         */
        get() {
            val cookies = HashSet<Cookie>()
            for (cookieStore in cookieStores) {
                cookies.addAll(processCookies(cookieStore, null)!!)
            }
            return cookies
        }

    /**
     * Returns cookies for a given domain
     */
    fun getCookiesForDomain(domain: String?): Set<Cookie> {
        val cookies = HashSet<Cookie>()
        for (cookieStore in cookieStores) {
            cookies.addAll(processCookies(cookieStore, domain)!!)
        }
        return cookies
    }

    protected abstract val cookieStores: Set<File?>

    /**
     * Processes all cookies in the cookie store for a given domain or all
     * domains if domainFilter is null
     *
     * @param cookieStore
     * @param domainFilter
     * @return
     */
    protected abstract fun processCookies(
        cookieStore: File?,
        domainFilter: String?
    ): Set<Cookie>?

    /**
     * Decrypts an encrypted cookie
     * @param encryptedCookie
     * @return
     */
    protected abstract fun decrypt(encryptedCookie: EncryptedCookie?): DecryptedCookie?
}

/**
 * An implementation of Chrome cookie decryption logic for Mac, Windows, and Linux installs
 *
 * References:
 * 1) http://n8henrie.com/2014/05/decrypt-chrome-cookies-with-python/
 * 2) https://github.com/markushuber/ssnoob
 *
 * @author Ben Holland
 */
class ChromeBrowser : Browser() {
    private var chromeKeyringPassword: String? = null
    override val cookieStores: Set<File?>
        /**
         * Returns a set of cookie store locations
         * @return
         */
        get() {
            val cookieStores = HashSet<File>()
            val cookiesDbFile = if (Build.VERSION.SDK_INT > 28) {
                File("${CookieUtils.chromeDefaultPathApi29More}/Cookies")
            } else {
                File("${CookieUtils.chromeDefaultPathApi28Less}/Cookies")
            }
            cookieStores.add(cookiesDbFile)

            return cookieStores
        }

    /**
     * Processes all cookies in the cookie store for a given domain or all
     * domains if domainFilter is null
     *
     * @param cookieStore
     * @param domainFilter
     * @return
     */

    fun getCookiesNetscapeForDomain(domain: String?, cookiesStore: File): String {
        val dm: String =
            domain?.let { InternetDomainName.from(it).topPrivateDomain().toString() }.toString()

        return processCookiesToNetscape(cookiesStore, dm)
    }

    protected override fun processCookies(
        cookieStore: File?,
        domainFilter: String?
    ): Set<Cookie> {
        return emptySet()
    }

    private fun processCookiesToNetscape(cookieStore: File?, domainFilter: String?): String {
        val netscapeCookieFile = StringBuilder()
        netscapeCookieFile.appendLine("# Netscape HTTP Cookie File")
        netscapeCookieFile.appendLine("# https://curl.haxx.se/rfc/cookie_spec.html")
        netscapeCookieFile.appendLine("# This is a generated file! Do not edit.\n")

        cookieStore?.takeIf { it.exists() }?.let { file ->
            val cache = YtDlpCookieCache.current
            val cookieStoreCopy = cache.create("cookies.db")
            try {
                file.copyTo(cookieStoreCopy)
            } catch (error: Throwable) {
                cache.release(cookieStoreCopy)
                throw error
            }

            try {
                SQLiteDatabase.openDatabase(
                    cookieStoreCopy.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY
                ).use { db ->

                    val query = if (domainFilter.isNullOrEmpty()) {
                        "SELECT * FROM cookies"
                    } else {
                        "SELECT * FROM cookies WHERE host_key LIKE ?"
                    }

                    val args =
                        if (domainFilter.isNullOrEmpty()) null else arrayOf("%$domainFilter%")

                    db.rawQuery(query, args).use { cursor ->
                        if (cursor.moveToFirst()) {
                            do {
                                val cookieData = extractCookieData(cursor)
                                netscapeCookieFile.appendLine(formatCookieLine(cookieData))
                            } while (cursor.moveToNext())
                        }
                    }
                }
            } catch (e: Throwable) {
                AppLogger.d("Cookie extraction error: ${e.message}")
            } finally {
                cache.release(cookieStoreCopy)
            }
        }

        return netscapeCookieFile.toString()
    }

    private fun extractCookieData(cursor: Cursor): Map<String, Any?> {
        val cookieData = mutableMapOf<String, Any?>()
        for (i in 0 until cursor.columnCount) {
            val columnName = cursor.getColumnName(i)
            val columnValue = when (cursor.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> null
                Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i)
                Cursor.FIELD_TYPE_FLOAT -> cursor.getFloat(i)
                Cursor.FIELD_TYPE_STRING -> cursor.getString(i)
                Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                else -> cursor.getString(i)
            }
            cookieData[columnName] = columnValue
        }
        return cookieData
    }

    private fun formatCookieLine(cookieData: Map<String, Any?>): String {
        val name = cookieData["name"] as String
        val encryptedBytes = cookieData["encrypted_value"] as? ByteArray ?: byteArrayOf()
        val value = (cookieData["value"] as? String).orEmpty()
        val path = cookieData["path"] as String
        val domain = cookieData["host_key"] as String
        val secure = (cookieData["is_secure"] as? Long ?: cookieData["secure"] as? Long ?: 0L) == 1L
        val httpOnly =
            (cookieData["is_httponly"] as? Long ?: cookieData["httponly"] as? Long ?: 0L) == 1L
        val expires = (cookieData["expires_utc"] as? Long)?.let { chromeTime(it) } ?: 0L

        val httpOnlyString = if (httpOnly) "#HttpOnly_" else ""
        val isSubdomainString = if (domain.startsWith(".")) "TRUE" else "FALSE"
        val isSecureString = if (secure) "TRUE" else "FALSE"
        val expiresFormatted = if (expires == 0L) "0" else expires
        val valueFormatted =
            if (encryptedBytes.isNotEmpty() && value.isEmpty()) String(encryptedBytes) else value

        return "$httpOnlyString${domain}\t${isSubdomainString}\t${path}\t${isSecureString}\t${expiresFormatted}\t${name}\t${valueFormatted}"
    }

    /**
     * Decrypts an encrypted cookie
     * @param encryptedCookie
     * @return
     */
    protected override fun decrypt(encryptedCookie: EncryptedCookie?): DecryptedCookie? {
        return null
    }

    companion object {
        const val CHROMEEPOCHSTART = 11644473600000L

        class CursorStorage() {
            private val nameValueParams = mutableMapOf<String, Any?>()
            private val nameTypeParams = mutableMapOf<String, Int>()

            fun addParams(name: String, type: Int, value: Any?) {
                nameValueParams[name] = value
                nameTypeParams[name] = type
            }

            fun getNameType(name: String): Int {
                Cursor.FIELD_TYPE_BLOB
                return nameTypeParams[name] ?: -1
            }

            fun getNameValue(name: String): Any? {
                return nameValueParams[name]
            }
        }
    }


    // webkit timestamps use Jan 1, 1601 as epoch start, UNIX timestamps
    // start at Jan 1, 1970. this constant represents the difference
    // in milliseconds.
    private fun chromeTime(t: Long): Long {
        // wekbit timestamps are in microseconds, hence t/1000
        return t / 1000 - CHROMEEPOCHSTART
    }
}

