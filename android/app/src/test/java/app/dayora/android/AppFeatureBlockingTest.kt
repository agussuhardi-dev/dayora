package app.dayora.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFeatureBlockingTest {
    @Test
    fun resolvesOnlyTheViewerBelongingToTheSelectedFeature() {
        val shorts = BlockableFeature.YOUTUBE_SHORTS
        val reels = BlockableFeature.INSTAGRAM_REELS
        val stories = BlockableFeature.INSTAGRAM_STORIES
        val facebookStories = BlockableFeature.FACEBOOK_STORIES
        assertTrue(shorts.matches("com.google.android.youtube:id/reel_progress_bar"))
        assertFalse(shorts.matches("com.google.android.youtube:id/shorts_shelf"))
        assertTrue(reels.matches("com.instagram.android:id/clips_viewer_view_pager"))
        assertFalse(reels.matches("com.instagram.android:id/reel_viewer_root"))
        assertTrue(stories.matches("com.instagram.android:id/reel_viewer_root"))
        assertFalse(stories.matches("com.instagram.android:id/reel_tray"))
        assertTrue(facebookStories.matches("com.facebook.katana:id/story_viewer_container"))
        assertFalse(facebookStories.matches("com.instagram.android:id/story_viewer_container"))
    }
}
