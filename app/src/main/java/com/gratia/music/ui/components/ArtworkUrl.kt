package com.gratia.music.ui.components

/**
 * Asks a remote thumbnail host for the size the artwork is actually drawn at.
 *
 * Google's image hosts serve thumbnails at whatever size the URL names — the
 * `=w120-h120-l90-rj` tail of a YouTube Music cover is a *request*, not a
 * description, and the same asset is available at any size up to the original.
 * A response that lists its renditions by ascending size therefore hands out a
 * 120px square for a track, and that is the copy that ends up on the now-playing
 * screen: a search-result thumbnail blown up to the width of the display, which
 * is what "the artwork looks bad" turns out to be.
 *
 * So each surface asks for what it draws, exactly as it would from an image
 * loader's own size hint. Rows ask for a couple of hundred pixels, the player
 * asks for a thousand, and nothing downloads a megapixel cover to paint a
 * 48dp square.
 *
 * A no-op for anything that isn't one of those hosts, for local files and
 * content URIs, and for a URL that carries no size token at all — so it is safe
 * to put in front of every piece of artwork in the app.
 */
fun artworkAtSize(url: String?, pixels: Int): String? =
    com.gratia.music.artwork.ArtworkUrlTransformer.transformForBucket(url, pixels)

/**
 * The resolution a URL currently asks for, if it names one.
 */
fun artworkTokenPixels(url: String?): Int? =
    com.gratia.music.artwork.ArtworkUrlTransformer.parseDimensions(url)
        ?.let { (w, h) -> maxOf(w, h) }

/**
 * Returns [url] asked for at whichever bucket is larger: its existing size token
 * or the snapped CDN bucket for [resolvedPixels].
 */
fun upgradedArtworkUrl(url: String?, resolvedPixels: Int): String? =
    com.gratia.music.artwork.ArtworkUrlTransformer.upgradeForBucket(url, resolvedPixels)

/**
 * Canonical asset identity with variable CDN size tokens and signature query
 * parameters stripped. Used as the logical base for resolution-isolated bucket keys.
 */
fun artworkCacheKey(url: String?): String? =
    com.gratia.music.artwork.ArtworkUrlTransformer.canonicalIdentity(url)

/**
 * Resolution-isolated disk/memory cache key (`<canonical>#b<bucketPx>`).
 * Prevents small row/MiniPlayer decodes from overwriting full-res player artwork.
 */
fun artworkBucketCacheKey(url: String?, pixels: Int = DEFAULT_ARTWORK_PX): String? =
    com.gratia.music.artwork.ArtworkUrlTransformer.bucketCacheKey(url, pixels)

/** What the now-playing sleeve is drawn at (aligned with Google CDN `w1200-h1200` bucket). */
val PLAYER_ARTWORK_PX = com.gratia.music.artwork.ArtworkQuality.FULL.maxPx

/** Page headers and large cards. */
val LARGE_ARTWORK_PX = com.gratia.music.artwork.ArtworkQuality.FULL.maxPx

/** Medium cards, notifications, and widgets. */
val MEDIUM_ARTWORK_PX = com.gratia.music.artwork.ArtworkQuality.MEDIUM.maxPx

/** Rows, list items, MiniPlayer, and blurred backgrounds. */
val ROW_ARTWORK_PX = com.gratia.music.artwork.ArtworkQuality.PREVIEW.maxPx

/** Fallback when a surface draws artwork without specifying a size. */
val DEFAULT_ARTWORK_PX = com.gratia.music.artwork.ArtworkQuality.FULL.maxPx
