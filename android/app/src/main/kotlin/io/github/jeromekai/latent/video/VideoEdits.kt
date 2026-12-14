package io.github.jeromekai.latent.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import io.github.jeromekai.latent.AppContainer
import io.github.jeromekai.latent.core.api.EditRequest
import io.github.jeromekai.latent.core.api.ImageInput
import io.github.jeromekai.latent.core.imaging.Geometry
import io.github.jeromekai.latent.core.imaging.PixelSize
import io.github.jeromekai.latent.core.queue.GenerationJob
import io.github.jeromekai.latent.core.store.JsonFiles
import io.github.jeromekai.latent.data.Images
import io.github.jeromekai.latent.data.PhoneGallery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jcodec.api.android.AndroidSequenceEncoder
import org.jcodec.common.io.NIOUtils
import org.jcodec.common.model.Rational
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDateTime
import kotlin.math.roundToInt

internal fun videoJob(container: AppContainer, source: File): GenerationJob {
    val settings = container.settings.value
    val model = container.selectedModel()
    val prompt = container.selectedPrompt()
    val state = container.session.state.value
    val magic = state.magic.takeIf { state.magicActive }
    val reference = magic?.referenceCapturePath ?: container.referenceFile(prompt)?.let(container.gallery::relative)
    return GenerationJob(
        id = source.nameWithoutExtension, createdAt = LocalDateTime.now().toString(),
        capturePath = container.gallery.relative(source),
        generatedPath = container.gallery.relative(File(source.parentFile, source.nameWithoutExtension + "-ai.mp4")),
        promptId = if (magic == null) prompt.id else "magic",
        promptTitle = magic?.title ?: prompt.title, promptBody = magic?.body ?: prompt.body,
        referencePaths = listOfNotNull(reference), magicHistoryId = magic?.id,
        model = model.model, api = model.api, size = settings.size, quality = settings.quality,
        outputFormat = settings.outputFormat.wire, outputCompression = settings.outputCompression, variant = "video",
    )
}

private fun MediaExtractor.selectVideoTrack(source: File) {
    setDataSource(source.path)
    val track = (0 until trackCount).firstOrNull {
        getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
    } ?: throw IOException("No video track in recording")
    selectTrack(track)
}

internal fun hasVideoSample(source: File): Boolean {
    val extractor = MediaExtractor()
    return try {
        extractor.selectVideoTrack(source)
        extractor.sampleTime >= 0
    } catch (e: IOException) {
        false
    } finally {
        extractor.release()
    }
}

private fun countFrames(source: File, timestamps: MutableList<Long>?): Int {
    val extractor = MediaExtractor()
    try {
        extractor.selectVideoTrack(source)
        var count = 0
        while (extractor.sampleTime >= 0) {
            timestamps?.add(extractor.sampleTime)
            count++
            if (!extractor.advance()) break
        }
        timestamps?.sort()
        return count
    } finally {
        extractor.release()
    }
}

internal suspend fun editVideo(container: AppContainer, job: GenerationJob, source: File, output: File) =
    withContext(Dispatchers.IO) {
        val cache = File(container.root, "video-edits/${job.id}")
        if (output.isFile) {
            cache.deleteRecursively()
            return@withContext
        }
        cache.mkdirs()
        // Android 9+ decodes by index. Only older phones need a timestamp per frame.
        val timestamps = if (Build.VERSION.SDK_INT < 28) mutableListOf<Long>() else null
        val frameCount = countFrames(source, timestamps)
        if (frameCount == 0) throw IOException("Video has no frames.")
        val endpoint = container.endpoint()
        val refs = job.referencePaths.mapNotNull(container.gallery::resolve).filter(File::isFile).map {
            ImageInput(it.readBytes(), it.name, PhoneGallery.mimeTypeOf(it))
        }
        val reader = MediaMetadataRetriever()
        val partial = File(cache, "editing.mp4")
        try {
            reader.setDataSource(source.path)
            val durationMs = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toInt().coerceAtLeast(1)
            // JCodec accumulates timestamps in an Int. Keep the denominator bounded
            // even when the frame count and millisecond duration are coprime.
            val milliFps = (frameCount * 1_000_000.0 / durationMs).roundToInt().coerceAtLeast(1)
            val rate = Rational.reduce(milliFps, 1000)
            NIOUtils.writableChannel(partial).use { channel ->
                val encoder = AndroidSequenceEncoder(channel, rate)
                for (index in 0 until frameCount) {
                    ensureActive()
                    val cached = File(cache, "frame-$index.jpg")
                    if (cached.isFile) {
                        val bitmap = BitmapFactory.decodeFile(cached.path)
                        if (bitmap != null) {
                            try { encoder.encodeImage(bitmap) } finally { bitmap.recycle() }
                            continue
                        }
                        // Rebuild only the damaged frame, retaining other paid edits.
                        if (!cached.delete()) throw IOException("Cannot replace cached frame $index")
                    }
                    val frame = if (Build.VERSION.SDK_INT >= 28) reader.getFrameAtIndex(index)
                        else reader.getFrameAtTime(checkNotNull(timestamps)[index], MediaMetadataRetriever.OPTION_CLOSEST)
                    if (frame == null) throw IOException("Cannot decode video frame $index")
                    val size = PixelSize(frame.width, frame.height)
                    val input = try { Images.jpeg(frame, 90) } finally { frame.recycle() }
                    val request = EditRequest(
                        source = ImageInput(input, "frame.jpg", "image/jpeg"), references = refs,
                        prompt = job.promptBody, model = job.model, api = job.api,
                        size = Geometry.outputSize(job.size, size), quality = job.quality,
                        outputFormat = job.outputFormat, outputCompression = job.outputCompression,
                        timeoutSeconds = container.settings.value.imageTimeoutSeconds,
                    )
                    val result = container.editor.edit(endpoint, request)
                    val image = BitmapFactory.decodeByteArray(result.bytes, 0, result.bytes.size)
                        ?: throw IOException("Cannot decode edit for frame $index")
                    try {
                        val scale = minOf(1.0, 640.0 / maxOf(size.width, size.height))
                        val w = ((size.width * scale / 2).roundToInt() * 2).coerceAtLeast(2)
                        val h = ((size.height * scale / 2).roundToInt() * 2).coerceAtLeast(2)
                        val scaled = Bitmap.createScaledBitmap(image, w, h, true)
                        try {
                            JsonFiles.writeBytesAtomic(cached, Images.jpeg(scaled, 90))
                            encoder.encodeImage(scaled)
                        } finally { if (scaled !== image) scaled.recycle() }
                    } finally { image.recycle() }
                }
                encoder.finish()
            }
            Files.move(partial.toPath(), output.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally {
            reader.release()
            partial.delete()
        }
        cache.deleteRecursively()
        Unit
    }
