package com.newexplorer.android

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.newexplorer.core.Journal
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/** Lends a file to another app for reading. An address works only for the file it was made for, and only until this app ends. */
class FilesProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File? = uri.pathSegments.firstOrNull()?.let { lent[it] }?.takeIf { it.isFile }

    override fun getType(uri: Uri): String? = file(uri)?.let { Kind.mime(uri.lastPathSegment.orEmpty()) }

    override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?): Cursor? {
        val file = file(uri) ?: return null
        val shown = (columns ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(shown.toTypedArray(), 1).apply {
            addRow(shown.map { if (it == OpenableColumns.SIZE) file.length() else uri.lastPathSegment })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Only for reading")
        return ParcelFileDescriptor.open(file(uri) ?: throw FileNotFoundException(), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0

    companion object {
        private val lent = ConcurrentHashMap<String, File>()

        fun lend(file: File, name: String = file.name): Uri {
            val key = Journal.newId() + Journal.newId()
            lent[key] = file
            return Uri.Builder().scheme("content").authority("com.newexplorer.android.files").appendPath(key).appendPath(name).build()
        }
    }
}
