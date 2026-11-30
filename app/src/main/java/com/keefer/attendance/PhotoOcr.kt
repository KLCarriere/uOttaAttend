package com.keefer.attendance

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Reads the text in a picture on the phone itself (Google ML Kit, works offline; the picture never leaves the phone). */
object PhotoOcr {
    suspend fun read(ctx: Context, uri: Uri): List<OcrLine> = withContext(Dispatchers.Default) {
        val image = InputImage.fromFilePath(ctx, uri)          // also applies the photo's rotation
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val result = suspendCancellableCoroutine<Text> { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resumeWithException(it) }
            }
            result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                line.boundingBox?.let { OcrLine(line.text, it.left, it.top, it.right, it.bottom) }
            }
        } finally {
            recognizer.close()
        }
    }
}
