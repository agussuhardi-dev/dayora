package dev.agussuhardi.dayora

import android.view.accessibility.AccessibilityNodeInfo
import java.net.URI
import java.util.Locale

internal data class BrowserPage(val domain: String, val title: String?)
internal data class BrowserSpan(val start: Long, val end: Long, val app: String, val page: BrowserPage?, val excluded: Boolean)

private val addressFields = listOf(
    "url_bar", "mozac_browser_toolbar_url_view", "location_bar_edit_text", "address_bar"
)

internal fun browserDomain(value: String): String? {
    val text = value.trim()
    if (text.any(Char::isWhitespace)) return null
    val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true) || uri.rawUserInfo != null) return null
    val host = uri.host?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return null
    return host.takeIf { it.length <= 253 && '.' in it && it.substringAfterLast('.').any(Char::isLetter) }
}

internal fun firefoxAddressDomain(description: String): String? =
    description.trim().substringBefore(' ').trimEnd('.').let(::browserDomain)

private fun browserTitle(value: CharSequence?): String? =
    value?.toString()?.replace(Regex("[\\p{Cc}\\s]+"), " ")?.trim()?.take(160)?.takeIf(String::isNotBlank)

@Suppress("DEPRECATION")
private fun <T : Any> AccessibilityNodeInfo.findBrowserValue(
    remaining: IntArray,
    value: (AccessibilityNodeInfo) -> T?
): T? {
    if (remaining[0]-- <= 0 || !isVisibleToUser) return null
    value(this)?.let { return it }
    for (index in 0 until childCount) {
        if (remaining[0] <= 0) break
        val child = getChild(index) ?: continue
        try {
            child.findBrowserValue(remaining, value)?.let { return it }
        } finally { child.recycle() }
    }
    return null
}

@Suppress("DEPRECATION")
private fun <T : Any> AccessibilityNodeInfo.readView(
    id: String,
    read: (AccessibilityNodeInfo) -> T?
): T? {
    val nodes = findAccessibilityNodeInfosByViewId(id)
    return try { nodes.firstNotNullOfOrNull { if (it.isVisibleToUser) read(it) else null } }
    finally { nodes.forEach { it.recycle() } }
}

internal fun AccessibilityNodeInfo.browserPage(app: String): BrowserPage? {
    val domain = addressFields.firstNotNullOfOrNull { id ->
        readView("$app:id/$id") { field ->
            if (field.isFocused) null else field.text?.toString()?.let(::browserDomain)
        }
    } ?: readView("$app:id/composable_toolbar") { toolbar ->
        toolbar.findBrowserValue(intArrayOf(100)) { node ->
            if (node.viewIdResourceName?.substringAfterLast('/') == "ADDRESSBAR_URL_BOX" && !node.isFocused) {
                node.text?.toString()?.let(::browserDomain)
                    ?: node.contentDescription?.toString()?.let(::firefoxAddressDomain)
            } else null
        }
    } ?: return null
    val title = readView("$app:id/tab_title") { tab ->
        if (tab.isSelected) browserTitle(tab.text) else null
    } ?: findBrowserValue(intArrayOf(100)) { node ->
        if (node.className == "android.webkit.WebView") browserTitle(node.text) else null
    }
    return BrowserPage(domain, title)
}
