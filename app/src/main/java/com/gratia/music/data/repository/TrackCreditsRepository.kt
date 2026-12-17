package com.gratia.music.data.repository

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.gratia.music.artwork.ArtworkTrackMatcher
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.network.NetworkMonitor
import com.gratia.music.download.MediaTagger
import com.gratia.music.utils.ArtistParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class ResolvedCreditsBundle(
    val contributors: List<ContributorInfo> = emptyList(),
    val sources: List<String> = emptyList(),
    val isrc: String? = null,
)

/**
 * Resolves verified track credits across local audio tags, Credits.fm (ISRC-first),
 * and recording-validated Deezer metadata. Never synthesizes fallback "Main Artist" credits.
 */
object TrackCreditsRepository {

    private const val TAG = "TrackCreditsRepository"
    private const val CREDITS_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_DEEZER_CANDIDATES = 8
    private const val MIN_MATCH_SCORE = 0.72f
    private const val DEFAULT_RATE_LIMIT_BACKOFF_MS = 60_000L

    private val ROLE_ORDER = listOf(
        "Performers",
        "Composer",
        "Lyrics",
        "Songwriter",
        "Producer",
        "Arranger",
        "Recording Engineer",
        "Mixing Engineer",
        "Mastering Engineer",
    )

    private val VERSION_QUALIFIER_WORDS = listOf(
        "live", "acoustic", "remix", "remaster", "remastered", "edit",
        "radio edit", "sped up", "slowed", "instrumental", "karaoke",
        "demo", "version", "session", "unplugged", "stripped", "deluxe",
    )

    private val memoryCache = ConcurrentHashMap<String, CachedCreditsEntry>()
    @Volatile
    private var creditsFmBackoffUntilElapsedMs: Long = 0L

    private data class CachedCreditsEntry(
        val fetchedAtMs: Long,
        val bundle: ResolvedCreditsBundle,
    )

    private class Accumulator {
        // normalized name -> (preferred display name, ordered canonical roles, optional pictureUrl, id)
        private val entries = LinkedHashMap<String, Entry>()
        val sourceLabels = LinkedHashSet<String>()
        var isrc: String? = null

        private data class Entry(
            var displayName: String,
            val roles: LinkedHashSet<String> = LinkedHashSet(),
            var pictureUrl: String? = null,
            var id: Long = 0L,
        )

        fun add(
            rawName: String,
            role: String,
            sourceLabel: String? = null,
            pictureUrl: String? = null,
            id: Long = 0L,
        ) {
            val cleanedName = normalizeContributorName(rawName)
            if (cleanedName.isBlank() || ArtistParser.isUnknownArtistName(cleanedName)) return
            val canonicalRole = canonicalizeRole(role) ?: return
            val key = canonicalPersonKey(cleanedName)
            val existing = entries[key]
            if (existing == null) {
                entries[key] = Entry(
                    displayName = formatPreferredDisplayName(cleanedName),
                    roles = LinkedHashSet<String>().apply { add(canonicalRole) },
                    pictureUrl = pictureUrl?.takeIf { it.isNotBlank() },
                    id = id,
                )
            } else {
                existing.roles.add(canonicalRole)
                if (existing.displayName == existing.displayName.uppercase(Locale.ROOT) &&
                    cleanedName != cleanedName.uppercase(Locale.ROOT)
                ) {
                    existing.displayName = cleanedName
                }
                if (existing.pictureUrl.isNullOrBlank() && !pictureUrl.isNullOrBlank()) {
                    existing.pictureUrl = pictureUrl
                }
                if (existing.id == 0L && id != 0L) {
                    existing.id = id
                }
            }
            if (!sourceLabel.isNullOrBlank()) {
                sourceLabels.add(sourceLabel)
            }
        }

        fun build(): ResolvedCreditsBundle {
            val contributors = entries.values.mapNotNull { entry ->
                if (entry.roles.isEmpty()) return@mapNotNull null
                val orderedRoles = entry.roles.sortedWith(
                    compareBy<String> { role ->
                        val idx = ROLE_ORDER.indexOf(role)
                        if (idx >= 0) idx else Int.MAX_VALUE
                    }.thenBy { it }
                )
                ContributorInfo(
                    id = entry.id,
                    name = entry.displayName,
                    pictureUrl = entry.pictureUrl,
                    role = orderedRoles.joinToString(" • "),
                )
            }
            return ResolvedCreditsBundle(
                contributors = contributors,
                sources = sourceLabels.toList(),
                isrc = isrc,
            )
        }
    }

    suspend fun resolveCredits(context: Context, song: SongEntity): ResolvedCreditsBundle =
        withContext(Dispatchers.IO) {
            if (song.title.isBlank() || ArtistParser.isUnknownArtistName(song.artist)) {
                return@withContext ResolvedCreditsBundle()
            }

            val acc = Accumulator()
            var effectiveIsrc = normalizeIsrc(song.isrc)

            // 1. Genuine local metadata and embedded audio container tags
            song.composer?.takeIf { it.isNotBlank() }?.let { rawComposer ->
                splitDisplayNames(rawComposer).forEach { name ->
                    acc.add(name, "Composer", sourceLabel = "Embedded Tags")
                }
            }
            val embedded = readEmbeddedCreditsForSong(context, song)
            if (effectiveIsrc == null) {
                effectiveIsrc = normalizeIsrc(embedded.isrc)
            }
            embedded.contributors.forEach { (person, roles) ->
                roles.forEach { role ->
                    acc.add(person, role, sourceLabel = "Embedded Tags")
                }
            }

            // 2. Check cached online bundle (works both online & offline)
            val cacheKey = trackCacheKey(song, effectiveIsrc)
            val cachedOnline = readCachedOnlineBundle(context, cacheKey, effectiveIsrc)
            if (cachedOnline != null) {
                mergeBundle(acc, cachedOnline)
                return@withContext acc.build()
            }

            val onlineEnabled = runCatching {
                SettingsDataStore(context).onlineDataEnabledFlow.first()
            }.getOrDefault(true)
            val isOnline = NetworkMonitor.isOnline.value
            if (!LocalAudioAvailability.isRemoteNetworkAllowed(isOnline, onlineEnabled)) {
                acc.isrc = effectiveIsrc
                return@withContext acc.build()
            }

            // 3. Query online sources (Deezer validated match also discovers missing ISRC -> Credits.fm ISRC lookup)
            val onlineAcc = Accumulator()
            var discoveredIsrc = effectiveIsrc

            if (discoveredIsrc != null) {
                fetchCreditsFmByIsrc(discoveredIsrc, onlineAcc)
            }

            // Deezer validated recording lookup supplies verified track ISRC, real contributor roles, and portraits.
            val deezerResult = fetchValidatedDeezerCredits(
                title = song.title,
                artist = song.artist,
                durationMs = song.durationMs.takeIf { it > 0L },
                targetIsrc = discoveredIsrc,
            )
            if (deezerResult != null) {
                if (discoveredIsrc == null && !deezerResult.isrc.isNullOrBlank()) {
                    discoveredIsrc = deezerResult.isrc
                    fetchCreditsFmByIsrc(discoveredIsrc, onlineAcc)
                }
                deezerResult.contributors.forEach { c ->
                    onlineAcc.add(
                        rawName = c.name,
                        role = c.role,
                        sourceLabel = "Deezer",
                        pictureUrl = c.pictureUrl,
                        id = c.id,
                    )
                }
            }

            // 4. If still missing Credits.fm data and no ISRC yet, search Credits.fm recordings strictly
            if (discoveredIsrc == null) {
                val primaryArtist = ArtistParser.parseArtists(song).firstOrNull() ?: song.artist
                val matchedIsrc = searchCreditsFmIsrc(song.title, primaryArtist)
                if (matchedIsrc != null) {
                    discoveredIsrc = matchedIsrc
                    fetchCreditsFmByIsrc(matchedIsrc, onlineAcc)
                }
            }

            onlineAcc.isrc = discoveredIsrc
            val onlineBundle = onlineAcc.build()
            if (onlineBundle.contributors.isNotEmpty() || onlineBundle.isrc != null) {
                writeCachedOnlineBundle(context, cacheKey, discoveredIsrc, onlineBundle)
            }
            mergeBundle(acc, onlineBundle)
            acc.isrc = discoveredIsrc
            acc.build()
        }

    internal suspend fun getValidatedContributors(
        title: String,
        artist: String,
        isrc: String? = null,
        durationMs: Long? = null,
    ): List<ContributorInfo> = withContext(Dispatchers.IO) {
        if (title.isBlank() || ArtistParser.isUnknownArtistName(artist)) return@withContext emptyList()
        val acc = Accumulator()
        val normIsrc = normalizeIsrc(isrc)
        if (normIsrc != null) {
            fetchCreditsFmByIsrc(normIsrc, acc)
        }
        val deezer = fetchValidatedDeezerCredits(title, artist, durationMs, normIsrc)
        if (deezer != null) {
            val foundIsrc = deezer.isrc
            if (normIsrc == null && !foundIsrc.isNullOrBlank()) {
                fetchCreditsFmByIsrc(foundIsrc, acc)
            }
            deezer.contributors.forEach { c ->
                acc.add(c.name, c.role, sourceLabel = "Deezer", pictureUrl = c.pictureUrl, id = c.id)
            }
        } else if (normIsrc == null) {
            val matchedIsrc = searchCreditsFmIsrc(title, ArtistParser.getPrimaryArtist(artist).ifBlank { artist })
            if (matchedIsrc != null) {
                fetchCreditsFmByIsrc(matchedIsrc, acc)
            }
        }
        acc.build().contributors
    }

    private fun readEmbeddedCreditsForSong(context: Context, song: SongEntity): MediaTagger.EmbeddedCredits {
        val directPath = song.storagePath?.takeIf { it.isNotBlank() }
            ?: song.downloadPath?.takeIf { !it.startsWith("content://") && it.isNotBlank() }
            ?: song.localUri?.takeIf { it.startsWith("file://") }?.removePrefix("file://")
        val file = directPath?.let { File(it) }?.takeIf { it.isFile && it.canRead() }

        val containerCredits = if (file != null) {
            MediaTagger.readEmbeddedCredits(file)
        } else {
            MediaTagger.EmbeddedCredits()
        }
        if (containerCredits.contributors.isNotEmpty() || !containerCredits.isrc.isNullOrBlank()) {
            return containerCredits
        }

        // Fall back to Android's MediaMetadataRetriever for content:// URIs or formats without container handlers.
        val uriStr = song.localUri ?: song.downloadPath ?: return containerCredits
        val retriever = MediaMetadataRetriever()
        return try {
            if (file != null) {
                retriever.setDataSource(file.absolutePath)
            } else {
                retriever.setDataSource(context, Uri.parse(uriStr))
            }
            val list = mutableListOf<Pair<String, List<String>>>()
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)
                ?.let { splitDisplayNames(it) }
                ?.forEach { name -> list += name to listOf("Composer") }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_WRITER)
                ?.let { splitDisplayNames(it) }
                ?.forEach { name -> list += name to listOf("Songwriter") }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
                ?.let { splitDisplayNames(it) }
                ?.forEach { name -> list += name to listOf("Lyrics") }
            MediaTagger.EmbeddedCredits(isrc = null, contributors = list)
        } catch (_: Exception) {
            containerCredits
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun fetchCreditsFmByIsrc(isrc: String, acc: Accumulator) {
        if (SystemClock.elapsedRealtime() < creditsFmBackoffUntilElapsedMs) return
        val url = "https://api.credits.fm/v1/isrc/$isrc"
        val jsonText = httpGet(url) ?: return
        parseCreditsFmIsrcPayload(jsonText, acc)
    }

    internal fun parseCreditsFmIsrcPayload(jsonText: String, targetContributors: MutableList<ContributorInfo>? = null): ResolvedCreditsBundle {
        val acc = Accumulator()
        parseCreditsFmIsrcPayload(jsonText, acc)
        val bundle = acc.build()
        targetContributors?.addAll(bundle.contributors)
        return bundle
    }

    private fun parseCreditsFmIsrcPayload(jsonText: String, acc: Accumulator) {
        val json = runCatching { JSONObject(jsonText) }.getOrNull() ?: return
        acc.isrc = normalizeIsrc(json.optString("isrc")) ?: acc.isrc

        val songwriters = json.optJSONArray("songwriters")
        if (songwriters != null) {
            for (i in 0 until songwriters.length()) {
                val obj = songwriters.optJSONObject(i) ?: continue
                val name = obj.optString("name", "")
                val rawRole = obj.optString("role", "")
                when {
                    rawRole.equals("ComposerLyricist", ignoreCase = true) -> {
                        acc.add(name, "Composer", sourceLabel = "Credits.fm")
                        acc.add(name, "Lyrics", sourceLabel = "Credits.fm")
                    }
                    rawRole.contains("Composer", ignoreCase = true) -> {
                        acc.add(name, "Composer", sourceLabel = "Credits.fm")
                    }
                    rawRole.contains("Lyric", ignoreCase = true) || rawRole.contains("Author", ignoreCase = true) -> {
                        acc.add(name, "Lyrics", sourceLabel = "Credits.fm")
                    }
                    rawRole.contains("Arrang", ignoreCase = true) -> {
                        acc.add(name, "Arranger", sourceLabel = "Credits.fm")
                    }
                    else -> acc.add(name, "Songwriter", sourceLabel = "Credits.fm")
                }
            }
        }

        val performers = json.optJSONArray("performers")
        if (performers != null) {
            for (i in 0 until performers.length()) {
                val obj = performers.optJSONObject(i) ?: continue
                val name = obj.optString("name", "")
                val rawRole = obj.optString("role", "")
                val creditType = obj.optString("credit_type", "")
                val attributes = obj.optJSONArray("attributes")
                val mappedRole = mapCreditsFmPerformerRole(rawRole, creditType, attributes)
                if (mappedRole != null) {
                    acc.add(name, mappedRole, sourceLabel = "Credits.fm")
                }
            }
        }
    }

    private fun searchCreditsFmIsrc(title: String, artist: String): String? {
        if (SystemClock.elapsedRealtime() < creditsFmBackoffUntilElapsedMs) return null
        val q = "$title $artist".trim()
        if (q.isBlank()) return null
        val url = "https://api.credits.fm/v1/search?q=${URLEncoder.encode(q, "UTF-8")}&type=isrc&limit=8"
        val jsonText = httpGet(url) ?: return null
        return parseMatchedCreditsFmSearchIsrc(jsonText, title, artist)
    }

    internal fun parseMatchedCreditsFmSearchIsrc(
        jsonText: String,
        targetTitle: String,
        targetArtist: String,
    ): String? {
        val json = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val recordings = json.optJSONObject("recordings")?.optJSONArray("items") ?: return null
        var bestIsrc: String? = null
        var bestScore = -1f
        for (i in 0 until recordings.length()) {
            val item = recordings.optJSONObject(i) ?: continue
            val isrc = normalizeIsrc(item.optString("isrc")) ?: continue
            val candTitle = item.optString("title", "")
            val artistArr = item.optJSONArray("artist_names") ?: JSONArray()
            val candArtists = buildList {
                for (j in 0 until artistArr.length()) {
                    artistArr.optString(j).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            if (!versionQualifiersCompatible(targetTitle, candTitle)) continue
            val match = ArtworkTrackMatcher.matchTrack(
                targetTitle = targetTitle,
                targetArtist = targetArtist,
                targetAlbum = null,
                targetDurationMs = null,
                candidateTitle = candTitle,
                candidateArtist = candArtists.joinToString(", "),
                candidateAlbum = null,
                candidateDurationMs = null,
            )
            if (match.accepted && match.confidence > bestScore) {
                bestScore = match.confidence
                bestIsrc = isrc
            }
        }
        return bestIsrc?.takeIf { bestScore >= MIN_MATCH_SCORE }
    }

    private data class DeezerTrackCredits(
        val isrc: String?,
        val contributors: List<ContributorInfo>,
    )

    private fun fetchValidatedDeezerCredits(
        title: String,
        artist: String,
        durationMs: Long?,
        targetIsrc: String?,
    ): DeezerTrackCredits? {
        val searchCandidates = queryDeezerCandidates(title, artist)
        if (searchCandidates.isEmpty()) return null

        val primaryArtist = ArtistParser.getPrimaryArtist(artist).ifBlank { artist }
        var bestTrackId: Long? = null
        var bestScore = -1f
        for (cand in searchCandidates) {
            val candId = cand.optLong("id", 0L).takeIf { it > 0L } ?: continue
            val candTitle = cand.optString("title", "")
            val candArtist = cand.optJSONObject("artist")?.optString("name", "").orEmpty()
            val candAlbum = cand.optJSONObject("album")?.optString("title", "")?.takeIf { it.isNotBlank() }
            val candDurationMs = cand.optLong("duration", 0L).takeIf { it > 0L }?.times(1000L)
            if (!versionQualifiersCompatible(title, candTitle)) continue
            val score = ArtworkTrackMatcher.matchTrack(
                targetTitle = title,
                targetArtist = primaryArtist,
                targetAlbum = null,
                targetDurationMs = durationMs,
                candidateTitle = candTitle,
                candidateArtist = candArtist,
                candidateAlbum = candAlbum,
                candidateDurationMs = candDurationMs,
            )
            if (score.accepted && score.confidence > bestScore) {
                bestScore = score.confidence
                bestTrackId = candId
            }
        }
        val chosenId = bestTrackId?.takeIf { bestScore >= MIN_MATCH_SCORE } ?: return null
        val trackJsonText = httpGet("https://api.deezer.com/track/$chosenId") ?: return null
        val trackJson = runCatching { JSONObject(trackJsonText) }.getOrNull() ?: return null
        val candIsrc = normalizeIsrc(trackJson.optString("isrc"))
        if (targetIsrc != null && candIsrc != null && !targetIsrc.equals(candIsrc, ignoreCase = true)) {
            Log.d(TAG, "Rejecting Deezer track $chosenId due to ISRC mismatch: $candIsrc != $targetIsrc")
            return null
        }
        val contributorsArray = trackJson.optJSONArray("contributors") ?: return DeezerTrackCredits(candIsrc, emptyList())
        val realContributors = mutableListOf<ContributorInfo>()
        for (i in 0 until contributorsArray.length()) {
            val cObj = contributorsArray.optJSONObject(i) ?: continue
            val name = cObj.optString("name", "").trim()
            val rawRole = cObj.optString("role", "").trim()
            val id = cObj.optLong("id", 0L)
            val pic = cObj.optString("picture_xl", "").takeIf { it.isNotEmpty() }
                ?: cObj.optString("picture_medium", "").takeIf { it.isNotEmpty() }
            if (name.isBlank() || ArtistParser.isUnknownArtistName(name)) continue
            // Deezer often attaches role="Main" to the display artist with no actual production/writing credit;
            // never turn "Main" into a fake "Main Artist" credit.
            val canonical = canonicalizeRole(rawRole) ?: continue
            realContributors.add(ContributorInfo(id, name, pic, canonical))
        }
        return DeezerTrackCredits(candIsrc, realContributors)
    }

    private fun queryDeezerCandidates(title: String, artist: String): List<JSONObject> {
        val cleanArtists = ArtistParser.parseArtists(artist)
        val queries = buildList {
            val primary = cleanArtists.firstOrNull()
            if (!primary.isNullOrBlank()) {
                add("""artist:"$primary" track:"${title.trim()}"""")
            }
            add("${title.trim()} ${primary ?: artist.trim()}".trim())
        }.distinct()

        val collected = mutableListOf<JSONObject>()
        val seenIds = HashSet<Long>()
        for (q in queries) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val body = httpGet("https://api.deezer.com/search?q=$encoded&limit=$MAX_DEEZER_CANDIDATES") ?: continue
            val arr = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull() ?: continue
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optLong("id", 0L)
                if (id > 0L && seenIds.add(id)) {
                    collected.add(obj)
                }
            }
            if (collected.size >= MAX_DEEZER_CANDIDATES) break
        }
        return collected
    }

    internal fun versionQualifiersCompatible(targetTitle: String, candidateTitle: String): Boolean {
        val targetLower = targetTitle.lowercase(Locale.ROOT)
        val candLower = candidateTitle.lowercase(Locale.ROOT)
        for (kw in VERSION_QUALIFIER_WORDS) {
            val pattern = Regex("""\b${Regex.escape(kw)}\b""")
            val inTarget = pattern.containsMatchIn(targetLower)
            val inCand = pattern.containsMatchIn(candLower)
            if (inTarget != inCand) return false
        }
        return true
    }

    internal fun mapCreditsFmPerformerRole(
        rawRole: String,
        creditType: String,
        attributes: JSONArray?,
    ): String? {
        val r = rawRole.trim().lowercase(Locale.ROOT)
        val ct = creditType.trim().lowercase(Locale.ROOT)
        if ("mastering" in r) return "Mastering Engineer"
        if ("mixing" in r || r == "mixer") return "Mixing Engineer"
        if ("recording" in r && "engineer" in r) return "Recording Engineer"
        if (r == "engineer" || r.endsWith(" engineer")) return "Recording Engineer"
        if ("producer" in r || ct == "producer") return "Producer"
        if ("arrang" in r) return "Arranger"
        if ("lyric" in r) return "Lyrics"
        if ("compos" in r) return "Composer"
        if ("songwrit" in r || "writer" in r) return "Songwriter"
        if (ct == "performer" || r.isNotBlank() || (attributes != null && attributes.length() > 0)) {
            return "Performers"
        }
        return null
    }

    internal fun canonicalizeRole(raw: String): String? {
        val r = raw.trim().lowercase(Locale.ROOT)
        if (r.isBlank() || r == "main" || r == "main artist" || r == "unknown") return null
        return when {
            r == "performers" || r == "performer" || r == "featuring" || r == "featured" ||
                "vocal" in r || "guitar" in r || "drum" in r || "bass" in r ||
                "keyboard" in r || "piano" in r || "synth" in r || "percussion" in r ||
                "violin" in r || "cello" in r || "horn" in r || "sax" in r -> "Performers"
            r == "composer" -> "Composer"
            r == "lyrics" || r == "lyricist" || r == "author" -> "Lyrics"
            r == "songwriter" || r == "writer" -> "Songwriter"
            "producer" in r -> "Producer"
            "arranger" in r -> "Arranger"
            "mastering" in r -> "Mastering Engineer"
            "mixing" in r || r == "mixer" -> "Mixing Engineer"
            "recording" in r || "engineer" in r -> "Recording Engineer"
            else -> null
        }
    }

    private fun mergeBundle(acc: Accumulator, bundle: ResolvedCreditsBundle) {
        if (acc.isrc == null && !bundle.isrc.isNullOrBlank()) {
            acc.isrc = bundle.isrc
        }
        val sourceLabel = bundle.sources.firstOrNull()
        bundle.contributors.forEach { person ->
            person.role.split("•", ",")
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .forEach { role ->
                    acc.add(
                        rawName = person.name,
                        role = role,
                        sourceLabel = sourceLabel,
                        pictureUrl = person.pictureUrl,
                        id = person.id,
                    )
                }
        }
        bundle.sources.forEach { acc.sourceLabels.add(it) }
    }

    private fun httpGet(urlString: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Gratia/1.0 (https://github.com/theonlyhussain/gratia)")
                connectTimeout = 5000
                readTimeout = 6000
            }
            val code = connection.responseCode
            if (code == 429) {
                val retryAfterSec = connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 60L
                creditsFmBackoffUntilElapsedMs = SystemClock.elapsedRealtime() +
                    (retryAfterSec * 1000L).coerceIn(10_000L, 5 * 60_000L)
                Log.w(TAG, "Rate-limited (429) calling $urlString; backing off ${retryAfterSec}s")
                return null
            }
            if (code !in 200..299) {
                return null
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.d(TAG, "Credits HTTP lookup failed for $urlString: ${e.message}")
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun normalizeIsrc(raw: String?): String? {
        val cleaned = raw?.trim()?.replace("-", "")?.replace(" ", "")?.uppercase(Locale.ROOT) ?: return null
        return cleaned.takeIf { Regex("""^[A-Z]{2}[A-Z0-9]{3}\d{7}$""").matches(it) }
    }

    private fun splitDisplayNames(raw: String): List<String> =
        raw.split(Regex("[,;/|]+|\\s*&\\s*"))
            .map { it.trim() }
            .filter { it.isNotBlank() && !ArtistParser.isUnknownArtistName(it) }

    private fun normalizeContributorName(raw: String): String =
        raw.trim().replace(Regex("""\s+"""), " ")

    private fun canonicalPersonKey(name: String): String =
        name.lowercase(Locale.ROOT).replace(Regex("""['’.\s-]+"""), " ").trim()

    private fun formatPreferredDisplayName(name: String): String {
        val letters = name.filter { it.isLetter() }
        if (letters.isEmpty() || letters != letters.uppercase(Locale.ROOT)) return name
        return name.split(' ').joinToString(" ") { word ->
            if (word.length <= 1) word else word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
        }
    }

    private fun trackCacheKey(song: SongEntity, isrc: String?): String {
        if (!isrc.isNullOrBlank()) return "isrc_$isrc"
        val raw = "${song.providerTrackId ?: song.id}|${song.title.lowercase(Locale.ROOT)}|${song.artist.lowercase(Locale.ROOT)}"
        return "track_${Integer.toHexString(raw.hashCode())}"
    }

    private fun cacheDir(context: Context): File = File(context.filesDir, "credits_cache").apply {
        if (!exists()) mkdirs()
    }

    private fun readCachedOnlineBundle(
        context: Context,
        trackKey: String,
        isrc: String?,
    ): ResolvedCreditsBundle? {
        val now = System.currentTimeMillis()
        val mem = memoryCache[trackKey] ?: isrc?.let { memoryCache["isrc_$it"] }
        if (mem != null && now - mem.fetchedAtMs < CREDITS_CACHE_TTL_MS) {
            return mem.bundle
        }
        val candidates = buildList {
            if (!isrc.isNullOrBlank()) add(File(cacheDir(context), "isrc_$isrc.json"))
            add(File(cacheDir(context), "$trackKey.json"))
        }
        for (file in candidates) {
            if (!file.isFile) continue
            val parsed = runCatching {
                val json = JSONObject(file.readText())
                val fetchedAt = json.optLong("fetchedAt", 0L)
                if (now - fetchedAt >= CREDITS_CACHE_TTL_MS) return@runCatching null
                val srcArr = json.optJSONArray("sources") ?: JSONArray()
                val sources = buildList {
                    for (i in 0 until srcArr.length()) {
                        srcArr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
                val itemsArr = json.optJSONArray("contributors") ?: JSONArray()
                val contributors = buildList {
                    for (i in 0 until itemsArr.length()) {
                        val obj = itemsArr.optJSONObject(i) ?: continue
                        val name = obj.optString("name", "")
                        val role = obj.optString("role", "")
                        if (name.isNotBlank() && role.isNotBlank()) {
                            add(
                                ContributorInfo(
                                    id = obj.optLong("id", 0L),
                                    name = name,
                                    pictureUrl = obj.optString("pictureUrl", "").takeIf { it.isNotBlank() },
                                    role = role,
                                )
                            )
                        }
                    }
                }
                ResolvedCreditsBundle(
                    contributors = contributors,
                    sources = sources,
                    isrc = normalizeIsrc(json.optString("isrc")),
                )
            }.getOrNull()
            if (parsed != null) {
                memoryCache[trackKey] = CachedCreditsEntry(now, parsed)
                return parsed
            }
        }
        return null
    }

    private fun writeCachedOnlineBundle(
        context: Context,
        trackKey: String,
        isrc: String?,
        bundle: ResolvedCreditsBundle,
    ) {
        val now = System.currentTimeMillis()
        memoryCache[trackKey] = CachedCreditsEntry(now, bundle)
        if (!isrc.isNullOrBlank()) {
            memoryCache["isrc_$isrc"] = CachedCreditsEntry(now, bundle)
        }
        runCatching {
            val payload = JSONObject().apply {
                put("fetchedAt", now)
                bundle.isrc?.let { put("isrc", it) }
                put("sources", JSONArray(bundle.sources))
                put(
                    "contributors",
                    JSONArray().apply {
                        bundle.contributors.forEach { c ->
                            put(
                                JSONObject().apply {
                                    put("id", c.id)
                                    put("name", c.name)
                                    put("role", c.role)
                                    c.pictureUrl?.let { put("pictureUrl", it) }
                                }
                            )
                        }
                    },
                )
            }.toString()
            File(cacheDir(context), "$trackKey.json").writeText(payload)
            if (!isrc.isNullOrBlank()) {
                File(cacheDir(context), "isrc_$isrc.json").writeText(payload)
            }
        }
    }
}
