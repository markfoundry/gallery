package com.markfoundry.gallery.ui.cloudlib

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.viewer.PreviewStripState
import com.markfoundry.gallery.ui.viewer.StripItems

/**
 * What the Cloud viewer's strip and its scrub preview draw for [id]: a thumbnail, never an original, and never over mobile data. A private item
 * is the blurred one, also after its page was shown; so is an item no list names yet, since whether it is private is not known. Null for a lost
 * item: a plain square, and nothing is asked.
 */
internal fun stripThumb(id: String, facts: ViewerFacts?, lost: Boolean, sizePx: Int, paper: Int, ink: Int, wake: Int): CloudThumb? = when {
    lost || facts?.lost == true -> null
    facts == null -> CloudViewerModel.loadingPoster(id, sizePx, paper, ink, wake)
    else -> CloudThumb(id, sizePx, facts.isPrivate, facts.isVideo, facts.hasThumb, paper, ink, wake = wake, phone = facts.onPhone)
}

/** The strip's items over the ids the viewer pages through, so a strip index is a page. [facts] and [lost] are asked item by item. */
internal class CloudStripItems(
    private val ids: List<String>,
    private val facts: (String) -> ViewerFacts?,
    private val lost: (String) -> Boolean,
    override val loader: ImageLoader,
    private val context: PlatformContext,
    private val paper: Int,
    private val ink: Int,
    private val wake: Int,
) : StripItems {
    override val size get() = ids.size
    override fun key(index: Int): Any = ids[index]
    override fun isVideo(index: Int) = facts(ids[index])?.isVideo == true

    @Composable
    override fun request(index: Int, bucket: Int): ImageRequest? {
        val id = ids[index]
        val thumb = stripThumb(id, facts(id), lost(id), bucket, paper, ink, wake) ?: return null
        return remember(thumb) { ImageRequest.Builder(context).data(thumb).memoryCacheKey(thumb.cacheKey).build() }
    }
}

/** The item a confirm sheet is about, small; nothing for one of which no thumbnail may be asked (null). */
@Composable
internal fun ConfirmPicture(thumb: CloudThumb?, loader: ImageLoader) {
    if (thumb == null) return
    val context = LocalContext.current
    val request = remember(thumb) { ImageRequest.Builder(context).data(thumb).memoryCacheKey(thumb.cacheKey).build() }
    AsyncImage(model = request, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.padding(top = Spacing.sm).size(Spacing.touchTarget + Spacing.l))
}

/** While the strip leads: the middle item's thumbnail fitted over the page, until the pager lands on it. Decorative for TalkBack. */
@Composable
internal fun CloudScrubPreview(state: PreviewStripState, items: StripItems, background: Color) {
    val index = state.preview?.takeIf { it < items.size } ?: return
    val request = items.request(index, state.bucket)
    Box(Modifier.fillMaxSize().background(background).clearAndSetSemantics {}) {
        if (request != null) AsyncImage(model = request, imageLoader = items.loader, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    }
}
