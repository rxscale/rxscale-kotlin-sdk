package android.webkit

/**
 * A failed load, as the WebView reports one. In Android's `android.webkit` package: the
 * constructor of [WebResourceError] is package-private, and only the WebView makes instances.
 */
class TestWebResourceError(private val code: Int, private val description: String) : WebResourceError() {
    override fun getErrorCode(): Int = code

    override fun getDescription(): CharSequence = description
}
