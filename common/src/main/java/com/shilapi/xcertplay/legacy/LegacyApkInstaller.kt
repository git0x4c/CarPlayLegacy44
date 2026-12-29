package com.shilapi.xcertplay.legacy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Stages an uploaded APK in a PackageInstaller-readable directory and launches the Android system
 * installer on both API 18-23 (`file://` URI) and API 24+ (`FileProvider` content URI).
 */
internal object LegacyApkInstaller {
    private const val UPDATE_DIR_NAME = "apk-updates"
    private const val APK_MIME = "application/vnd.android.package-archive"

    fun stagingDir(context: Context): File {
        val extCache = runCatching { context.externalCacheDir }.getOrNull()
        val base = if (extCache != null && (extCache.isDirectory || extCache.mkdirs()) && extCache.canWrite()) {
            File(extCache, UPDATE_DIR_NAME)
        } else {
            File(context.cacheDir, UPDATE_DIR_NAME)
        }
        if (!base.isDirectory) base.mkdirs()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            runCatching {
                base.setReadable(true, false)
                base.setExecutable(true, false)
            }
        }
        return base
    }

    fun prepareReadableApk(file: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            runCatching {
                file.parentFile?.setReadable(true, false)
                file.parentFile?.setExecutable(true, false)
                file.setReadable(true, false)
            }
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        prepareReadableApk(apkFile)
        val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        } else {
            Uri.fromFile(apkFile)
        }
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    /** Copies the currently installed APK to a target directory (e.g., U-disk backup) + SHA-256. */
    fun backupCurrentApk(context: Context, destinationFolder: File): BackupResult {
        val sourcePath = context.applicationInfo?.sourceDir
            ?: throw IOException("无法定位当前已安装 APK 路径")
        val sourceFile = File(sourcePath)
        if (!sourceFile.isFile || !sourceFile.canRead()) {
            throw IOException("当前 APK 文件不可读取：$sourcePath")
        }
        if (!destinationFolder.isDirectory && !destinationFolder.mkdirs()) {
            throw IOException("目标目录不可写：${destinationFolder.path}")
        }
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: "backup"
        val apkName = "CarPlayLegacy44-$version-backup.apk"
        val outApk = File(destinationFolder, apkName)
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(16 * 1024)
        FileInputStream(sourceFile).use { input ->
            FileOutputStream(outApk).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    total += read
                }
                output.flush()
                runCatching { output.fd.sync() }
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val shaFile = File(destinationFolder, "$apkName.sha256")
        runCatching {
            shaFile.writeText("$sha256  $apkName\n")
        }
        return BackupResult(apkFile = outApk, sha256File = shaFile, sizeBytes = total, sha256 = sha256)
    }

    data class BackupResult(
        val apkFile: File,
        val sha256File: File,
        val sizeBytes: Long,
        val sha256: String,
    )
}
