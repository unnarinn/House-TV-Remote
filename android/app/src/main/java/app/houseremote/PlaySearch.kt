package app.houseremote

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView

/** English, because [ONLY_APPS] looks for words on the page. */
private const val SEARCH = "https://play.google.com/store/search?hl=en&c=apps&q="

private const val PLAY = "play.google.com"

/** Asks about cookies in some countries. */
private const val CONSENT = "consent.google.com"

/** An app that has just the name that was sought is in a big card of its own. */
private const val CARD = """div:has(> a[aria-label][href^="/store/apps/details?"])"""

/**
 * Leaves the icon, name and maker of each app on Google's page, in one list. The rest is for installing on this phone,
 * and leads people astray. Where Google changes its page, more of it shows, and touching an app still picks it.
 */
private const val ONLY_APPS =
    """
    if (location.host === 'play.google.com') {
        const style = document.createElement('style');
        style.textContent = `
            header, button, nav, footer, a[href^="intent:"] { display: none !important; }
            [role="img"][aria-label^="Rated"], [role="img"][aria-label^="Rated"] ~ * { display: none !important; }
            a > div:has(img[alt="Screenshot image"]):not(:has(img[alt="Thumbnail image"])) { display: none !important; }
            $CARD > div + div, $CARD > div > :not(:first-child),
            $CARD > div > div > :not(:first-child) { display: none !important; }
            c-wiz, .WpvQnb { margin: 0 !important; }
            $CARD { border: 0 !important; padding-bottom: 12px !important; }
            [role="list"] { flex-direction: column !important; overflow: visible !important; }
            [role="listitem"] { width: 100% !important; }
        `;
        document.head.append(style);
    }
    """

/** What Google Play itself finds, on its own page. Touching an app there picks it. */
@SuppressLint("SetJavaScriptEnabled") // the page is empty without it, and no other site opens here
@Composable
fun ColumnScope.PlaySearch(panel: Panel.PlaySearch, remotes: Remotes) {
    val text = remember(panel) { TextFieldState(panel.sought) }
    var sought by remember(panel) { mutableStateOf(panel.sought) }
    var isReady by remember(panel) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(panel) { if (panel.sought.isEmpty()) focus.requestFocus() }
    Box(Modifier.padding(horizontal = Sizes.sheetSide).focusRequester(focus)) {
        Search(text, stringResource(R.string.search_google_play)) {
            val wanted = text.text.trim().toString()
            if (wanted != sought) isReady = false
            sought = wanted
        }
    }
    Spacer(Modifier.height(Sizes.aboveKeys))
    if (sought.isEmpty()) return
    val color = LocalLook.current.page.toArgb()
    AndroidView(
        { context ->
            Page(context).apply {
                // Otherwise the page takes the height of the screen for 0.
                layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                setBackgroundColor(color)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // The page has no dark colours of its own. On older phones it stays white.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) settings.isAlgorithmicDarkeningAllowed = true
                webViewClient = PlayPages(remotes::pickFromPlay) { isReady = true }
            }
        },
        Modifier.weight(1f).fillMaxWidth().alpha(if (isReady) 1f else 0f),
        onRelease = WebView::destroy,
        update = { view ->
            if (view.tag != sought) {
                view.tag = sought
                view.loadUrl(SEARCH + Uri.encode(sought))
            }
        },
    )
}

/** Keeps the finger that scrolls it, which would otherwise pull on the sheet. */
private class Page(context: Context) : WebView(context) {

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        return super.onInterceptTouchEvent(event)
    }
}

/**
 * Stays in Google Play. Tells [onApp] when the page leads to an app, and [onReady] when only the apps are left on it.
 */
private class PlayPages(private val onApp: (String) -> Unit, private val onReady: () -> Unit) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val address = request.url
        val app = address.app
        if (app != null) onApp(app)
        return app != null || address.scheme != "https" || address.host !in setOf(PLAY, CONSENT)
    }

    /** Most links on the page change it without loading another one, and then this is all that is heard of them. */
    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        Uri.parse(url).app?.let(onApp)
    }

    override fun onPageCommitVisible(view: WebView, url: String) = view.evaluateJavascript(ONLY_APPS) { onReady() }
}

/** The package name of the app whose page in Google Play this is, also when it is to open in the Play Store. */
private val Uri.app
    get() = if (host == PLAY && path == "/store/apps/details") getQueryParameter("id") else null
