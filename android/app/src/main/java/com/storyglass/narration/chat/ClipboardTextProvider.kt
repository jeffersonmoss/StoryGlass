package com.storyglass.narration.chat

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/** Streams large plain-text clipboard payloads without crossing Android's Binder size limit. */
class ClipboardTextProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = if (payloadFile(uri)?.isFile == true) "text/plain" else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only clipboard payload")
        val file = payloadFile(uri)?.takeIf(File::isFile)
            ?: throw FileNotFoundException("Clipboard payload unavailable")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = payloadFile(uri)?.takeIf(File::isFile) ?: return null
        val columns = projection?.map { it }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { column ->
                when (column) {
                    OpenableColumns.DISPLAY_NAME -> "StoryGlass text.txt"
                    OpenableColumns.SIZE -> file.length()
                    else -> null
                }
            })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun payloadFile(uri: Uri): File? {
        val localContext = context ?: return null
        val parts = uri.pathSegments
        if (uri.authority != AUTHORITY || parts.size != 2 || parts[0] != PAYLOAD_PATH) return null
        val token = parts[1].takeIf(TOKEN::matches) ?: return null
        return File(payloadDirectory(localContext), "$token.txt")
    }

    companion object {
        const val AUTHORITY = com.storyglass.narration.BuildConfig.APPLICATION_ID + ".clipboard"
        private const val PAYLOAD_PATH = "payload"
        private val TOKEN = Regex("[0-9a-f]{32}")

        fun uri(token: String): Uri {
            require(TOKEN.matches(token))
            return Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath(PAYLOAD_PATH).appendPath(token).build()
        }

        fun writePayload(context: Context, token: String, bytes: ByteArray): File {
            require(TOKEN.matches(token))
            val directory = payloadDirectory(context)
            require(directory.isDirectory || directory.mkdirs()) { "Clipboard storage unavailable" }
            val file = File(directory, "$token.txt")
            FileOutputStream(file).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            return file
        }

        fun deletePayloadsExcept(context: Context, keep: File?) {
            payloadDirectory(context).listFiles()?.forEach { candidate ->
                if (candidate != keep) candidate.delete()
            }
        }

        private fun payloadDirectory(context: Context): File = File(context.noBackupFilesDir, "clipboard")
    }
}
