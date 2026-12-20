package dev.oragent.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.or_core.ImageAttachment
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

const val MAX_ATTACHED_IMAGES = 4
internal const val MAX_IMAGE_EDGE_PX = 1536
private const val JPEG_QUALITY = 84

internal fun computeSampleSize(width: Int, height: Int, maxEdge: Int): Int {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
    if (maxOf(width, height) <= maxEdge) return 1
    var sample = 1
    while (sample <= Int.MAX_VALUE / 2) {
        val next = sample * 2
        if (maxOf(width / next, height / next) >= maxEdge) {
            sample = next
        } else {
            break
        }
    }
    return sample
}

internal fun computeScaledDimensions(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return width to height
    val longest = maxOf(width, height)
    if (longest <= maxEdge) return width to height
    val scale = maxEdge.toDouble() / longest.toDouble()
    val outWidth = (width * scale).roundToInt().coerceAtLeast(1)
    val outHeight = (height * scale).roundToInt().coerceAtLeast(1)
    return outWidth to outHeight
}

fun extractSharedImageUris(intent: Intent?): List<Uri> {
    if (intent == null) return emptyList()
    val action = intent.action
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return emptyList()

    val uris = LinkedHashSet<Uri>()
    val hasExtraStream = intent.hasExtra(Intent.EXTRA_STREAM)

    if (action == Intent.ACTION_SEND) {
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?.let { uris.add(it) }
    } else {
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            .orEmpty()
            .forEach { uris.add(it) }
    }

    // Samsung / Android 14+ screenshot share sheets frequently pass image URIs through ClipData
    // in addition to EXTRA_STREAM.
    val clipData = intent.clipData
    if (clipData != null) {
        for (index in 0 until clipData.itemCount) {
            clipData.getItemAt(index).uri?.let { uris.add(it) }
        }
    }

    val type = intent.type
    val typeAllowed = type?.startsWith("image/") == true ||
        type == "*/*" ||
        hasExtraStream
    if (!typeAllowed) return emptyList()

    return uris.take(MAX_ATTACHED_IMAGES)
}

fun loadImageAttachment(context: Context, uri: Uri): ImageAttachment? {
    return runCatching {
        val resolver = context.contentResolver

        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder applies EXIF rotation, reads HEIC/HEIF, and consumes one-shot
            // ContentResolver streams exactly once.
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (targetW, targetH) = computeScaledDimensions(
                    info.size.width,
                    info.size.height,
                    MAX_IMAGE_EDGE_PX,
                )
                if (targetW != info.size.width || targetH != info.size.height) {
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        } else {
            decodeBitmapLegacy(context, uri) ?: return null
        }

        val bytes = ByteArrayOutputStream()
        val compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bytes)
        bitmap.recycle()
        if (!compressed) return null

        val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        ImageAttachment(mimeType = "image/jpeg", dataBase64 = encoded)
    }.getOrNull()
}

private fun decodeBitmapLegacy(context: Context, uri: Uri): Bitmap? {
    val resolver = context.contentResolver

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    } ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val decodeOptions = BitmapFactory.Options().apply {
        inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_IMAGE_EDGE_PX)
    }
    val decoded = resolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, decodeOptions)
    } ?: return null

    val (targetWidth, targetHeight) =
        computeScaledDimensions(decoded.width, decoded.height, MAX_IMAGE_EDGE_PX)
    if (targetWidth == decoded.width && targetHeight == decoded.height) return decoded
    val scaled = Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true)
    if (scaled !== decoded) decoded.recycle()
    return scaled
}

fun decodeImageBitmap(attachment: ImageAttachment, maxEdgePx: Int = 384): ImageBitmap? {
    return runCatching {
        val bytes = Base64.decode(attachment.dataBase64, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)?.asImageBitmap()
    }.getOrNull()
}

@Composable
fun rememberDecodedThumbnail(attachment: ImageAttachment, maxEdgePx: Int = 384): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = attachment.dataBase64,
        key2 = maxEdgePx,
    ) {
        value = withContext(Dispatchers.Default) {
            decodeImageBitmap(attachment, maxEdgePx)
        }
    }
    return bitmap
}
