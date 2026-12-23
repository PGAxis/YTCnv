package com.pg_axis.ytcnv.utils

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.File
import androidx.core.net.toUri

object FileSaver {

    private fun mimeTypeFor(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus" -> "audio/opus"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            else -> "application/octet-stream"
        }
    }

    fun saveAudio(context: Context, fileName: String, inputFilePath: String, fileUri: String?): Uri? {
        val mimeType = mimeTypeFor(fileName)
        return if (!fileUri.isNullOrBlank()) {
            saveToChosenFolder(context, fileName, inputFilePath, mimeType, fileUri)
        } else {
            saveToDownloads(context, fileName, inputFilePath, mimeType)
        }
    }

    fun saveVideo(context: Context, fileName: String, inputFilePath: String, fileUri: String?): Uri? {
        val mimeType = mimeTypeFor(fileName)
        return if (!fileUri.isNullOrBlank()) {
            saveToChosenFolder(context, fileName, inputFilePath, mimeType, fileUri)
        } else {
            saveToDownloads(context, fileName, inputFilePath, mimeType)
        }
    }

    fun createFileInChosenFolder(context: Context, fileName: String, folderUriString: String): Uri? {
        return try {
            val folderUri = folderUriString.toUri()
            val pickedDir = DocumentFile.fromTreeUri(context, folderUri) ?: return null
            val mimeType = mimeTypeFor(fileName)
            pickedDir.createFile(mimeType, fileName)?.uri
        } catch (_: Exception) {
            null
        }
    }

    private fun saveToChosenFolder(
        context: Context,
        fileName: String,
        inputFilePath: String,
        mimeType: String,
        folderUriString: String
    ): Uri {
        val folderUri = folderUriString.toUri()
        val pickedDir = DocumentFile.fromTreeUri(context, folderUri)
            ?: throw IllegalStateException("Could not access chosen folder")
        val newFile = pickedDir.createFile(mimeType, fileName)
            ?: throw IllegalStateException("Could not create file in chosen folder")
        return copyToNewFile(context, newFile.uri, inputFilePath)
    }

    private fun copyToNewFile(context: Context, uri: Uri, path: String): Uri {
        try {
            val output = context.contentResolver.openOutputStream(uri)
                ?: throw java.io.IOException("Could not open output file")
            output.use { out -> File(path).inputStream().use { it.copyTo(out) } }
            return uri
        } catch (e: Exception) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun saveToDownloads(context: Context, fileName: String, inputFilePath: String, mimeType: String): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create MediaStore entry")
            return copyToNewFile(context, uri, inputFilePath)
        } else {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val outFile = File(downloadsDir, fileName)
            File(inputFilePath).copyTo(outFile, overwrite = true)
            return Uri.fromFile(outFile)
        }
    }
}