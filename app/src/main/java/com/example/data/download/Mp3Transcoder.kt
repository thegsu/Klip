package com.example.data.download

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/**
 * Pure-Java LAME wiring without intermediate WAV files or blocking CLI runs.
 */
internal class WiredLame(
    sampleRate: Int,
    channels: Int,
    bitrateKbps: Int
) {
    val lame = Lame()
    val gfp: LameGlobalFlags
    private val id3 = ID3Tag()
    private val outBuf = ByteArray(24 * 1024 + 7200)

    init {
        val ga = GainAnalysis()
        val bs = BitStream()
        val presets = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val mpg = MPGLib()
        val rv = Reservoir()
        val tak = Takehiro()

        lame.setModules(ga, bs, presets, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        presets.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)

        gfp = lame.lame_init() ?: throw IOException("Failed to initialize MP3 encoder")
        gfp.num_channels = channels.coerceIn(1, 2)
        gfp.in_samplerate = sampleRate
        gfp.out_samplerate = if (sampleRate >= 48_000) 48_000 else 44_100
        gfp.VBR = VbrMode.vbr_off
        gfp.brate = bitrateKbps
        // quality = 9 is the fastest LAME CBR mode — much quicker on low-end CPUs.
        gfp.quality = 9
        gfp.mode = if (gfp.num_channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
        gfp.bWriteVbrTag = false
        // Write ID3v2.3 tags + APIC cover art externally after encoding so jump3r's
        // fixed BitStream buffer never overflows and silently drops the MP3 stream.
        gfp.write_id3tag_automatic = false

        if (lame.lame_init_params(gfp) < 0) {
            throw IOException("Invalid MP3 encoder parameters")
        }
        lame.lame_init_bitstream(gfp)
    }

    fun encodeInt(left: IntArray, right: IntArray, samples: Int, out: BufferedOutputStream) {
        if (samples <= 0) return
        val needed = (1.25 * samples + 7200).toInt()
        val buf = if (needed <= outBuf.size) outBuf else ByteArray(needed)
        val written = lame.lame_encode_buffer_int(gfp, left, right, samples, buf, 0, buf.size)
        if (written < 0) {
            throw IOException("MP3 encode error ($written)")
        }
        if (written > 0) out.write(buf, 0, written)
    }

    fun finish(out: BufferedOutputStream) {
        val flushed = lame.lame_encode_flush(gfp, outBuf, 0, outBuf.size)
        if (flushed < 0) {
            throw IOException("MP3 flush error ($flushed)")
        }
        if (flushed > 0) out.write(outBuf, 0, flushed)
        out.flush()
        lame.lame_close(gfp)
    }
}

object Mp3Transcoder {

    /**
     * Streams decoded PCM from Android MediaExtractor/MediaCodec directly into LAME
     * with live progress (0..100) and fast quality=9 CBR. ID3v2.3 tags + APIC cover art
     * are prepended cleanly afterward so every saved MP3 is guaranteed playable.
     */
    suspend fun transcodeToMp3(
        inputFile: File,
        outputMp3: File,
        bitrateKbps: Int,
        onProgress: (Int) -> Unit
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var encoder: WiredLame? = null
        var lastPct = -1

        try {
            extractor.setDataSource(inputFile.absolutePath)
            val audioTrackIndex = findAudioTrack(extractor)
            if (audioTrackIndex < 0) throw IOException("No audio track found")
            extractor.selectTrack(audioTrackIndex)

            val trackFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Unknown audio MIME type")
            val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else {
                1L
            }

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(trackFormat, null, null, 0)
                start()
            }

            var sampleRate = trackFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var channels = trackFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            BufferedOutputStream(FileOutputStream(outputMp3), 64 * 1024).use { out ->
                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var emptyPolls = 0

                var leftBuf = IntArray(4096)
                var rightBuf = IntArray(4096)

                while (!sawOutputEos) {
                    currentCoroutineContext().ensureActive()

                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(2_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val size = extractor.readSampleData(inBuf, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    sawInputEos = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 2_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            emptyPolls = 0
                            val fmt = codec.outputFormat
                            sampleRate = fmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                            channels = fmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                            pcmEncoding = fmt.getIntegerOrDefault(
                                MediaFormat.KEY_PCM_ENCODING,
                                AudioFormat.ENCODING_PCM_16BIT
                            )
                        }

                        outIdx >= 0 -> {
                            emptyPolls = 0
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                if (encoder == null) {
                                    encoder = WiredLame(
                                        sampleRate = sampleRate,
                                        channels = channels.coerceIn(1, 2),
                                        bitrateKbps = bitrateKbps
                                    )
                                }
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val ch = channels.coerceAtLeast(1)
                                val frames = extractPcmFrames(
                                    buffer = outBuf,
                                    channels = ch,
                                    pcmEncoding = pcmEncoding,
                                    leftOut = { needed ->
                                        if (leftBuf.size < needed) leftBuf = IntArray(needed)
                                        leftBuf
                                    },
                                    rightOut = { needed ->
                                        if (rightBuf.size < needed) rightBuf = IntArray(needed)
                                        rightBuf
                                    }
                                )
                                if (frames > 0) {
                                    encoder?.encodeInt(
                                        leftBuf,
                                        if (ch == 1) leftBuf else rightBuf,
                                        frames,
                                        out
                                    )
                                }
                            }

                            if (info.presentationTimeUs > 0L && durationUs > 1L) {
                                val pct = ((info.presentationTimeUs * 100L) / durationUs)
                                    .toInt()
                                    .coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }

                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }

                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (sawInputEos) {
                                emptyPolls++
                                if (emptyPolls > 200) {
                                    sawOutputEos = true
                                }
                            }
                        }
                    }
                }

                val enc = encoder ?: throw IOException("Audio decoder produced no frames")
                enc.finish(out)
                if (outputMp3.length() <= 0L) {
                    throw IOException("Encoded MP3 output was empty")
                }
                onProgress(100)
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun extractPcmFrames(
        buffer: ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
        leftOut: (Int) -> IntArray,
        rightOut: (Int) -> IntArray
    ): Int {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        return if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val floatCount = buffer.remaining() / 4
            val frames = floatCount / channels
            if (frames <= 0) return 0
            val left = leftOut(frames)
            val right = rightOut(frames)
            for (i in 0 until frames) {
                val l = (buffer.float.coerceIn(-1f, 1f) * 32767f).toInt() shl 16
                left[i] = l
                if (channels >= 2) {
                    val r = (buffer.float.coerceIn(-1f, 1f) * 32767f).toInt() shl 16
                    right[i] = r
                    for (skip in 2 until channels) buffer.float
                }
            }
            frames
        } else {
            val shortCount = buffer.remaining() / 2
            val frames = shortCount / channels
            if (frames <= 0) return 0
            val left = leftOut(frames)
            val right = rightOut(frames)
            for (i in 0 until frames) {
                left[i] = buffer.short.toInt() shl 16
                if (channels >= 2) {
                    right[i] = buffer.short.toInt() shl 16
                    for (skip in 2 until channels) buffer.short
                }
            }
            frames
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, fallback: Int): Int {
        return if (containsKey(key)) getInteger(key) else fallback
    }
}
