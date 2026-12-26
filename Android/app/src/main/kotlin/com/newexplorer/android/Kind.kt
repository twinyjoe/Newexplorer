package com.newexplorer.android

import android.webkit.MimeTypeMap
import com.newexplorer.core.ArchiveBackend
import com.newexplorer.core.GCode
import com.newexplorer.core.MeshFiles
import com.newexplorer.core.Names
import com.newexplorer.core.TextFile

/** What opens a file. */
enum class Kind {
    IMAGE, VIDEO, SOUND, PDF, ARCHIVE, MODEL, TOOLPATH, DRAWING, MARKDOWN, TEXT, OTHER;

    companion object {
        private val images = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
        private val videos = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "ts", "avi")
        private val sounds = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "amr", "mid")
        private val markdown = setOf("md", "markdown", "mdown", "mkd", "mkdn")

        fun of(name: String): Kind {
            val type = Names.extension(name)
            return when {
                type in images -> IMAGE
                type in videos -> VIDEO
                type in sounds -> SOUND
                type == "pdf" -> PDF
                ArchiveBackend.kind(name) != null -> ARCHIVE
                GCode.canOpen(name) -> TOOLPATH
                MeshFiles.canOpen(name) -> MODEL
                type == "dxf" -> DRAWING
                type in markdown -> MARKDOWN
                TextFile.looksLikeText(name) -> TEXT
                else -> OTHER
            }
        }

        fun mime(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(Names.extension(name)) ?: "application/octet-stream"
    }
}
