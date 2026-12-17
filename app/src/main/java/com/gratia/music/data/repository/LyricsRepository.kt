package com.gratia.music.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.gratia.music.GratiaApp
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.dao.LyricsDao
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.model.SongEntity
import com.gratia.music.lyrics.BetterLyricsPortatoProvider
import com.gratia.music.lyrics.BetterLyricsProvider
import com.gratia.music.lyrics.BiniLyrics
import com.gratia.music.lyrics.BiniLyricsProvider
import com.gratia.music.lyrics.KuGouProvider
import com.gratia.music.lyrics.LRCLIBProvider
import com.gratia.music.lyrics.LrcRedProvider
import com.gratia.music.lyrics.LyricsDiagnosticManager
import com.gratia.music.lyrics.LyricsDocument
import com.gratia.music.lyrics.LyricsFetchOutcome
import com.gratia.music.lyrics.LyricsFetchRequest
import com.gratia.music.lyrics.LyricsHttp
import com.gratia.music.lyrics.LyricsHttpResponse
import com.gratia.music.lyrics.LyricsMatching
import com.gratia.music.lyrics.LyricsParser
import com.gratia.music.lyrics.LyricsPlus
import com.gratia.music.lyrics.LyricsQuality
import com.gratia.music.lyrics.LyricsProvider
import com.gratia.music.lyrics.LyricsResult
import com.gratia.music.lyrics.LyricsSource
import com.gratia.music.lyrics.LyricsValidator
import com.gratia.music.lyrics.SyncLevel
import com.gratia.music.lyrics.UnisonProvider
import com.gratia.music.lyrics.YouTubeCaptionsProvider
import com.gratia.music.lyrics.YouTubeMusicLyricsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class LyricsRepository(
    private val lyricsDao: LyricsDao,
    private val providers: List<LyricsProvider> = defaultProviders(),
    private val onlineChecker: suspend () -> Boolean = { defaultOnlineCheck() },
    private val lyricsPlusEnabledChecker: suspend () -> Boolean = { defaultLyricsPlusEnabledCheck() },
    private val raceTimeoutMs: Long = PROVIDER_RACE_TIMEOUT_MS,
    private val perProviderTimeoutMs: Long = PER_PROVIDER_TIMEOUT_MS,
) {

    /**
     * Retrieves lyrics for [song]:
     * 1. Manual active overrides win unconditionally and never hit the network.
     * 2. Valid automatic entries on [LyricsEntity.CURRENT_PIPELINE_VERSION] (or already
     *    word-synced entries with known provenance) return immediately offline/online.
     * 3. Legacy pre-rebuild automatic rows (e.g. old LRCLIB caches with `pipelineVersion == 0`)
     *    are revalidated online against the 10-provider word-first chain while keeping any
     *    valid line-synced cache intact as offline fallback and never downgrading valid word sync.
     */
    suspend fun getLyrics(song: SongEntity, forceRefresh: Boolean = false): LyricsEntity? =
        withContext(Dispatchers.IO) {
            val allLyrics = lyricsDao.getLyricsForSong(song.id)
            val manual = allLyrics.find { it.provider == "manual" }
            val automatic = allLyrics.find { it.provider == "automatic" }

            if (manual != null && manual.isActiveOverride) {
                return@withContext manual
            }

            val autoValid = automatic != null &&
                LyricsValidator.isCachedEntryValid(automatic, song.durationMs)
            val needsUpgrade = automatic == null ||
                !autoValid ||
                LyricsValidator.needsPipelineUpgrade(automatic, song.durationMs)

            if (!forceRefresh && autoValid && !needsUpgrade) {
                return@withContext automatic
            }

            if (!onlineChecker()) {
                return@withContext automatic?.takeIf { autoValid }
                    ?: manual?.takeIf { LyricsValidator.isCachedEntryValid(it, song.durationMs) }
            }

            val lookup = fetchBestFromProviders(song)
            val bestResult = lookup.winner
            if (bestResult == null) {
                return@withContext automatic?.takeIf { autoValid }
                    ?: manual?.takeIf { LyricsValidator.isCachedEntryValid(it, song.durationMs) }
            }

            // Never downgrade an already valid higher-precision automatic cache (e.g. valid
            // word/syllable sync cannot be overwritten by line sync on forceRefresh or partial outage).
            if (autoValid) {
                val existingAutomatic = automatic!!
                val existingSync = syncLevelOfEntity(existingAutomatic)
                if (existingSync.priority > bestResult.syncLevel.priority) {
                    val refreshedMeta = if (existingAutomatic.pipelineVersion < LyricsEntity.CURRENT_PIPELINE_VERSION) {
                        existingAutomatic.copy(
                            pipelineVersion = LyricsEntity.CURRENT_PIPELINE_VERSION,
                            sourceId = existingAutomatic.sourceId ?: LyricsSource.byId(existingAutomatic.providerName)?.id,
                            timingType = existingAutomatic.timingType ?: timingLabelFor(existingSync),
                        ).also { lyricsDao.insertLyrics(it) }
                    } else {
                        existingAutomatic
                    }
                    return@withContext refreshedMeta
                }
            }

            val saved = buildAndInsertAutomaticEntity(
                song = song,
                bestResult = bestResult,
                discoveredIsrc = lookup.discoveredIsrc,
                existingOffsetMs = automatic?.offsetMs ?: 0L,
            )
            saved
        }

    sealed interface ExplicitRefreshOutcome {
        data object Offline : ExplicitRefreshOutcome
        data class ManualOverrideActive(val lyrics: LyricsEntity) : ExplicitRefreshOutcome
        data class Updated(val lyrics: LyricsEntity, val providerName: String) : ExplicitRefreshOutcome
        data class NoNewLyricsFound(val existing: LyricsEntity?) : ExplicitRefreshOutcome
        data class Failed(val message: String?) : ExplicitRefreshOutcome
    }

    /**
     * Explicit user-triggered refresh from the player menu:
     * - Preserves active manual lyrics/overrides untouched.
     * - Never clears or downgrades higher-precision automatic lyrics (e.g. word-synced -> line).
     * - Bypasses automatic cache check so all enabled providers can return improved results.
     */
    suspend fun refreshLyricsExplicit(song: SongEntity): ExplicitRefreshOutcome =
        withContext(Dispatchers.IO) {
            val allLyrics = lyricsDao.getLyricsForSong(song.id)
            val manual = allLyrics.find { it.provider == "manual" }
            val automatic = allLyrics.find { it.provider == "automatic" }

            if (manual != null && manual.isActiveOverride) {
                return@withContext ExplicitRefreshOutcome.ManualOverrideActive(manual)
            }

            val autoValid = automatic != null &&
                LyricsValidator.isCachedEntryValid(automatic, song.durationMs)
            val existingFallback = automatic?.takeIf { autoValid }
                ?: manual?.takeIf { LyricsValidator.isCachedEntryValid(it, song.durationMs) }

            if (!onlineChecker()) {
                return@withContext ExplicitRefreshOutcome.Offline
            }

            return@withContext try {
                val lookup = fetchBestFromProviders(song)
                val bestResult = lookup.winner
                    ?: return@withContext ExplicitRefreshOutcome.NoNewLyricsFound(existingFallback)

                if (autoValid) {
                    val existingAutomatic = automatic!!
                    val existingSync = syncLevelOfEntity(existingAutomatic)
                    if (existingSync.priority > bestResult.syncLevel.priority) {
                        return@withContext ExplicitRefreshOutcome.NoNewLyricsFound(existingAutomatic)
                    }
                    if (existingAutomatic.text.trim() == bestResult.text.trim() &&
                        existingAutomatic.providerName.equals(bestResult.providerName, ignoreCase = true) &&
                        existingSync.priority >= bestResult.syncLevel.priority
                    ) {
                        return@withContext ExplicitRefreshOutcome.NoNewLyricsFound(existingAutomatic)
                    }
                }

                val saved = buildAndInsertAutomaticEntity(
                    song = song,
                    bestResult = bestResult,
                    discoveredIsrc = lookup.discoveredIsrc,
                    existingOffsetMs = automatic?.offsetMs ?: 0L,
                )
                ExplicitRefreshOutcome.Updated(saved, saved.providerName ?: bestResult.providerName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Explicit lyrics refresh failed for ${song.id}: ${e.message}")
                ExplicitRefreshOutcome.Failed(e.message)
            }
        }

    private suspend fun buildAndInsertAutomaticEntity(
        song: SongEntity,
        bestResult: LyricsResult,
        discoveredIsrc: String?,
        existingOffsetMs: Long,
    ): LyricsEntity {
        val resolvedVideoId = extractYouTubeVideoId(song)
        val resolvedSourceId = bestResult.sourceId.ifBlank {
            LyricsSource.byId(bestResult.providerName)?.id
                ?: bestResult.providerName.lowercase().replace(Regex("""[^a-z0-9]+"""), "_").trim('_')
        }
        val newLyrics = LyricsEntity(
            songId = song.id,
            text = bestResult.text,
            isSynced = bestResult.syncLevel.priority >= SyncLevel.LINE.priority,
            provider = "automatic",
            providerName = bestResult.providerName,
            offsetMs = existingOffsetMs,
            isManuallyEdited = false,
            downloadDate = System.currentTimeMillis(),
            hash = bestResult.text.hashCode().toString(),
            isWordLevel = bestResult.syncLevel.priority >= SyncLevel.WORD.priority,
            isActiveOverride = false,
            sourceId = resolvedSourceId,
            timingType = bestResult.timingTypeLabel,
            matchedTitle = bestResult.matchedTitle ?: song.title,
            matchedArtist = bestResult.matchedArtist ?: song.artist,
            matchedDurationMs = bestResult.matchedDurationMs ?: song.durationMs.takeIf { it > 0L },
            matchedIsrc = bestResult.matchedIsrc ?: discoveredIsrc ?: song.isrc,
            matchedVideoId = bestResult.matchedVideoId ?: resolvedVideoId,
            pipelineVersion = LyricsEntity.CURRENT_PIPELINE_VERSION,
        )
        lyricsDao.insertLyrics(newLyrics)
        return newLyrics
    }

    private data class LookupOutcome(
        val winner: LyricsResult? = null,
        val discoveredIsrc: String? = null,
    )

    private class ProviderJob(
        val index: Int,
        val provider: LyricsProvider,
        val isWordCapable: Boolean,
        val skippedTelemetry: LyricsDiagnosticManager.ProviderAttemptTelemetry? = null,
        val deferred: Deferred<AttemptResult>? = null,
    )

    private data class AttemptResult(
        val outcome: LyricsFetchOutcome,
        val durationMs: Long,
        val startedAtMs: Long,
    )

    /**
     * Bounded-concurrency, strict priority-ordered word-first selection:
     *  - Launches enabled providers concurrently behind a bounded semaphore.
     *  - Awaits providers STRICTLY in configured priority sequence (`0..lastIndex`).
     *  - Never allows a faster lower-priority provider to pre-empt a slower higher-priority one.
     *  - Saves the highest-priority valid LINE-synced result as fallback and continues awaiting
     *    remaining word-capable providers; returns word/syllable sync immediately in priority order,
     *    or returns the saved line-synced fallback only once no word-capable provider remains.
     */
    private suspend fun fetchBestFromProviders(song: SongEntity): LookupOutcome = coroutineScope {
        val lookupStartedAt = System.currentTimeMillis()
        val expectedDurationMs = song.durationMs.takeIf { it > 0L }
        val videoId = extractYouTubeVideoId(song)
        val includeLyricsPlus = runCatching { lyricsPlusEnabledChecker() }.getOrDefault(true)

        val searchTitle = LyricsMatching.forLyricsSearch(song.title)
        val searchArtist = LyricsMatching.artistForLyricsSearch(song.artist)
        var effectiveIsrc = song.isrc?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
            ?: videoId?.let { rememberedIsrcs[it] }

        // Optional bounded ISRC discovery when missing so ISRC-indexed #1 lrc.red hits exact cuts.
        if (effectiveIsrc == null && providers.any { it === BiniLyrics || it is BiniLyricsProvider }) {
            val discovered = withTimeoutOrNull(IDENTIFY_TIMEOUT_MS) {
                runCatching {
                    BiniLyricsProvider.identifyDetailed(
                        title = searchTitle,
                        artist = searchArtist,
                        durationMs = song.durationMs,
                        album = song.album,
                    ).hit?.isrc?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
                }.getOrNull()
            }
            if (discovered != null) {
                effectiveIsrc = discovered
                rememberIsrc(videoId, discovered)
            }
        }

        val sharedDocs = SharedDocuments(this)
        val requestTemplate = LyricsFetchRequest(
            title = song.title,
            artist = song.artist,
            album = song.album,
            durationMs = expectedDurationMs,
            isrc = effectiveIsrc,
            videoId = videoId,
            searchTitle = searchTitle,
            searchArtist = searchArtist,
            fetchDocument = sharedDocs::get,
        )

        val telemetryByIndex = arrayOfNulls<LyricsDiagnosticManager.ProviderAttemptTelemetry>(providers.size)
        val semaphore = Semaphore(MAX_CONCURRENT_PROVIDERS)

        val jobs = providers.mapIndexed { idx, provider ->
            if (!includeLyricsPlus && (provider.id == LyricsSource.LYRICS_PLUS.id || provider === LyricsPlus)) {
                val skipTele = LyricsDiagnosticManager.ProviderAttemptTelemetry(
                    providerId = provider.id,
                    providerName = provider.name,
                    startedAtMs = System.currentTimeMillis(),
                    responseStatus = "SKIPPED",
                    failureOrRejectionReason = "DISABLED_IN_SETTINGS",
                    skipped = true,
                )
                telemetryByIndex[idx] = skipTele
                ProviderJob(idx, provider, isWordCapable(provider), skippedTelemetry = skipTele)
            } else {
                val job = async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val started = System.currentTimeMillis()
                        try {
                            val outcome = withTimeoutOrNull(perProviderTimeoutMs) {
                                provider.fetchDetailed(requestTemplate)
                            } ?: LyricsFetchOutcome(rejectionReason = "TIMEOUT_${perProviderTimeoutMs}ms")
                            outcome.discoveredIsrc?.let { rememberIsrc(videoId, it) }
                            AttemptResult(
                                outcome = outcome,
                                durationMs = (System.currentTimeMillis() - started).coerceAtLeast(0L),
                                startedAtMs = started,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (t: Throwable) {
                            AttemptResult(
                                outcome = LyricsFetchOutcome(
                                    rejectionReason = t::class.simpleName ?: "PROVIDER_EXCEPTION",
                                ),
                                durationMs = (System.currentTimeMillis() - started).coerceAtLeast(0L),
                                startedAtMs = started,
                            )
                        }
                    }
                }
                ProviderJob(idx, provider, isWordCapable(provider), deferred = job)
            }
        }

        var lineFallback: LyricsResult? = null
        var winningResult: LyricsResult? = null
        var discoveredIsrc: String? = effectiveIsrc

        try {
            withTimeoutOrNull(raceTimeoutMs) {
                for (i in jobs.indices) {
                    val entry = jobs[i]
                    if (entry.skippedTelemetry != null) continue

                    // Once we have a higher-priority line-synced result and NO remaining provider in the
                    // sequence is capable of word/syllable sync, return our higher-priority line fallback!
                    if (lineFallback != null && !remainingHasWordCapable(jobs, i)) {
                        for (k in i until jobs.size) {
                            val rem = jobs[k]
                            rem.deferred?.cancel()
                            if (telemetryByIndex[k] == null) {
                                telemetryByIndex[k] = LyricsDiagnosticManager.ProviderAttemptTelemetry(
                                    providerId = rem.provider.id,
                                    providerName = rem.provider.name,
                                    startedAtMs = System.currentTimeMillis(),
                                    responseStatus = "CANCELLED",
                                    failureOrRejectionReason = "HIGHER_PRIORITY_LINE_ALREADY_SELECTED",
                                    skipped = true,
                                    cancelled = true,
                                )
                            }
                        }
                        break
                    }

                    val attempt = try {
                        entry.deferred?.await()
                    } catch (cancelled: CancellationException) {
                        telemetryByIndex[i] = LyricsDiagnosticManager.ProviderAttemptTelemetry(
                            providerId = entry.provider.id,
                            providerName = entry.provider.name,
                            startedAtMs = System.currentTimeMillis(),
                            responseStatus = "CANCELLED",
                            failureOrRejectionReason = "COROUTINE_CANCELLED",
                            cancelled = true,
                        )
                        throw cancelled
                    }

                    if (attempt == null) {
                        telemetryByIndex[i] = LyricsDiagnosticManager.ProviderAttemptTelemetry(
                            providerId = entry.provider.id,
                            providerName = entry.provider.name,
                            startedAtMs = System.currentTimeMillis(),
                            responseStatus = "MISS",
                            failureOrRejectionReason = "NO_ATTEMPT",
                        )
                        continue
                    }

                    attempt.outcome.discoveredIsrc?.let { discoveredIsrc = it }
                    val candidate = attempt.outcome.result
                    val validated = if (candidate != null) {
                        LyricsValidator.validateAndNormalizeResult(
                            result = candidate,
                            expectedDurationMs = expectedDurationMs,
                            requireTimed = true,
                        )
                    } else null

                    telemetryByIndex[i] = LyricsDiagnosticManager.ProviderAttemptTelemetry(
                        providerId = entry.provider.id,
                        providerName = entry.provider.name,
                        startedAtMs = attempt.startedAtMs,
                        durationMs = attempt.durationMs,
                        responseStatus = attempt.outcome.httpStatus?.toString()
                            ?: if (attempt.outcome.skipped) "SKIPPED" else null,
                        usable = validated != null,
                        parsedTimingType = validated?.timingTypeLabel ?: "none",
                        failureOrRejectionReason = when {
                            validated != null -> null
                            candidate != null -> "REJECTED_BY_VALIDATOR_OR_PLAIN"
                            else -> attempt.outcome.rejectionReason ?: "MISS"
                        },
                        skipped = attempt.outcome.skipped,
                        cancelled = attempt.outcome.cancelled,
                    )

                    if (validated == null) continue

                    if (validated.syncLevel.priority >= SyncLevel.WORD.priority) {
                        winningResult = validated
                        for (k in (i + 1) until jobs.size) {
                            val rem = jobs[k]
                            if (rem.deferred != null) {
                                val wasActive = rem.deferred.isActive
                                rem.deferred.cancel()
                                if (telemetryByIndex[k] == null) {
                                    telemetryByIndex[k] = LyricsDiagnosticManager.ProviderAttemptTelemetry(
                                        providerId = rem.provider.id,
                                        providerName = rem.provider.name,
                                        startedAtMs = System.currentTimeMillis(),
                                        responseStatus = if (wasActive) "CANCELLED" else "SKIPPED",
                                        failureOrRejectionReason = "HIGHER_PRIORITY_WORD_SELECTED",
                                        skipped = !wasActive,
                                        cancelled = wasActive,
                                    )
                                }
                            }
                        }
                        break
                    } else if (validated.syncLevel == SyncLevel.LINE && lineFallback == null) {
                        lineFallback = validated
                    }
                }
            }
        } finally {
            jobs.forEachIndexed { idx, job ->
                val d = job.deferred
                if (d != null && d.isActive) {
                    d.cancel()
                    if (telemetryByIndex[idx] == null) {
                        telemetryByIndex[idx] = LyricsDiagnosticManager.ProviderAttemptTelemetry(
                            providerId = job.provider.id,
                            providerName = job.provider.name,
                            startedAtMs = System.currentTimeMillis(),
                            responseStatus = "CANCELLED",
                            failureOrRejectionReason = "LOOKUP_FINISHED_OR_CANCELLED",
                            cancelled = true,
                        )
                    }
                }
            }
            sharedDocs.cancel()
        }

        val finalWinner = winningResult ?: lineFallback
        LyricsDiagnosticManager.recordTrace(
            LyricsDiagnosticManager.LyricsLookupTrace(
                songId = song.id,
                startedAtMs = lookupStartedAt,
                finishedAtMs = System.currentTimeMillis(),
                winningSourceId = finalWinner?.sourceId,
                winningProviderName = finalWinner?.providerName,
                winningTimingType = finalWinner?.timingTypeLabel,
                attempts = telemetryByIndex.filterNotNull(),
            )
        )
        LookupOutcome(winner = finalWinner, discoveredIsrc = discoveredIsrc)
    }

    private fun remainingHasWordCapable(jobs: List<ProviderJob>, fromIndex: Int): Boolean {
        for (idx in fromIndex until jobs.size) {
            if (jobs[idx].skippedTelemetry != null) continue
            if (jobs[idx].isWordCapable) return true
        }
        return false
    }

    private fun isWordCapable(provider: LyricsProvider): Boolean {
        val known = LyricsSource.byId(provider.id) ?: LyricsSource.byId(provider.name)
        return known?.wordSynced ?: true // Treat unknown/custom test providers as potentially word-capable
    }

    private fun syncLevelOfEntity(entity: LyricsEntity): SyncLevel {
        val doc = LyricsParser.parse(entity.text)
        return when (doc) {
            is LyricsDocument.WordSynced ->
                if (doc.quality == LyricsQuality.SYLLABLE_SYNCED) SyncLevel.SYLLABLE else SyncLevel.WORD
            is LyricsDocument.LineSynced -> SyncLevel.LINE
            is LyricsDocument.Plain -> SyncLevel.UNSYNCED
        }
    }

    private fun timingLabelFor(sync: SyncLevel): String = when (sync) {
        SyncLevel.SYLLABLE -> "syllable"
        SyncLevel.WORD -> "word"
        SyncLevel.LINE -> "line"
        SyncLevel.UNSYNCED -> "plain"
    }

    private fun extractYouTubeVideoId(song: SongEntity): String? {
        val candidates = listOfNotNull(song.providerTrackId, song.id)
        return candidates.firstOrNull { YOUTUBE_ID_REGEX.matches(it.trim()) }?.trim()
    }

    private fun rememberIsrc(videoId: String?, isrc: String?) {
        if (videoId.isNullOrBlank() || isrc.isNullOrBlank()) return
        rememberedIsrcs[videoId] = isrc
    }

    private class SharedDocuments(private val scope: CoroutineScope) {
        private val inFlight = ConcurrentHashMap<String, Deferred<LyricsHttpResponse>>()

        suspend fun get(url: String): LyricsHttpResponse =
            inFlight.computeIfAbsent(url) {
                val accept = if (url.endsWith(".ttml", ignoreCase = true)) {
                    "application/ttml+xml, application/xml, text/plain"
                } else {
                    "application/json"
                }
                scope.async(Dispatchers.IO) { LyricsHttp.getDetailed(url, accept = accept) }
            }.await()

        fun cancel() = inFlight.values.forEach { it.cancel() }
    }

    suspend fun saveManualLyrics(songId: String, text: String, isActive: Boolean = true) {
        val trimmed = text.trim()
        val parsed = LyricsParser.parse(trimmed)
        val isSynced = parsed !is LyricsDocument.Plain
        val isWordLevel = parsed is LyricsDocument.WordSynced
        val timingType = when (parsed) {
            is LyricsDocument.WordSynced ->
                if (parsed.quality == com.gratia.music.lyrics.LyricsQuality.SYLLABLE_SYNCED) "syllable" else "word"
            is LyricsDocument.LineSynced -> "line"
            is LyricsDocument.Plain -> "plain"
        }

        val existing = lyricsDao.getLyricsForSong(songId)
        val existingManual = existing.find { it.provider == "manual" }
        val newLyrics = LyricsEntity(
            songId = songId,
            text = text,
            isSynced = isSynced,
            provider = "manual",
            providerName = "Manual",
            offsetMs = existingManual?.offsetMs ?: 0L,
            isManuallyEdited = true,
            downloadDate = System.currentTimeMillis(),
            hash = text.hashCode().toString(),
            isWordLevel = isWordLevel,
            isActiveOverride = isActive,
            sourceId = "manual",
            timingType = timingType,
            pipelineVersion = LyricsEntity.CURRENT_PIPELINE_VERSION,
        )
        lyricsDao.insertLyrics(newLyrics)
    }

    suspend fun saveManualLyrics(
        songId: String,
        text: String,
        isSynced: Boolean,
        isWordLevel: Boolean,
        isActive: Boolean,
    ) {
        val existing = lyricsDao.getLyricsForSong(songId)
        val existingManual = existing.find { it.provider == "manual" }
        val timingType = when {
            isWordLevel -> "word"
            isSynced -> "line"
            else -> "plain"
        }
        val newLyrics = LyricsEntity(
            songId = songId,
            text = text,
            isSynced = isSynced,
            provider = "manual",
            providerName = "Manual",
            offsetMs = existingManual?.offsetMs ?: 0L,
            isManuallyEdited = true,
            downloadDate = System.currentTimeMillis(),
            hash = text.hashCode().toString(),
            isWordLevel = isWordLevel,
            isActiveOverride = isActive,
            sourceId = "manual",
            timingType = timingType,
            pipelineVersion = LyricsEntity.CURRENT_PIPELINE_VERSION,
        )
        lyricsDao.insertLyrics(newLyrics)
    }

    suspend fun updateOffset(songId: String, newOffsetMs: Long) {
        val allLyrics = lyricsDao.getLyricsForSong(songId)
        val active = allLyrics.find { it.provider == "manual" && it.isActiveOverride }
            ?: allLyrics.find { it.provider == "automatic" }
            ?: allLyrics.firstOrNull()
        active?.let {
            lyricsDao.updateLyrics(it.copy(offsetMs = newOffsetMs))
        }
    }

    suspend fun getLyricsOnce(songId: String): LyricsEntity? = withContext(Dispatchers.IO) {
        val allLyrics = lyricsDao.getLyricsForSong(songId)
        val manual = allLyrics.find { it.provider == "manual" && it.isActiveOverride }
        if (manual != null) return@withContext manual

        val auto = allLyrics.find { it.provider == "automatic" }
        if (auto != null && LyricsValidator.isCachedEntryValid(auto)) return@withContext auto

        allLyrics.firstOrNull { LyricsValidator.isCachedEntryValid(it) }
    }

    suspend fun getAllLyricsForSong(songId: String): List<LyricsEntity> = withContext(Dispatchers.IO) {
        lyricsDao.getLyricsForSong(songId)
    }

    suspend fun deleteLyrics(songId: String, provider: String? = null) {
        if (provider == null) {
            lyricsDao.deleteLyricsForSong(songId)
        } else {
            val target = lyricsDao.getLyricsForSong(songId).find { it.provider == provider }
            if (target != null) lyricsDao.delete(target)
            if (provider == "manual") {
                val auto = lyricsDao.getLyricsForSong(songId).find { it.provider == "automatic" }
                if (auto != null) lyricsDao.updateLyrics(auto.copy(isActiveOverride = true))
            }
        }
    }

    suspend fun setActiveLyrics(songId: String, provider: String) {
        val allLyrics = lyricsDao.getLyricsForSong(songId)
        allLyrics.forEach { entity ->
            val shouldBeActive = entity.provider == provider
            if (entity.isActiveOverride != shouldBeActive) {
                lyricsDao.updateLyrics(entity.copy(isActiveOverride = shouldBeActive))
            }
        }
    }

    fun getCachedLyricsSongCountFlow(): kotlinx.coroutines.flow.Flow<Int> =
        lyricsDao.getCachedLyricsSongCount()

    fun getLyricsVersionCountFlow(): kotlinx.coroutines.flow.Flow<Int> =
        lyricsDao.getLyricsVersionCount()

    companion object {
        private const val TAG = "LyricsRepository"
        private const val IDENTIFY_TIMEOUT_MS = 2_000L
        private const val MAX_CONCURRENT_PROVIDERS = 4
        private const val PROVIDER_RACE_TIMEOUT_MS = 16_000L
        private const val PER_PROVIDER_TIMEOUT_MS = 7_500L
        private val YOUTUBE_ID_REGEX = Regex("""[A-Za-z0-9_-]{11}""")

        private val rememberedIsrcs: MutableMap<String, String> = Collections.synchronizedMap(
            object : LinkedHashMap<String, String>(100, 0.75f, true) {
                override fun removeEldestEntry(eldest: Map.Entry<String, String>): Boolean = size > 100
            }
        )

        /**
         * Exact ten-provider priority order:
         * 1. lrc.red
         * 2. BiniLyrics
         * 3. BetterLyrics
         * 4. BetterLyrics Portato
         * 5. LyricsPlus
         * 6. Unison
         * 7. YouTube captions
         * 8. YouTube Music
         * 9. KuGou
         * 10. LRCLIB
         */
        fun defaultProviders(): List<LyricsProvider> = listOf(
            LrcRedProvider(),
            BiniLyricsProvider(),
            BetterLyricsProvider(),
            BetterLyricsPortatoProvider(),
            LyricsPlus,
            UnisonProvider(),
            YouTubeCaptionsProvider(),
            YouTubeMusicLyricsProvider(),
            KuGouProvider(),
            LRCLIBProvider(),
        )

        private suspend fun defaultOnlineCheck(): Boolean {
            return runCatching {
                val cm = GratiaApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }.getOrDefault(true)
        }

        private suspend fun defaultLyricsPlusEnabledCheck(): Boolean {
            val settings = SettingsDataStore(GratiaApp.instance)
            return settings.lyricsPlusEnabledFlow.first()
        }
    }
}
