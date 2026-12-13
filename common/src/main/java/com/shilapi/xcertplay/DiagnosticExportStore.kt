package com.shilapi.xcertplay

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/** Saves an app-owned report without depending on an OEM's document-picker activity. */
internal object DiagnosticExportStore {
    internal const val DEFAULT_FOLDER_NAME = "DiPlay-diagnostics"

    fun saveSelected(
        context: Context,
        target: DiagnosticStorageTargets.Target,
        fileName: String,
        report: String,
        folderName: String = DEFAULT_FOLDER_NAME,
    ): Uri {
        val current = DiagnosticStorageTargets.discover(context).firstOrNull {
            it.directory == target.directory && it.identity == target.identity
        } ?: throw IOException("Selected storage is no longer mounted")
        if (current.readOnly) throw IOException("Selected storage is read-only")
        return Uri.fromFile(writeSelectedDirectory(current.directory, fileName, report, folderName))
    }

    /** Never recreate a vanished volume root or overwrite an existing report. */
    internal fun writeSelectedDirectory(
        root: File,
        fileName: String,
        report: String,
        folderName: String = DEFAULT_FOLDER_NAME,
        syncFd: (FileDescriptor) -> Unit = { it.sync() },
    ): File {
        requireSafeName(fileName)
        requireSafeName(folderName)
        if (!root.isDirectory) throw IOException("Selected storage is unavailable")
        val folder = File(root, folderName)
        val createdFolder = !folder.isDirectory
        if (createdFolder && !folder.mkdir()) throw IOException("Selected storage is not writable")
        try {
            if (folder.canonicalFile.parentFile != root.canonicalFile) {
                throw IOException("Invalid diagnostic directory")
            }
            return writeNewVerifiedFile(folder, fileName, report, syncFd)
        } catch (error: Exception) {
            if (createdFolder) runCatching { folder.delete() }
            throw error
        }
    }

    /** Writes a new UTF-8 file with best-effort fsync and streaming 8 KiB verification. */
    internal fun writeNewVerifiedFile(
        folder: File,
        fileName: String,
        report: String,
        syncFd: (FileDescriptor) -> Unit = { it.sync() },
    ): File {
        requireSafeName(fileName)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Report directory is not writable")
        val file = File(folder, fileName)
        if (file.exists()) throw IOException("Report already exists; no file was overwritten")
        val bytes = report.toByteArray(Charsets.UTF_8)
        var opened = false
        try {
            FileOutputStream(file).use { out ->
                opened = true
                out.write(bytes)
                out.flush()
                runCatching { syncFd(out.fd) }
            }
            if (!verifyFileBytes(file, bytes)) throw IOException("Report verification failed")
        } catch (error: Exception) {
            if (opened) runCatching { file.delete() }
            throw error
        }
        return file
    }

    private fun requireSafeName(name: String) {
        require(name.isNotBlank() && name != "." && name != ".." && File(name).name == name)
    }

    private fun verifyFileBytes(file: File, expected: ByteArray): Boolean {
        if (!file.isFile || file.length() != expected.size.toLong()) return false
        val buffer = ByteArray(8 * 1024)
        var offset = 0
        FileInputStream(file).use { input ->
            while (offset < expected.size) {
                val read = input.read(buffer, 0, minOf(buffer.size, expected.size - offset))
                if (read <= 0) return false
                for (i in 0 until read) {
                    if (buffer[i] != expected[offset + i]) return false
                }
                offset += read
            }
            if (input.read() != -1) return false
        }
        return offset == expected.size
    }

    /** API18: save directly to the shared user-storage root without DocumentsUI. */
    fun saveLegacy(context: Context, fileName: String, report: String): Uri {
        require(File(fileName).name == fileName)
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            throw IOException("User storage is not mounted or writable")
        }
        return Uri.fromFile(writeLegacyFile(Environment.getExternalStorageDirectory(), fileName, report))
    }

    private fun writeLegacyFile(directory: File, fileName: String, report: String): File {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Report directory unavailable")
        val file = File(directory, fileName)
        try { file.outputStream().bufferedWriter(Charsets.UTF_8).use { it.write(report) } }
        catch (error: Exception) { file.delete(); throw error }
        return file
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun saveToDownloads(resolver: ContentResolver, fileName: String, report: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DiPlay")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Downloads could not create the report")
        try {
            write(resolver, uri, report)
            val published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }, null, null)
            if (published != 1) throw IOException("Downloads could not publish the report")
            return uri
        } catch (error: Exception) {
            // Only remove the entry created by this call; never leave a partial report behind.
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    fun write(resolver: ContentResolver, uri: Uri, report: String) {
        val stream = resolver.openOutputStream(uri, "wt")
            ?: throw IOException("Report destination is unavailable")
        stream.bufferedWriter(Charsets.UTF_8).use { it.write(report) }
    }
}
