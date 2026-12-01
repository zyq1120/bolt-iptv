package io.opentv.live.data

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * 极简局域网收单服务。
 *
 * 电视上展示二维码，手机扫码后打开本服务提供的网页，在手机上粘贴一批订阅地址、
 * 或选择多个 m3u / txt 文件提交，电视端即时收到并保存，省去在遥控器上敲长串 URL。
 */
class SourceWebServer(
    /** 一批订阅地址：(名称, 地址, 节目单地址)，名称可为空，由调用方自动编号 */
    private val onAddUrls: (List<Triple<String, String, String>>) -> Unit,
    /** 一批本地播放列表：(名称, 内容)，返回实际保存成功的数量 */
    private val onAddFiles: (List<Pair<String, String>>) -> Int
) {

    private var serverSocket: ServerSocket? = null

    var port: Int = 0
        private set

    /** 二维码优先使用排序后的第一个地址，其余候选地址展示给用户手动尝试 */
    val addresses: List<String>
        get() = lanIps().ifEmpty { listOf("127.0.0.1") }.map { "http://$it:$port" }

    val address: String get() = addresses.first()

    fun start(): Boolean {
        if (serverSocket != null) return true
        return try {
            val ss = ServerSocket(0)
            serverSocket = ss
            port = ss.localPort
            thread(isDaemon = true, name = "SourceWebServer") {
                while (true) {
                    val socket = try {
                        ss.accept()
                    } catch (e: Exception) {
                        break
                    }
                    thread(isDaemon = true) {
                        try {
                            handle(socket)
                        } catch (e: Exception) {
                            Log.w(TAG, "处理请求失败", e)
                        } finally {
                            runCatching { socket.close() }
                        }
                    }
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "启动失败", e)
            stop()
            false
        }
    }

    fun stop() {
        val ss = serverSocket ?: return
        serverSocket = null
        runCatching { ss.close() }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 8000
        val input = BufferedInputStream(socket.getInputStream())
        val requestLine = readLine(input) ?: return

        var contentLength = 0
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (line.lowercase().startsWith("content-length:")) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }

        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase()
        val path = parts[1].substringBefore('?')

        when {
            method == "GET" && (path == "/" || path == "/index.html") -> respond(socket, PAGE)
            method == "POST" && path == "/add" -> {
                if (contentLength > MAX_BODY) {
                    respond(socket, resultPage(false, "提交的内容太大（所选文件合计需不超过 20 MB），请分批添加"))
                    return
                }
                val form = parseFormStreaming(input, contentLength)
                respond(socket, handleAdd(form))
            }
            else -> respond(socket, "<h3>404</h3>", status = "404 Not Found")
        }
    }

    /** 处理一次提交：订阅地址与上传文件可同时提交，返回结果页 HTML */
    private fun handleAdd(form: Map<String, List<String>>): String {
        val epg = form.single("epg").trim()

        // 订阅地址：每行一个，可写成 名称|地址
        val parsed = parseUrlLines(form.single("urls"), epg)

        // 上传的文件：fname 与 fcontent 按序一一对应
        val files = form["fname"].orEmpty().zip(form["fcontent"].orEmpty())
            .filter { (_, content) -> content.isNotBlank() }
            .map { (name, content) -> name.trim() to content }

        if (parsed.entries.isEmpty() && files.isEmpty()) {
            val hint = if (form.single("urls").isBlank()) {
                "请填写订阅地址，或选择 m3u / txt 文件"
            } else {
                "没有识别到有效的订阅地址，请检查每行的格式"
            }
            return resultPage(false, esc(hint) + detailsHtml(parsed))
        }

        val fileSaved = if (files.isEmpty()) 0 else onAddFiles(files)
        if (parsed.entries.isNotEmpty()) onAddUrls(parsed.entries)

        val lines = ArrayList<String>()
        if (parsed.entries.isNotEmpty()) lines += "已添加 ${parsed.entries.size} 个订阅地址"
        if (files.isNotEmpty()) lines += "已保存 $fileSaved / ${files.size} 个本地文件"
        val ok = parsed.entries.isNotEmpty() || fileSaved > 0
        val message = lines.joinToString("<br>") + detailsHtml(parsed) + "<br><br>回到电视上刷新一下就能看了"
        return resultPage(ok, message)
    }

    private class ParsedUrls(
        val entries: List<Triple<String, String, String>>,
        val bad: List<String>,
        val overflow: Boolean
    )

    /**
     * 解析多行订阅地址。每行格式为 `名称|地址` 或直接写 `地址`，空行跳过。
     * 只接受 http:// 与 https://，file:// 等本地路径一律拒绝，
     * 防止局域网里的其它设备借这个网页让电视去读取本机文件。
     */
    private fun parseUrlLines(text: String, epg: String): ParsedUrls {
        val entries = ArrayList<Triple<String, String, String>>()
        val bad = ArrayList<String>()
        var count = 0
        var overflow = false
        text.lines().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEachIndexed
            count++
            if (count > MAX_LINES) {
                overflow = true
                return@forEachIndexed
            }
            val sep = line.indexOf('|')
            val (name, url) = if (sep > 0 && isHttpUrl(line.substring(sep + 1).trim())) {
                line.substring(0, sep).trim() to line.substring(sep + 1).trim()
            } else {
                "" to line
            }
            if (isHttpUrl(url)) {
                entries.add(Triple(name, url, epg))
            } else {
                bad.add("第 ${index + 1} 行：${line.take(60)}")
            }
        }
        return ParsedUrls(entries, bad, overflow)
    }

    private fun isHttpUrl(s: String): Boolean =
        (s.startsWith("http://") || s.startsWith("https://")) && s.substringAfter("://").isNotBlank()

    /** 未添加的行与超限提示，附在结果页末尾 */
    private fun detailsHtml(parsed: ParsedUrls): String {
        val sb = StringBuilder()
        if (parsed.bad.isNotEmpty()) {
            sb.append("<br><br>以下内容未添加：<br>")
            sb.append(parsed.bad.joinToString("<br>") { esc(it) })
        }
        if (parsed.overflow) sb.append("<br><br>单次最多添加 $MAX_LINES 行，超出的部分未添加")
        return sb.toString()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    /**
     * 流式解析 urlencoded 表单：边读边解码，不再先把整个请求体装进一个大字节数组或字符串。
     * 同名字段可以出现多次（批量地址、多个文件），因此每个键对应一个列表。
     * 只读取 Content-Length 指定的字节数；解码规则与 URLDecoder 一致（+ 为空格，%XX 为字节）。
     */
    private fun parseFormStreaming(input: InputStream, length: Int): Map<String, List<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        if (length <= 0) return map

        val buf = ByteArray(8 * 1024)
        val field = ByteArrayOutputStream()   // 当前字段已解码的字节
        var key: String? = null               // 遇到第一个 '=' 后确定
        val esc = ByteArray(2)                // 正在收集的 %XX 两位十六进制
        var escLen = -1                       // -1 表示不在 %XX 中
        var remaining = length

        fun endPair() {
            val k = key
            if (k != null && k.isNotEmpty()) {
                val v = String(field.toByteArray(), Charsets.UTF_8)
                map.getOrPut(k) { ArrayList() }.add(v)
            }
            field.reset()
            key = null
        }

        fun take(b: Int) {
            if (escLen >= 0) {
                esc[escLen++] = b.toByte()
                if (escLen == 2) {
                    val hi = Character.digit(esc[0].toInt(), 16)
                    val lo = Character.digit(esc[1].toInt(), 16)
                    if (hi >= 0 && lo >= 0) {
                        field.write(hi * 16 + lo)
                    } else {
                        // 不是合法的 %XX，按原样保留
                        field.write('%'.code)
                        field.write(esc[0].toInt())
                        field.write(esc[1].toInt())
                    }
                    escLen = -1
                }
                return
            }
            when (b) {
                '&'.code -> endPair()
                '='.code -> if (key == null) {
                    key = String(field.toByteArray(), Charsets.UTF_8)
                    field.reset()
                } else {
                    field.write(b)
                }
                '+'.code -> field.write(' '.code)
                '%'.code -> escLen = 0
                else -> field.write(b)
            }
        }

        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n <= 0) break
            remaining -= n
            for (i in 0 until n) take(buf[i].toInt() and 0xFF)
        }
        if (escLen >= 0) {
            field.write('%'.code)
            for (j in 0 until escLen) field.write(esc[j].toInt())
        }
        endPair()
        return map
    }

    private fun Map<String, List<String>>.single(key: String): String =
        this[key]?.firstOrNull().orEmpty()

    private fun respond(socket: Socket, html: String, status: String = "200 OK") {
        val body = html.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(body)
        out.flush()
    }

    /** 收集所有可用 IPv4，二维码使用常见家庭网段，其余网卡地址作为备用 */
    private fun lanIps(): List<String> {
        return try {
            val candidates = ArrayList<String>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        candidates.add(addr.hostAddress ?: continue)
                    }
                }
            }
            candidates.distinct().sortedWith(
                compareBy<String> { ip ->
                    when {
                        ip.startsWith("192.168.") -> 0
                        ip.startsWith("10.") -> 1
                        ip.startsWith("172.") -> 2
                        else -> 3
                    }
                }.thenBy { it }
            )
        } catch (e: Exception) {
            emptyList()
        }
    }

    private companion object {
        const val TAG = "SourceWebServer"

        /**
         * 提交体上限 96MB。网页用 urlencoded 提交，GBK 文件每 2 字节会被解码成一个汉字，
         * 再编码成约 9 字节，即原文件大小的 4.5 倍。前端文件合计上限 20MB，最坏约 90MB，留出余量。
         */
        const val MAX_BODY = 96 * 1024 * 1024

        /** 单次提交最多处理的订阅地址行数 */
        const val MAX_LINES = 500

        val PAGE = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>添加播放源</title>
<style>
*{box-sizing:border-box}
body{margin:0;padding:20px;font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;background:#0f1115;color:#e8eaef}
h1{font-size:20px;margin:4px 0 6px}
p.tip{font-size:13px;color:#8b93a7;margin:0 0 18px;line-height:1.6}
label{display:block;font-size:13px;color:#a9b1c3;margin:16px 0 6px}
input,textarea{width:100%;padding:13px;font-size:15px;border-radius:10px;border:1px solid #2b3040;background:#171a21;color:#e8eaef;outline:none;font-family:inherit}
textarea{min-height:130px;resize:vertical;line-height:1.5}
input:focus,textarea:focus{border-color:#3d7eff}
input[type=file]{padding:11px;font-size:13px;color:#a9b1c3}
button{width:100%;margin-top:22px;padding:15px;font-size:16px;font-weight:600;border:0;border-radius:10px;background:#3d7eff;color:#fff}
button:active{background:#2f63cc}
.hint{margin-top:16px;font-size:12px;color:#6d7488;line-height:1.7}
.picked{margin-top:8px;font-size:12px;color:#3ad07a;min-height:16px;word-break:break-all}
</style>
</head>
<body>
<h1>添加电视播放源</h1>
<p class="tip">每行粘贴一个 m3u 订阅地址，可一次添加多个；也可以直接从手机选择 m3u / txt 文件（可多选），电视会自动收下。</p>
<form id="f" method="post" action="/add">
<label>订阅地址（每行一个，可写成 名称|地址）</label>
<textarea name="urls" id="urls" placeholder="家里宽带|http://example.com/playlist.m3u" autocomplete="off"></textarea>
<label>或上传本地 m3u / txt 文件（可多选）</label>
<input type="file" id="file" multiple accept=".m3u,.m3u8,.txt,text/plain">
<div class="picked" id="picked"></div>
<label>节目单地址（可留空，应用到本次所有订阅地址）</label>
<input name="epg" placeholder="http://example.com/epg.xml.gz" autocomplete="off">
<button type="submit">提交到电视</button>
</form>
<div class="hint">手机和电视需要连在同一个 Wi-Fi / 局域网。<br>地址格式：每行 名称|地址，或只写地址（名称留空时电视会自动编号）。<br>提交后电视上会自动出现这些源，直接返回电视即可。</div>
<script>
var fileEl=document.getElementById('file'),urlsEl=document.getElementById('urls'),
    pickedEl=document.getElementById('picked'),formEl=document.getElementById('f');
var picked=[],reading=0,LIMIT=20*1024*1024;
function stripExt(n){return n.replace(/\.(m3u8?|txt)$/i,'');}
function addHidden(n,v){var i=document.createElement('input');i.type='hidden';i.name=n;i.value=v;formEl.appendChild(i);}
function okFiles(){return picked.filter(function(p){return p;});}
function showPicked(){
  var ok=okFiles(),failed=picked.length-ok.length;
  var total=ok.reduce(function(s,p){return s+p.size;},0);
  if(total>LIMIT){
    alert('所选文件合计超过 20 MB，请少选几个');
    fileEl.value='';picked=[];pickedEl.textContent='';return;
  }
  pickedEl.textContent=(ok.length?'已选择 '+ok.length+' 个文件：'+ok.map(function(p){return p.name;}).join('、'):'')
    +(failed?'（有 '+failed+' 个文件读取失败，请重选）':'');
}
fileEl.addEventListener('change',function(){
  picked=[];pickedEl.textContent='';
  var list=fileEl.files?Array.prototype.slice.call(fileEl.files):[];
  if(!list.length)return;
  reading=list.length;
  list.forEach(function(f,i){
    var reader=new FileReader();
    reader.onload=function(){
      var buf=new Uint8Array(reader.result);
      var text=new TextDecoder('utf-8').decode(buf);
      // 国内很多 txt 播放列表是 GBK 编码，解出替换符就换 GBK 再试一次
      if(text.indexOf('�')>=0){try{text=new TextDecoder('gbk').decode(buf);}catch(e){}}
      picked[i]={name:stripExt(f.name),text:text,size:buf.length};
      if(--reading===0)showPicked();
    };
    reader.onerror=function(){picked[i]=null;if(--reading===0)showPicked();};
    reader.readAsArrayBuffer(f);
  });
});
formEl.addEventListener('submit',function(e){
  var chosen=fileEl.files?fileEl.files.length:0;
  if(!urlsEl.value.trim()&&!chosen){e.preventDefault();alert('请填写订阅地址，或选择 m3u / txt 文件');return;}
  if(reading>0){e.preventDefault();alert('文件还在读取，请稍等一下再提交');return;}
  var ok=okFiles();
  if(chosen&&ok.length!==chosen){e.preventDefault();alert('有文件读取失败，请重新选择');return;}
  ok.forEach(function(p){addHidden('fname',p.name);addHidden('fcontent',p.text);});
});
</script>
</body>
</html>
""".trimIndent()

        fun esc(s: String): String =
            s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /** message 为已转义的 HTML 片段 */
        fun resultPage(ok: Boolean, message: String): String {
            val color = if (ok) "#3ad07a" else "#ff6b6b"
            val title = if (ok) "添加成功" else "添加失败"
            return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title</title>
<style>
body{margin:0;padding:40px 20px;font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;background:#0f1115;color:#e8eaef;text-align:center}
.dot{width:64px;height:64px;line-height:64px;font-size:34px;border-radius:50%;background:$color;color:#fff;margin:0 auto 20px}
h1{font-size:20px;margin:0 0 12px}
p{font-size:14px;color:#8b93a7;line-height:1.7}
a{color:#3d7eff;text-decoration:none;font-size:14px}
</style>
</head>
<body>
<div class="dot">${if (ok) "✓" else "!"}</div>
<h1>$title</h1>
<p>$message</p>
<p><a href="/">再添加一个</a></p>
</body>
</html>
""".trimIndent()
        }
    }
}
