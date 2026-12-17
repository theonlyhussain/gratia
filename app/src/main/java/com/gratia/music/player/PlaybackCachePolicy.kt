package com.gratia.music.player

import com.gratia.music.data.model.CachedAudioEntity

/**
 * Pure policy governing Gratia's temporary playback audio cache:
 * - Only complete streams (all declared bytes on disk, >= contentLength) qualify
 *   as playable cached songs.
 * - Cached tracks are retained for at least [MIN_RETENTION_DAYS] (15 days)
 *   without playback before inactivity eviction applies.
 * - Under storage pressure (> [maxTotalBytes]), least-recently-accessed entries
 *   are evicted in LRU order while protecting [activeCacheKey] from interrupting
 *   current playback.
 */
object PlaybackCachePolicy {

    const val MIN_RETENTION_DAYS = 15L
    const val MIN_RETENTION_MS = MIN_RETENTION_DAYS * 24L * 60L * 60L * 1000L
    const val DEFAULT_MAX_CACHE_BYTES = 512L * 1024L * 1024L

    fun isStreamComplete(cachedBytes: Long, contentLength: Long): Boolean =
        contentLength > 0L && cachedBytes >= contentLength

    fun isExpiredForInactivity(lastAccessedAt: Long, nowMs: Long): Boolean =
        (nowMs - lastAccessedAt) >= MIN_RETENTION_MS

    /**
     * Selects cache entries that should be evicted at [nowMs]:
     * 1. Entries never accessed within [MIN_RETENTION_MS] (15 days).
     * 2. If total remaining bytes still exceed [maxTotalBytes], additional entries
     *    in ascending `lastAccessedAt` (LRU) order until within budget.
     *
     * Any entry whose `cacheKey == activeCacheKey` is never returned for eviction.
     */
    fun selectEvictions(
        entries: List<CachedAudioEntity>,
        maxTotalBytes: Long,
        nowMs: Long,
        activeCacheKey: String? = null,
    ): List<CachedAudioEntity> {
        val toEvict = mutableListOf<CachedAudioEntity>()
        val retained = mutableListOf<CachedAudioEntity>()

        entries.forEach { entry ->
            val isActive = activeCacheKey != null && entry.cacheKey == activeCacheKey
            if (!isActive && isExpiredForInactivity(entry.lastAccessedAt, nowMs)) {
                toEvict.add(entry)
            } else {
                retained.add(entry)
            }
        }

        var remainingBytes = retained.sumOf { it.cachedBytes.coerceAtLeast(0L) }
        if (remainingBytes > maxTotalBytes) {
            val lruCandidates = retained
                .filterNot { activeCacheKey != null && it.cacheKey == activeCacheKey }
                .sortedBy { it.lastAccessedAt }
            for (candidate in lruCandidates) {
                if (remainingBytes <= maxTotalBytes) break
                toEvict.add(candidate)
                remainingBytes -= candidate.cachedBytes.coerceAtLeast(0L)
            }
        }

        return toEvict
    }
}
