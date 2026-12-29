package com.shilapi.xcertplay.legacy

import android.content.Context
import android.os.SystemClock
import com.shilapi.xcertplay.PhoneSyncedClock
import com.shilapi.xcertplay.compat.CharsetsCompat
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Ultra-lightweight, zero-dependency local HTTP server for offline head units.
 *
 * Strictly scoped to offline maintenance workflows over the head unit's local Wi-Fi AP/LAN:
 * 1. Download redacted diagnostic report (`GET /report.txt`) — no U-disk needed.
 * 2. Upload an APK update (`POST /upload-apk`) with streaming SHA-256 verification and ZIP header
 *    validation, then notify the head unit UI to launch the system installer.
 * 3. Auto-sync phone browser wall clock & timezone (`POST /sync-time`) into [PhoneSyncedClock].
 *
 * Deliberately excludes remote config editing and car icon uploading.
 */
internal class OfflineLanCompanionServer(
    private val context: Context,
    private val bindAddress: InetAddress? = null,
    private val preferredPort: Int = DEFAULT_PORT,
    val pin: String = generatePin(),
    private val reportProvider: () -> String = { LegacyDiagnosticExport.buildReport(context) },
    private val apkOutputDir: File = LegacyApkInstaller.stagingDir(context),
    private val onClockSynced: (String) -> Unit = {},
    private val onApkUploaded: (UploadedApk) -> Unit = {},
    private val onIdleTimeout: () -> Unit = {},
) : Closeable {
    data class UploadedApk(
        val file: File,
        val sizeBytes: Long,
        val sha256: String,
        val checksumMatched: Boolean?,
    )

    private val running = AtomicBoolean(false)
    private val lastActivityElapsedMs = AtomicLong(0L)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var idleWatchThread: Thread? = null
    private var pool: ExecutorService? = null

    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    fun start(): Int {
        check(running.compareAndSet(false, true)) { "Server already running" }
        val sock = bindServerSocket()
        serverSocket = sock
        lastActivityElapsedMs.set(SystemClock.elapsedRealtime())
        pool = Executors.newFixedThreadPool(MAX_WORKERS) { task ->
            Thread(task, "carplay-lan-http").apply { isDaemon = true }
        }
        acceptThread = Thread(::acceptLoop, "carplay-lan-accept").apply {
            isDaemon = true
            start()
        }
        idleWatchThread = Thread(::idleLoop, "carplay-lan-idle").apply {
            isDaemon = true
            start()
        }
        return sock.localPort
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        idleWatchThread?.interrupt()
        pool?.shutdownNow()
        pool = null
    }

    private fun bindServerSocket(): ServerSocket {
        val primary = ServerSocket()
        primary.reuseAddress = true
        return try {
            if (bindAddress != null) {
                primary.bind(InetSocketAddress(bindAddress, preferredPort), 8)
            } else {
                primary.bind(InetSocketAddress(preferredPort), 8)
            }
            primary
        } catch (_: IOException) {
            runCatching { primary.close() }
            ServerSocket().apply {
                reuseAddress = true
                if (bindAddress != null) bind(InetSocketAddress(bindAddress, 0), 8)
                else bind(InetSocketAddress(0), 8)
            }
        }
    }

    private fun acceptLoop() {
        while (running.get()) {
            val sock = serverSocket ?: return
            try {
                val client = sock.accept()
                touchActivity()
                val exec = pool
                if (exec == null || exec.isShutdown) {
                    runCatching { client.close() }
                    return
                }
                exec.execute { handleClient(client) }
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                if (!running.get()) return
            }
        }
    }

    private fun idleLoop() {
        while (running.get()) {
            try {
                Thread.sleep(15_000L)
            } catch (_: InterruptedException) {
                return
            }
            if (!running.get()) return
            val idle = SystemClock.elapsedRealtime() - lastActivityElapsedMs.get()
            if (idle >= IDLE_TIMEOUT_MS) {
                close()
                runCatching { onIdleTimeout() }
                return
            }
        }
    }

    private fun touchActivity() {
        lastActivityElapsedMs.set(SystemClock.elapsedRealtime())
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream(), 16 * 1024)
            val output = client.getOutputStream()

            val requestLine = readLineCrlf(input, MAX_HEADER_LINE) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                sendText(output, 400, "Bad Request", "text/plain; charset=utf-8", "Bad Request")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]
            val qIdx = rawTarget.indexOf('?')
            val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
            val query = parseQuery(if (qIdx >= 0) rawTarget.substring(qIdx + 1) else "")

            val headers = LinkedHashMap<String, String>()
            var headerCount = 0
            while (headerCount < MAX_HEADERS) {
                val line = readLineCrlf(input, MAX_HEADER_LINE) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                        line.substring(colon + 1).trim()
                }
                headerCount++
            }
            val contentLength = headers["content-length"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val suppliedPin = query["pin"] ?: headers["x-pin"]

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    sendHtml(output, buildLandingHtml(suppliedPin.orEmpty()))
                }
                method == "GET" && path == "/health" -> {
                    sendText(output, 200, "OK", "text/plain; charset=utf-8", "ok")
                }
                !isAuthorized(suppliedPin) -> {
                    sendText(output, 403, "Forbidden", "text/plain; charset=utf-8", "口令不正确，请核对车机屏幕显示的 4 位口令。")
                }
                method == "GET" && path == "/report.txt" -> {
                    touchActivity()
                    val report = reportProvider()
                    val stamp = PhoneSyncedClock.formatLocal(context, "yyyyMMdd-HHmmss")
                    val filename = "CarPlayLegacy44-report-$stamp.txt"
                    val bytes = report.toByteArray(CharsetsCompat.UTF_8)
                    val extra = "Content-Disposition: attachment; filename=\"$filename\"\r\n"
                    sendBytes(output, 200, "OK", "text/plain; charset=utf-8", bytes, extra)
                }
                method == "POST" && path == "/sync-time" -> {
                    touchActivity()
                    val bodyText = readBoundedBody(input, contentLength, 4 * 1024)
                    val form = parseQuery(bodyText)
                    val utcMs = form["utcMs"]?.toLongOrNull() ?: query["utcMs"]?.toLongOrNull()
                    val tzMin = form["tzMin"]?.toIntOrNull() ?: query["tzMin"]?.toIntOrNull()
                    val ok = utcMs != null && PhoneSyncedClock.updateFromExternal(
                        context = context,
                        utcEpochMillis = utcMs,
                        tzOffsetMinutes = tzMin,
                        source = "lan-web",
                    )
                    if (ok) {
                        val formatted = PhoneSyncedClock.formatLocal(context, "yyyy-MM-dd HH:mm:ss")
                        runCatching { onClockSynced(formatted) }
                        sendText(output, 200, "OK", "text/plain; charset=utf-8", "已同步时间：$formatted")
                    } else {
                        sendText(output, 400, "Bad Request", "text/plain; charset=utf-8", "时间参数无效")
                    }
                }
                method == "POST" && path == "/upload-apk" -> {
                    touchActivity()
                    handleApkUpload(input, output, contentLength, query["sha256"], query["name"])
                }
                else -> {
                    sendText(output, 404, "Not Found", "text/plain; charset=utf-8", "Not Found")
                }
            }
        } catch (_: Throwable) {
            // Best-effort cleanup on dropped client connections.
        } finally {
            runCatching { client.close() }
        }
    }

    private fun handleApkUpload(
        input: InputStream,
        output: OutputStream,
        contentLength: Long,
        expectedSha256Raw: String?,
        rawFileName: String?,
    ) {
        if (contentLength <= 0L) {
            sendText(output, 400, "Bad Request", "text/plain; charset=utf-8", "上传内容为空或缺少 Content-Length。")
            return
        }
        if (contentLength > MAX_APK_BYTES) {
            sendText(output, 413, "Payload Too Large", "text/plain; charset=utf-8", "APK 文件超过 80 MB 上限。")
            return
        }
        val expectedSha = expectedSha256Raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (expectedSha != null && !SHA256_REGEX.matches(expectedSha)) {
            sendText(output, 400, "Bad Request", "text/plain; charset=utf-8", "SHA-256 校验值格式无效（应为 64 位十六进制）。")
            return
        }

        if (!apkOutputDir.isDirectory && !apkOutputDir.mkdirs()) {
            sendText(output, 500, "Internal Server Error", "text/plain; charset=utf-8", "车机暂存目录不可写。")
            return
        }
        val safeBase = rawFileName.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .takeIf { it.endsWith(".apk", ignoreCase = true) && it.length in 5..80 }
            ?: "CarPlayLegacy44-update.apk"
        val stamp = PhoneSyncedClock.formatLocal(context, "yyyyMMdd-HHmmss")
        val targetFile = File(apkOutputDir, "$stamp-$safeBase")

        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        var remaining = contentLength
        var totalRead = 0L
        val head = ByteArray(4)
        var headLen = 0
        try {
            FileOutputStream(targetFile).use { fos ->
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) throw IOException("连接提前断开，文件未上传完整")
                    if (headLen < 4) {
                        val copy = minOf(4 - headLen, n)
                        System.arraycopy(buf, 0, head, headLen, copy)
                        headLen += copy
                    }
                    fos.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    remaining -= n
                    totalRead += n
                    touchActivity()
                }
                fos.flush()
                runCatching { fos.fd.sync() }
            }
        } catch (error: Exception) {
            runCatching { targetFile.delete() }
            sendText(output, 400, "Bad Request", "text/plain; charset=utf-8", "上传中断：${error.message ?: error.javaClass.simpleName}")
            return
        }

        val isZipHeader = headLen == 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
        if (!isZipHeader) {
            runCatching { targetFile.delete() }
            sendText(output, 400, "Bad Request", "text/plain; charset=utf-8", "文件格式错误：不是有效的 APK 安装包。")
            return
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val matched = expectedSha?.let { it == actualSha }
        if (matched == false) {
            runCatching { targetFile.delete() }
            sendText(
                output,
                400,
                "Bad Request",
                "text/plain; charset=utf-8",
                "SHA-256 校验不通过，已删除损坏文件。\n实际：$actualSha",
            )
            return
        }

        LegacyApkInstaller.prepareReadableApk(targetFile)
        val uploaded = UploadedApk(
            file = targetFile,
            sizeBytes = totalRead,
            sha256 = actualSha,
            checksumMatched = matched,
        )
        runCatching { onApkUploaded(uploaded) }
        val msg = buildString {
            appendLine("上传成功！车机已弹出安装提示，请在车机屏幕上确认安装。")
            appendLine("文件：${targetFile.name} (${totalRead / 1024} KB)")
            append("SHA-256：$actualSha")
            if (matched == true) append("（校验通过）")
        }
        sendText(output, 200, "OK", "text/plain; charset=utf-8", msg)
    }

    private fun isAuthorized(suppliedPin: String?): Boolean =
        suppliedPin != null && suppliedPin.trim() == pin

    private fun buildLandingHtml(prefillPin: String): String {
        val safePin = prefillPin.filter { it.isDigit() }.take(8)
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "dev"
        val clockSummary = htmlEscape(PhoneSyncedClock.formatLocal(context, "yyyy-MM-dd HH:mm:ss"))
        return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>CarPlayLegacy44 手机离线助手</title>
<style>
body{font-family:-apple-system,sans-serif;background:#0b101a;color:#f1f5fc;margin:0;padding:18px;line-height:1.5}
.card{background:#141d2d;border:1px solid #26364f;border-radius:14px;padding:16px;margin-bottom:14px}
h1{font-size:20px;margin:0 0 4px}
h2{font-size:16px;margin:0 0 10px;color:#68a8ff}
p,label{font-size:14px;color:#9fb0c9;margin:6px 0}
input[type=text],input[type=file]{width:100%;box-sizing:border-box;padding:10px;border-radius:10px;border:1px solid #3d567a;background:#1b273b;color:#f1f5fc;font-size:15px;margin:6px 0 10px}
button{width:100%;padding:12px;border:0;border-radius:12px;background:#68a8ff;color:#09101c;font-size:15px;font-weight:600}
button.alt{background:#1b273b;color:#f1f5fc;border:1px solid #3d567a}
.status{font-size:13px;color:#4bd38b;white-space:pre-wrap;margin-top:8px}
.err{color:#f26d6d}
</style>
</head>
<body>
<div class="card">
  <h1>CarPlayLegacy44 v${htmlEscape(version)}</h1>
  <p>离线局域网助手 · 车机无需外网 · 免 U 盘取日志与升级</p>
  <p>车机当前时间：<span id="clk">$clockSummary</span></p>
  <label>4 位口令（见车机屏幕）</label>
  <input id="pin" type="text" inputmode="numeric" value="$safePin" placeholder="输入车机屏幕上的 4 位口令">
  <div id="syncMsg" class="status"></div>
</div>

<div class="card">
  <h2>1. 下载脱敏诊断报告</h2>
  <p>直接保存至手机，方便排查问题或提交 GitHub Issue（不含密码、SSID 与 MAC）。</p>
  <button onclick="dlReport()">下载诊断报告 (.txt)</button>
</div>

<div class="card">
  <h2>2. 推送新版 APK 到车机升级</h2>
  <p>选择手机已下载的 CarPlayLegacy44 .apk 文件上传，车机收到后自动校验并拉起安装。</p>
  <input id="apkFile" type="file" accept=".apk,application/vnd.android.package-archive">
  <label>可选：粘贴官方 .sha256 校验值（留空则跳过比对）</label>
  <input id="shaInput" type="text" placeholder="64 位 SHA-256（可选）">
  <button class="alt" id="upBtn" onclick="uploadApk()">上传 APK 并通知车机安装</button>
  <div id="upMsg" class="status"></div>
</div>

<script>
function getPin(){return (document.getElementById('pin').value||'').trim();}
function syncClock(){
  var p=getPin(); if(!p) return;
  var utc=Date.now(); var tz=-new Date().getTimezoneOffset();
  var xhr=new XMLHttpRequest();
  xhr.open('POST','/sync-time?pin='+encodeURIComponent(p),true);
  xhr.setRequestHeader('Content-Type','application/x-www-form-urlencoded');
  xhr.onload=function(){
    var el=document.getElementById('syncMsg');
    if(xhr.status===200){el.className='status';el.textContent='✓ '+xhr.responseText;document.getElementById('clk').textContent=xhr.responseText.replace('已同步时间：','');}
  };
  xhr.send('utcMs='+utc+'&tzMin='+tz);
}
function dlReport(){
  var p=getPin(); if(!p){alert('请先填写 4 位口令');return;}
  syncClock();
  window.location.href='/report.txt?pin='+encodeURIComponent(p);
}
function uploadApk(){
  var p=getPin(); if(!p){alert('请先填写 4 位口令');return;}
  var f=document.getElementById('apkFile').files[0];
  if(!f){alert('请先选择 .apk 文件');return;}
  var sha=(document.getElementById('shaInput').value||'').trim().split(/\s+/)[0];
  var msg=document.getElementById('upMsg');
  var btn=document.getElementById('upBtn');
  btn.disabled=true; msg.className='status'; msg.textContent='正在上传 '+f.name+' ...';
  var url='/upload-apk?pin='+encodeURIComponent(p)+'&name='+encodeURIComponent(f.name);
  if(sha) url+='&sha256='+encodeURIComponent(sha);
  var xhr=new XMLHttpRequest();
  xhr.open('POST',url,true);
  xhr.setRequestHeader('Content-Type','application/octet-stream');
  xhr.upload.onprogress=function(e){
    if(e.lengthComputable){msg.textContent='上传进度：'+Math.round(e.loaded*100/e.total)+'%';}
  };
  xhr.onload=function(){
    btn.disabled=false;
    msg.className=xhr.status===200?'status':'status err';
    msg.textContent=xhr.responseText||('HTTP '+xhr.status);
  };
  xhr.onerror=function(){
    btn.disabled=false; msg.className='status err'; msg.textContent='上传失败：请确认手机仍连着车机热点。';
  };
  xhr.send(f);
}
syncClock();
</script>
</body>
</html>
        """.trimIndent()
    }

    private fun htmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun sendHtml(out: OutputStream, html: String) {
        sendBytes(out, 200, "OK", "text/html; charset=utf-8", html.toByteArray(CharsetsCompat.UTF_8))
    }

    private fun sendText(out: OutputStream, code: Int, status: String, contentType: String, body: String) {
        sendBytes(out, code, status, contentType, body.toByteArray(CharsetsCompat.UTF_8))
    }

    private fun sendBytes(
        out: OutputStream,
        code: Int,
        status: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: String = "",
    ) {
        val header = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n" +
            extraHeaders +
            "\r\n"
        out.write(header.toByteArray(CharsetsCompat.UTF_8))
        out.write(body)
        out.flush()
    }

    private fun readLineCrlf(input: InputStream, maxLen: Int): String? {
        val out = ByteArrayOutputStream(128)
        while (out.size() < maxLen) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString("UTF-8")
    }

    private fun readBoundedBody(input: InputStream, contentLength: Long, maxBytes: Int): String {
        val len = minOf(contentLength, maxBytes.toLong()).toInt()
        if (len <= 0) return ""
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n <= 0) break
            off += n
        }
        return String(buf, 0, off, CharsetsCompat.UTF_8)
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodeUrl(if (eq >= 0) pair.substring(0, eq) else pair)
            val value = if (eq >= 0) decodeUrl(pair.substring(eq + 1)) else ""
            if (key.isNotEmpty()) map[key] = value
        }
        return map
    }

    private fun decodeUrl(raw: String): String = runCatching {
        URLDecoder.decode(raw, "UTF-8")
    }.getOrDefault(raw)

    companion object {
        const val DEFAULT_PORT = 18440
        private const val MAX_WORKERS = 4
        private const val MAX_HEADERS = 64
        private const val MAX_HEADER_LINE = 4096
        private const val SOCKET_TIMEOUT_MS = 30_000
        private const val IDLE_TIMEOUT_MS = 10 * 60_000L
        private const val MAX_APK_BYTES = 80L * 1024L * 1024L
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        fun generatePin(): String {
            val n = SecureRandom().nextInt(9000) + 1000
            return n.toString()
        }
    }
}
