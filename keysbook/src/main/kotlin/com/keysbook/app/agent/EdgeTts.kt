package com.keysbook.app.agent

import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Microsoft Edge "Read aloud" neural voices (the same voices as edge-tts), no key needed.
 * Unofficial service: Microsoft can change it at any time.
 */
object EdgeTts {
    private const val HOST = "speech.platform.bing.com"
    private const val BASE = "/consumer/speech/synthesize/readaloud"
    private val major = EdgeDrm.CHROMIUM_FULL_VERSION.substringBefore('.')
    private val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/$major.0.0.0 Safari/537.36 Edg/$major.0.0.0"
    @Volatile private var skewSeconds = 0L

    /** For tests: how to open the TLS socket. */
    var connect: (String, Int) -> Socket = { h, p -> SSLSocketFactory.getDefault().createSocket(h, p) }

    class Voice(val name: String, val locale: String, val gender: String, val friendly: String)

    private fun now() = System.currentTimeMillis() / 1000 + skewSeconds
    private fun gec() = "Sec-MS-GEC=${EdgeDrm.token(now())}&Sec-MS-GEC-Version=${EdgeDrm.SEC_MS_GEC_VERSION}"

    private fun learnSkew(dateHeader: String?) {
        if (dateHeader.isNullOrBlank()) return
        try {
            val f = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            skewSeconds += f.parse(dateHeader)!!.time / 1000 - now()
        } catch (_: Throwable) {}
    }

    fun voices(): List<Voice> {
        var last: Throwable? = null
        repeat(2) {
            val c = URL("https://$HOST$BASE/voices/list?trustedclienttoken=${EdgeDrm.TRUSTED_CLIENT_TOKEN}&${gec()}")
                .openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "*/*")
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            val code = c.responseCode
            if (code == 403) { learnSkew(c.getHeaderField("Date")); last = RuntimeException("HTTP 403"); return@repeat }
            if (code != 200) throw RuntimeException("Edge voices: HTTP $code")
            val arr = JSONArray(c.inputStream.bufferedReader().readText())
            return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                Voice(it.optString("ShortName"), it.optString("Locale"), it.optString("Gender"), it.optString("FriendlyName"))
            }
        }
        throw last ?: RuntimeException("Edge voices failed")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    private fun stamp(): String {
        val f = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date())
    }

    /** Writes MP3 audio for [text] to [out]. rate is a percent like +0, +20, -10. */
    fun synth(text: String, voice: String, ratePercent: Int, out: OutputStream, cancelled: () -> Boolean = { false }) {
        var attempt = 0
        while (true) {
            try { synthOnce(text, voice, ratePercent, out, cancelled); return }
            catch (e: Forbidden) { if (++attempt >= 2) throw RuntimeException("Edge TTS refused the request (403)"); learnSkew(e.date) }
        }
    }

    private class Forbidden(val date: String?) : Exception("403")

    private fun synthOnce(text: String, voice: String, ratePercent: Int, out: OutputStream, cancelled: () -> Boolean) {
        val conn = UUID.randomUUID().toString().replace("-", "")
        val path = "$BASE/edge/v1?TrustedClientToken=${EdgeDrm.TRUSTED_CLIENT_TOKEN}&${gec()}&ConnectionId=$conn"
        val sock = connect(HOST, 443)
        sock.soTimeout = 30_000
        (sock as? SSLSocket)?.startHandshake()
        sock.use { s ->
            val os = s.getOutputStream()
            val ins = DataInputStream(s.getInputStream().buffered())
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val muid = UUID.randomUUID().toString().replace("-", "").uppercase()
            val req = "GET $path HTTP/1.1\r\nHost: $HOST\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nPragma: no-cache\r\nCache-Control: no-cache\r\n" +
                "Origin: chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold\r\nUser-Agent: $UA\r\n" +
                "Accept-Language: en-US,en;q=0.9\r\nCookie: muid=$muid;\r\n\r\n"
            os.write(req.toByteArray()); os.flush()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = ins.read(); if (b < 0) throw RuntimeException("Edge TTS: connection closed"); head.append(b.toChar())
            }
            val status = head.lineSequence().first()
            if (!status.contains(" 101")) {
                val date = head.lines().firstOrNull { it.startsWith("Date:", true) }?.substringAfter(':')?.trim()
                if (status.contains(" 403")) throw Forbidden(date)
                throw RuntimeException("Edge TTS: $status")
            }
            val ts = stamp()
            sendText(os, "X-Timestamp:$ts\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n" +
                "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\"," +
                "\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n")
            val rate = (if (ratePercent >= 0) "+" else "") + ratePercent + "%"
            val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
                "<voice name='${esc(voice)}'><prosody pitch='+0Hz' rate='$rate' volume='+0%'>${esc(text)}</prosody></voice></speak>"
            sendText(os, "X-RequestId:${UUID.randomUUID().toString().replace("-", "")}\r\nContent-Type:application/ssml+xml\r\n" +
                "X-Timestamp:${ts}Z\r\nPath:ssml\r\n\r\n$ssml")
            var got = 0L
            val frag = ByteArrayOutputStream(); var fragOp = 0
            while (true) {
                if (cancelled()) return
                val b0 = ins.readUnsignedByte(); val b1 = ins.readUnsignedByte()
                val fin = b0 and 0x80 != 0
                val op = b0 and 0x0f
                var len = (b1 and 0x7f).toLong()
                if (len == 126L) len = ins.readUnsignedShort().toLong() else if (len == 127L) len = ins.readLong()
                val payload = ByteArray(len.toInt()); ins.readFully(payload)
                when (op) {
                    8 -> { if (got == 0L) throw RuntimeException("Edge TTS closed without audio (voice name?)"); return }
                    9 -> sendFrame(os, 10, payload)
                    10 -> {}
                    else -> {
                        if (op != 0) fragOp = op
                        frag.write(payload)
                        if (!fin) continue
                        val data = frag.toByteArray(); frag.reset()
                        if (fragOp == 1) {
                            if (String(data, Charsets.UTF_8).contains("Path:turn.end")) {
                                if (got == 0L) throw RuntimeException("Edge TTS returned no audio (voice name?)")
                                sendFrame(os, 8, ByteArray(0)); return
                            }
                        } else if (fragOp == 2 && data.size >= 2) {
                            val hl = ((data[0].toInt() and 0xff) shl 8) or (data[1].toInt() and 0xff)
                            if (2 + hl <= data.size) {
                                val h = String(data, 2, hl, Charsets.UTF_8)
                                if (h.contains("Path:audio")) {
                                    out.write(data, 2 + hl, data.size - 2 - hl); got += data.size - 2 - hl
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun sendText(os: OutputStream, s: String) = sendFrame(os, 1, s.toByteArray(Charsets.UTF_8))

    private fun sendFrame(os: OutputStream, op: Int, p: ByteArray) {
        val f = ByteArrayOutputStream()
        f.write(0x80 or op)
        when {
            p.size < 126 -> f.write(0x80 or p.size)
            p.size < 65536 -> { f.write(0x80 or 126); f.write(p.size ushr 8); f.write(p.size and 0xff) }
            else -> { f.write(0x80 or 127); for (i in 7 downTo 0) f.write(((p.size.toLong() ushr (8 * i)) and 0xff).toInt()) }
        }
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        f.write(mask)
        for (i in p.indices) f.write((p[i].toInt() xor mask[i % 4].toInt()) and 0xff)
        os.write(f.toByteArray()); os.flush()
    }
}
