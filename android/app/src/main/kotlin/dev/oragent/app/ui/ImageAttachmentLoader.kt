package dev.oragent.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.IntentCompat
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
        val bitmap = if (targetWidth != decoded.width || targetHeight != decoded.height) {
            val scaled = Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true)
            if (scaled !== decoded) decoded.recycle()
            scaled
        } else {
            decoded
        }

        val bytes = ByteArrayOutputStream()
        val compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bytes)
        bitmap.recycle()
        if (!compressed) return null

        val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        ImageAttachment(mimeType = "image/jpeg", dataBase64 = encoded)
    }.getOrNull()
}

fun decodeImageBitmap(attachment: ImageAttachment): ImageBitmap? {
    return runCatching {
        val bytes = Base64.decode(attachment.dataBase64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}
