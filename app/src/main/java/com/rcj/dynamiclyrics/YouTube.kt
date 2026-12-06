package com.rcj.dynamiclyrics

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory as Q
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class UnplayableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** YouTube 搜尋與串流解析（NewPipeExtractor）。 */
object YouTube {
    const val PREFIX = "yt:"
    private const val TTL_MS = 3L * 60 * 60 * 1000
    private val urlCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val videoIdRegex = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])""")

    fun videoId(url: String): String? = videoIdRegex.find(url)?.groupValues?.get(1)
    fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"
    fun thumb(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

    fun streamUrl(id: String): String {
        urlCache[id]?.let { (url, t) -> if (System.currentTimeMillis() - t < TTL_MS) return url }
        val info = try {
            StreamInfo.getInfo(ServiceList.YouTube, watchUrl(id))
        } catch (e: IOException) {
            throw e
        } catch (e: ExtractionException) {
            throw UnplayableException(e.message ?: "無法解析影片", e)
        }
        val progressive = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val original = progressive.filter { s -> s.audioTrackType == null || s.audioTrackType?.name == "ORIGINAL" }
        val url = original.ifEmpty { progressive }.maxByOrNull { maxOf(it.averageBitrate, it.bitrate) }?.content
            ?: info.videoStreams.firstOrNull { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }?.content
            ?: throw UnplayableException("找不到可播放的音訊")
        urlCache[id] = url to System.currentTimeMillis()
        return url
    }

    fun invalidate(id: String) { urlCache.remove(id) }

    /** 只抓標題（分享網址進來時用）。 */
    fun info(id: String): Result {
        val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl(id))
        return Result(id, info.name, info.uploaderName ?: "", info.duration, thumb(id))
    }

    enum class Kind(val label: String, val filter: String) {
        SONGS("歌曲", Q.MUSIC_SONGS),
        MUSIC_VIDEOS("MV", Q.MUSIC_VIDEOS),
        VIDEOS("影片", Q.VIDEOS),
    }

    data class Result(val id: String, val title: String, val artist: String, val durationSec: Long, val thumb: String?)

    class SearchPage(val results: List<Result>, val next: Page?, val query: SearchQueryHandler)

    fun search(text: String, kind: Kind): SearchPage {
        val q = ServiceList.YouTube.searchQHFactory.fromQuery(text, listOf(kind.filter), "")
        val info = SearchInfo.getInfo(ServiceList.YouTube, q)
        return SearchPage(info.relatedItems.mapNotNull(::toResult), if (info.hasNextPage()) info.nextPage else null, q)
    }

    fun searchMore(prev: SearchPage): SearchPage {
        val page = prev.next ?: return SearchPage(emptyList(), null, prev.query)
        val more = SearchInfo.getMoreItems(ServiceList.YouTube, prev.query, page)
        return SearchPage(more.items.mapNotNull(::toResult), if (more.hasNextPage()) more.nextPage else null, prev.query)
    }

    private fun bestThumb(images: List<Image>): String? = images.maxByOrNull { it.height }?.url

    private fun toResult(item: InfoItem): Result? = (item as? StreamInfoItem)?.let { si ->
        videoId(si.url)?.let { id -> Result(id, si.name, si.uploaderName ?: "", si.duration, bestThumb(si.thumbnails) ?: thumb(id)) }
    }

    fun mediaItem(r: Result): MediaItem {
        val uri = Uri.parse("yt://video/${r.id}")
        return MediaItem.Builder()
            .setMediaId(PREFIX + r.id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(r.title)
                    .setArtist(r.artist.removeSuffix(" - Topic"))
                    .setArtworkUri(Uri.parse(r.thumb ?: thumb(r.id)))
                    .setIsPlayable(true).setIsBrowsable(false)
                    .build()
            )
            .build()
    }
}
