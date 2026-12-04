package app.dayora.android

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

internal enum class BlockableFeature(
    val app: String,
    val key: String,
    val label: String,
    private vararg val viewIds: String,
) {
    YOUTUBE_SHORTS("com.google.android.youtube", "shorts", "YouTube Shorts",
        "reel_watch_fragment_root", "reel_player_page_container", "reel_recycler", "shorts_player", "reel_progress_bar"),
    INSTAGRAM_REELS("com.instagram.android", "reels", "Instagram Reels",
        "clips_viewer_root", "clips_viewer_view_pager", "clips_viewer_container", "clips_video_container"),
    INSTAGRAM_STORIES("com.instagram.android", "stories", "Instagram Stories",
        "story_viewer_container", "reel_viewer_root", "reel_viewer_container", "reel_viewer_header"),
    FACEBOOK_STORIES("com.facebook.katana", "stories", "Facebook Stories",
        "story_viewer", "story_viewer_container", "stories_viewer_container", "fb_stories_viewer");

    val target get() = "$app/$key"

    fun matches(resourceId: String?) =
        resourceId != null && resourceId.substringBefore(":id/", "") == app &&
            resourceId.substringAfter(":id/") in viewIds

    companion object {
        fun fromTarget(target: String) = entries.firstOrNull { it.target == target }
    }
}

/** Inspects structural identifiers from the active app and releases all acquired nodes. */
@Suppress("DEPRECATION")
internal fun visibleBlockedFeature(
    root: AccessibilityNodeInfo,
    app: String,
    features: List<BlockableFeature>,
): BlockableFeature? {
    val maxNodes = 240
    val viewport = Rect().also(root::getBoundsInScreen)
    val bounds = Rect()
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    var visited = 0
    try {
        while (queue.isNotEmpty() && visited < maxNodes) {
            val node = queue.removeFirst()
            visited++
            try {
                if (node.packageName?.toString() != app) continue
                node.getBoundsInScreen(bounds)
                if (node.isVisibleToUser && !bounds.isEmpty && Rect.intersects(viewport, bounds)) {
                    features.firstOrNull { it.matches(node.viewIdResourceName) }?.let { return it }
                }
                val children = minOf(node.childCount, maxNodes - visited - queue.size)
                for (index in 0 until children) node.getChild(index)?.let(queue::addLast)
            } finally {
                node.recycle()
            }
        }
        return null
    } finally {
        queue.forEach { it.recycle() }
    }
}
