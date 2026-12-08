package io.github.mangi.eta.agent.voice.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import io.github.mangi.eta.core.AndroidAgentLogger
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * 嵌入在 APK `assets/dafeiyu_pack/` 中的「大肥鱼」预合成离线语音包加载与解码器。
 * - `index.json` 记录每条预设文本、关键词与 24kHz 单声道 `.m4a` 文件名；
 * - 命中时通过 Android 原生 `MediaExtractor` + `MediaCodec` 同步解码为 16-bit PCM，不依赖联网或第三方原生库。
 */
internal object DaFeiYuOfflinePack {
    private const val TAG = "DaFeiYuOfflinePack"
    private const val PACK_DIR = "dafeiyu_pack"
    private const val INDEX_PATH = "$PACK_DIR/index.json"
    private const val DEFAULT_FALLBACK_ID = "sys_net_offline"

    internal data class Entry(
        val id: String,
        val file: String,
        val text: String,
        val normalizedText: String,
        val keywords: List<String>,
        val kind: String,
    )

    private data class Index(
        val entries: List<Entry>,
        val exactMap: Map<String, Entry>,
        val byId: Map<String, Entry>,
    )

    @Volatile
    private var cachedIndex: Index? = null

    private fun loadIndex(context: Context): Index? {
        cachedIndex?.let { return it }
        return synchronized(this) {
            cachedIndex?.let { return@synchronized it }
            val loaded = runCatching {
                val raw = context.assets.open(INDEX_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(raw)
                val array = root.optJSONArray("entries") ?: return@runCatching null
                val entries = ArrayList<Entry>(array.length())
                val exactMap = LinkedHashMap<String, Entry>(array.length())
                val byId = LinkedHashMap<String, Entry>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val file = obj.optString("file").trim()
                    val text = obj.optString("text").trim()
                    val kind = obj.optString("kind").ifBlank { "system" }
                    if (id.isEmpty() || file.isEmpty() || text.isEmpty()) continue
                    val kwArray = obj.optJSONArray("keywords")
                    val keywords = buildList {
                        if (kwArray != null) {
                            for (k in 0 until kwArray.length()) {
                                val kw = kwArray.optString(k).trim()
                                if (kw.isNotEmpty()) add(kw)
                            }
                        }
                    }
                    val norm = normalize(text)
                    val entry = Entry(id, file, text, norm, keywords, kind)
                    entries += entry
                    byId[id] = entry
                    if (norm.isNotEmpty()) exactMap.putIfAbsent(norm, entry)
                }
                if (entries.isEmpty()) null else Index(entries, exactMap, byId)
            }.onFailure { err ->
                AndroidAgentLogger.warn("$TAG: Offline pack index unavailable: ${err.message}")
            }.getOrNull()
            cachedIndex = loaded
            loaded
        }
    }

    fun hasPack(context: Context): Boolean = loadIndex(context) != null

    fun findExactOrClose(context: Context, text: String): Entry? {
        val index = loadIndex(context) ?: return null
        val norm = normalize(text)
        if (norm.isEmpty()) return null
        index.exactMap[norm]?.let { return it }
        if (norm.length in 2..28) {
            return index.entries.firstOrNull { entry ->
                entry.normalizedText.length >= 4 &&
                    (norm == entry.normalizedText ||
                        (entry.kind == "system" &&
                            (norm.contains(entry.normalizedText) || entry.normalizedText.contains(norm))))
            }
        }
        return null
    }

    fun findOfflineFallback(context: Context, text: String): Entry? {
        val index = loadIndex(context) ?: return null
        val lower = text.lowercase()
        val norm = normalize(text)

        var bestKeywordEntry: Entry? = null
        var bestKeywordScore = 0
        for (entry in index.entries) {
            if (entry.keywords.isEmpty()) continue
            var score = 0
            for (kw in entry.keywords) {
                val nkw = kw.lowercase()
                if (lower.contains(nkw) || (nkw.isNotEmpty() && norm.contains(normalize(nkw)))) {
                    score += nkw.length + 2
                }
            }
            if (score > bestKeywordScore) {
                bestKeywordScore = score
                bestKeywordEntry = entry
            }
        }
        if (bestKeywordEntry != null) return bestKeywordEntry

        if (norm.length >= 2) {
            val queryChars = norm.toSet()
            var bestSimEntry: Entry? = null
            var bestSim = 0.0
            for (entry in index.entries) {
                if (entry.kind != "system" || entry.normalizedText.isEmpty()) continue
                val overlap = queryChars.count { it in entry.normalizedText }
                val score = overlap.toDouble() / maxOf(queryChars.size, entry.normalizedText.length)
                if (score > bestSim) {
                    bestSim = score
                    bestSimEntry = entry
                }
            }
            if (bestSim >= 0.45 && bestSimEntry != null) return bestSimEntry
        }

        return index.byId[DEFAULT_FALLBACK_ID] ?: index.entries.firstOrNull()
    }

    /**
     * 解码指定预置音频为 16-bit PCM 流，按音频参数回调写入。
     */
    fun decodeToPcm(
        context: Context,
        entry: Entry,
        stopRequested: () -> Boolean,
        onFormat: (sampleRate: Int, channelCount: Int) -> Boolean,
        onPcm: (ByteArray) -> Boolean,
    ): Boolean {
        val assetPath = "$PACK_DIR/${entry.file}"
        val extractor = MediaExtractor()
        var tempFile: File? = null
        try {
            val bound = runCatching {
                context.assets.openFd(assetPath).use { afd ->
                    extractor.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                }
                true
            }.getOrElse { false }

            if (!bound) {
                val cache = File.createTempFile("dafeiyu_", ".m4a", context.cacheDir)
                tempFile = cache
                context.assets.open(assetPath).use { input ->
                    FileOutputStream(cache).use { output -> input.copyTo(output) }
                }
                extractor.setDataSource(cache.absolutePath)
            }

            val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { idx ->
                extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(audioTrackIndex)
            val format = extractor.getTrackFormat(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false

            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                24_000
            }
            var channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            val codec = MediaCodec.createDecoderByType(mime)
            var formatStarted = false
            var inputDone = false
            var outputDone = false
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                while (!outputDone && !stopRequested()) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)
                            val size = if (buf != null) extractor.readSampleData(buf, 0) else -1
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            if (!formatStarted) {
                                if (!onFormat(sampleRate, channelCount)) return false
                                formatStarted = true
                            }
                            if (info.size > 0 && !stopRequested()) {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null) {
                                    outBuf.position(info.offset)
                                    outBuf.limit(info.offset + info.size)
                                    val pcm = ByteArray(info.size)
                                    outBuf.get(pcm)
                                    if (!onPcm(pcm)) {
                                        codec.releaseOutputBuffer(outIdx, false)
                                        return false
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
                return formatStarted && !stopRequested()
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
        } catch (t: Throwable) {
            AndroidAgentLogger.warn("$TAG: Decode failed for ${entry.id}: ${t.message}")
            return false
        } finally {
            runCatching { extractor.release() }
            tempFile?.delete()
        }
    }

    /**
     * 在 Eta 本地播报流程中直接通过 AudioTrack 播放离线语音包。
     */
    fun playDirect(
        context: Context,
        entry: Entry,
        stopRequested: () -> Boolean,
        onFirstAudio: () -> Unit,
    ): Boolean {
        var track: AudioTrack? = null
        var notified = false
        var totalFrames = 0L
        var bytesPerFrame = 2
        var sampleRate = 24_000
        return try {
            val ok = decodeToPcm(
                context = context,
                entry = entry,
                stopRequested = stopRequested,
                onFormat = { sr, ch ->
                    sampleRate = sr
                    bytesPerFrame = maxOf(2, ch * 2)
                    val channelMask = if (ch <= 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                    val minBuf = AudioTrack.getMinBufferSize(sr, channelMask, AudioFormat.ENCODING_PCM_16BIT)
                    val built = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(sr)
                                .setChannelMask(channelMask)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build(),
                        )
                        .setBufferSizeInBytes(maxOf(sr * ch * 2 / 4, minBuf))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                    built.play()
                    track = built
                    true
                },
                onPcm = { bytes ->
                    val audio = track ?: return@decodeToPcm false
                    if (!notified && bytes.isNotEmpty()) {
                        notified = true
                        onFirstAudio()
                    }
                    var offset = 0
                    while (offset < bytes.size && !stopRequested()) {
                        val written = audio.write(bytes, offset, bytes.size - offset)
                        if (written < 0) return@decodeToPcm false
                        totalFrames += written / bytesPerFrame
                        offset += written
                    }
                    !stopRequested()
                },
            )
            val audio = track
            if (ok && audio != null && totalFrames > 0) {
                val deadline = System.currentTimeMillis() + (totalFrames * 1000L / maxOf(1, sampleRate)) + 500L
                while (!stopRequested() && System.currentTimeMillis() < deadline) {
                    val head = audio.playbackHeadPosition.toLong() and 0xffffffffL
                    if (head >= totalFrames) break
                    Thread.sleep(20)
                }
            }
            ok
        } finally {
            runCatching {
                track?.let {
                    it.stop()
                    it.release()
                }
            }
        }
    }

    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("""[\s\p{P}\p{S}]+"""), "")
}
