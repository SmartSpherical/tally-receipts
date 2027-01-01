package app.tally.receipts.data

import android.content.Context
import android.net.Uri
import app.tally.receipts.core.OcrLine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** On-device text recognition: receipts are never uploaded. */
object Ocr {
    suspend fun read(context: Context, photo: Uri): List<OcrLine> {
        val image = withContext(Dispatchers.IO) {
            try { InputImage.fromFilePath(context, photo) } catch (e: IOException) { throw UserError("Couldn't open that picture.") } catch (e: SecurityException) { throw UserError("Couldn't open that picture. Choose it from the photo button instead.") }
        }
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            suspendCancellableCoroutine { k ->
                client.process(image)
                    .addOnSuccessListener { t -> k.resume(t.textBlocks.flatMap { it.lines }.mapNotNull { l -> l.boundingBox?.let { OcrLine(l.text, it.left, it.top, it.right, it.bottom) } }) }
                    .addOnFailureListener { k.resumeWithException(UserError("Couldn't read that picture. Try again in better light.")) }
            }
        } finally { client.close() }
    }
}
