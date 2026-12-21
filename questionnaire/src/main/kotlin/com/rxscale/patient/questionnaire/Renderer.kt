package com.rxscale.patient.questionnaire

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import android.net.Uri
import android.util.TypedValue
import android.webkit.WebResourceResponse
import androidx.annotation.FontRes
import androidx.webkit.WebViewAssetLoader
import com.rxscale.patient.core.RxFont
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.Locale

/**
 * Where the questionnaire page lives: the SDK's copy of the shared renderer, served from the
 * module's assets on the WebView's local asset origin. The page's CSP allows scripts, styles and
 * fonts from this origin (`'self'`) and images from the configured environment's origin
 * ([imageOrigin]); it loads nothing else.
 */
internal object Renderer {
    const val DOMAIN: String = WebViewAssetLoader.DEFAULT_DOMAIN
    const val ORIGIN: String = "https://$DOMAIN"
    const val PAGE_PATH: String = "/renderer/"
    const val FONTS_PATH: String = "/fonts/"
    const val PAGE_URL: String = "$ORIGIN${PAGE_PATH}renderer.html"

    /** The page's message object, `window.rxscaleBridge`. */
    const val BRIDGE_NAME: String = "rxscaleBridge"

    /** The origins whose frames get [BRIDGE_NAME]: the page's own, nothing else. */
    val ALLOWED_ORIGIN_RULES: Set<String> = setOf(ORIGIN)

    /**
     * The module's folder of the page's files in the app's assets. Named after the module, so that
     * an app's or another library's own `assets/renderer/` cannot replace the page when the
     * assets are merged; the page's URL keeps [PAGE_PATH].
     */
    const val ASSET_DIR: String = "com.rxscale.patient.questionnaire/renderer/"

    /** The only files served under [PAGE_PATH], from [ASSET_DIR], with their types. */
    val PAGE_FILES: Map<String, String> = mapOf(
        "renderer.html" to "text/html",
        "renderer.js" to "text/javascript",
        "renderer.css" to "text/css",
    )

    /**
     * The image source the page's own CSP names: production's origin. When the page is served,
     * [RendererFiles] puts the configured environment's origin in its place.
     */
    const val PAGE_IMAGE_SOURCE: String = "img-src https://api.rxscale.com data:;"

    /** The family name the page knows the app's font by; its files are served under [FONTS_PATH]. */
    const val FONT_FAMILY: String = "RxScaleAppFont"

    /** The app font's URLs by weight, as the page's `init` names them. */
    val FONT_URLS: Map<String, String> = listOf("regular", "medium", "bold").associateWith { "$ORIGIN$FONTS_PATH$it" }
}

/** What the WebView may do with a request of the page. */
internal enum class RequestPolicy {
    /** On the page's origin: served by the SDK, or answered `404`. */
    LOCAL,

    /** A questionnaire image on the environment's origin ([imageOrigin]): the WebView loads it. */
    NETWORK,

    /** Anything else: answered `403` without a request. */
    BLOCKED,
}

/** Whether [url] is one of the page's own files, [Renderer.PAGE_FILES] under [Renderer.PAGE_PATH] of its origin. */
internal fun isPageFile(url: Uri): Boolean {
    val path = url.encodedPath ?: return false
    return "${url.scheme}://${url.encodedAuthority}" == Renderer.ORIGIN && url.encodedQuery == null &&
        path.startsWith(Renderer.PAGE_PATH) && path.removePrefix(Renderer.PAGE_PATH) in Renderer.PAGE_FILES
}

/**
 * The origin of [baseUrl], the configured environment's API: `scheme://host`, with the port when it
 * is not the scheme's default, in lower case. Questionnaire images are served from it, so it is the
 * one remote origin the page may load from. `RxEnvironment` has checked that [baseUrl] is an `http`
 * or `https` URL, so the origin holds nothing that could change the CSP it is put into.
 *
 * Questionnaire images need an `https` environment: the page is served from an `https` origin and
 * never allows mixed content ([loadRenderer]), so the WebView blocks images from an `http` one.
 */
internal fun imageOrigin(baseUrl: String): String {
    val url = URI(baseUrl)
    val scheme = url.scheme.lowercase(Locale.ROOT)
    val defaultPort = if (scheme == "https") HTTPS_PORT else HTTP_PORT
    val port = if (url.port == -1 || url.port == defaultPort) "" else ":${url.port}"
    return "$scheme://${url.host.lowercase(Locale.ROOT)}$port"
}

private const val HTTP_PORT = 80
private const val HTTPS_PORT = 443

/** What the WebView may do with a request of [url]; questionnaire images come from [imageOrigin] only. */
internal fun requestPolicy(url: Uri, method: String, imageOrigin: String): RequestPolicy {
    val origin = "${url.scheme}://${url.encodedAuthority}"
    return when {
        origin == Renderer.ORIGIN -> RequestPolicy.LOCAL
        origin == imageOrigin && method.equals("GET", ignoreCase = true) -> RequestPolicy.NETWORK
        else -> RequestPolicy.BLOCKED
    }
}

/** An empty answer with [status], for a local file that does not exist or a refused request. */
internal fun emptyResponse(status: Int, reason: String): WebResourceResponse =
    WebResourceResponse("text/plain", "utf-8", status, reason, mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))

/**
 * The page's own files: exactly [Renderer.PAGE_FILES] from [Renderer.ASSET_DIR]. No other asset
 * of the app is reachable from the page. The page itself is served with [imageOrigin] as its CSP's
 * image source in place of production's.
 */
internal class RendererFiles(private val assets: AssetManager, private val imageOrigin: String) : WebViewAssetLoader.PathHandler {
    override fun handle(path: String): WebResourceResponse? {
        val type = Renderer.PAGE_FILES[path] ?: return null
        val stream = try {
            if (path == PAGE) page() else assets.open(Renderer.ASSET_DIR + path)
        }
        catch (_: IOException) {
            return null
        }
        return WebResourceResponse(type, "utf-8", stream)
    }

    private fun page(): InputStream {
        val html = assets.open(Renderer.ASSET_DIR + PAGE).use { it.readBytes().decodeToString() }
        return ByteArrayInputStream(html.replace(Renderer.PAGE_IMAGE_SOURCE, "img-src $imageOrigin data:;").encodeToByteArray())
    }

    private companion object {
        const val PAGE = "renderer.html"
    }
}

/** A font file and its media type. */
internal class FontFile(val mimeType: String, val stream: InputStream)

/** Opens the app's font resources. */
internal fun interface FontFiles {
    /** The file of [res], or `null` when it is not a font file (an XML font family, any other resource). */
    fun open(@FontRes res: Int): FontFile?
}

/** The app's [RxFont] files under [Renderer.FONTS_PATH] (`regular`, `medium`, `bold`); nothing else. */
internal class AppFonts(private val font: RxFont?, private val files: FontFiles) : WebViewAssetLoader.PathHandler {
    override fun handle(path: String): WebResourceResponse? {
        val font = font ?: return null
        val res = when (path) {
            "regular" -> font.regular
            "medium" -> font.medium
            "bold" -> font.bold
            else -> return null
        }
        val file = files.open(res) ?: return null
        return WebResourceResponse(file.mimeType, null, file.stream)
    }
}

/** The app's font resources as raw files. */
internal class ResourceFontFiles(context: Context) : FontFiles {
    private val resources = context.resources

    // A font resource that is a .ttf, .otf or .ttc file is read like a raw resource: openRawResource
    // opens any resource backed by a file, and the type check above keeps XML families out.
    @SuppressLint("ResourceType")
    override fun open(res: Int): FontFile? {
        val value = TypedValue()
        try {
            resources.getValue(res, value, true)
        }
        catch (_: Resources.NotFoundException) {
            return null
        }
        val type = fontMimeType(value.string?.toString()) ?: return null
        return try {
            FontFile(type, resources.openRawResource(res))
        }
        catch (_: Resources.NotFoundException) {
            null
        }
    }
}

/** The media type of a font resource by its file name, `null` for anything that is not a font file. */
internal fun fontMimeType(path: String?): String? = when (path?.substringAfterLast('.', missingDelimiterValue = "")?.lowercase()) {
    "ttf" -> "font/ttf"
    "otf" -> "font/otf"
    "ttc" -> "font/collection"
    else -> null
}

/** Serves the page's files and the app's fonts on the page's origin, https only. */
internal fun rendererAssets(context: Context, font: RxFont?, imageOrigin: String, fonts: FontFiles = ResourceFontFiles(context)): WebViewAssetLoader =
    WebViewAssetLoader.Builder()
        .setDomain(Renderer.DOMAIN)
        .addPathHandler(Renderer.PAGE_PATH, RendererFiles(context.assets, imageOrigin))
        .addPathHandler(Renderer.FONTS_PATH, AppFonts(font, fonts))
        .build()
