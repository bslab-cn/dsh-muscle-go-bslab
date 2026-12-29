package com.bslab.dshmuscle.data

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * End-to-end scannability verification: invokes the real pure-JS QR encoder inside
 * host-bridge/client.js via Node.js and decodes every generated matrix (including
 * versions 1..14, UTF-8 names, and real dshmuscle://pair URIs) with ZXing QRCodeReader.
 */
class QrEncoderVerifyTest {
    private class BoolGridLuminanceSource(
        private val grid: List<String>,
        private val quiet: Int = 4,
        private val scale: Int = 3,
    ) : LuminanceSource(
        (grid.size + quiet * 2) * scale,
        (grid.size + quiet * 2) * scale,
    ) {
        private val data: ByteArray = ByteArray(width * height) { 0xFF.toByte() }.also { buf ->
            val n = grid.size
            for (r in 0 until n) {
                val row = grid[r]
                for (c in 0 until n) {
                    if (row[c] == '1') {
                        for (sy in 0 until scale) {
                            val py = (r + quiet) * scale + sy
                            val base = py * width + (c + quiet) * scale
                            for (sx in 0 until scale) {
                                buf[base + sx] = 0
                            }
                        }
                    }
                }
            }
        }

        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val out = if (row == null || row.size < width) ByteArray(width) else row
            System.arraycopy(data, y * width, out, 0, width)
            return out
        }

        override fun getMatrix(): ByteArray = data
    }

    private fun resolveClientJs(): File {
        val candidates = listOf(
            File("../../host-bridge/client.js"),
            File("../host-bridge/client.js"),
            File("host-bridge/client.js"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate host-bridge/client.js from cwd=${File(".").absolutePath}")
    }

    @Test
    fun zxingDecodesAllVersionsAndRealPairingUrisFromClientJs() {
        val clientJs = resolveClientJs().canonicalFile
        val payloads = mutableListOf(
            "dshmuscle://pair?h=1", // v2
            "dshmuscle://pair?v=2&hostId=7d3e9f10-1234-5678-9abc-def012345678&fp=1A2B%203C4D%205E6F&token=eyJhbGciOiJFZDI1NTE5In0.abcdef0123456789&relay=https%3A%2F%2Frelay.example.com%2Fmlnk&direct=192.0.2.25%3A9443&name=MacBook",
            "dshmuscle://pair?v=2&hostId=7d3e9f10-1234-5678-9abc-def012345678&fp=1A2B%203C4D%205E6F&token=eyJhbGciOiJFZDI1NTE5In0.abcdef0123456789&relay=https%3A%2F%2Frelay.example.com%2Fmlnk&direct=192.0.2.25%3A9443&name=MacBook&direct6=%5B240e%3A3b2%3A1234%3A5678%3A%3A1%5D%3A9443&backup=https%3A%2F%2Fbackup-relay.example.com%2Fmlnk&pubkey=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D",
            "dshmuscle://pair?name=办公室Mac&host=abc", // UTF-8 multi-byte CJK
        )
        // Version sweep covering every byte capacity boundary from v1 through v14
        val versionLengths = listOf(10, 17, 30, 50, 75, 100, 130, 150, 185, 225, 265, 315, 360, 420, 455)
        for (len in versionLengths) {
            payloads += buildString(len) {
                append("v").append(len).append(":")
                val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-._~/"
                while (length < len) append(alphabet[length % alphabet.length])
            }
        }

        val jsScript = """
            const fs = require('fs');
            const vm = require('vm');
            const code = fs.readFileSync(process.argv[1], 'utf8');
            let mod = null;
            const sandbox = {
              window: { __ModuleLoader__: { load: (s) => { mod = s; } }, addEventListener() {}, removeEventListener() {} },
              document: { visibilityState: 'visible', getElementById: () => null, addEventListener() {}, removeEventListener() {} },
              TextEncoder,
              console,
            };
            vm.runInNewContext(code, sandbox, { filename: 'client.js' });
            const exp = mod.factory(() => ({}));
            const inputs = JSON.parse(fs.readFileSync(0, 'utf8'));
            const out = inputs.map((text) => {
              const m = exp.encodeQrMatrix(text);
              return { text, size: m.length, rows: m.map((r) => r.map((v) => (v ? '1' : '0')).join('')) };
            });
            process.stdout.write(JSON.stringify(out));
        """.trimIndent()

        val proc = ProcessBuilder("node", "-e", jsScript, clientJs.absolutePath)
            .redirectErrorStream(false)
            .start()
        proc.outputStream.use { out ->
            out.write(JSONArray(payloads).toString().toByteArray(Charsets.UTF_8))
        }
        val stdout = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        val stderr = proc.errorStream.bufferedReader(Charsets.UTF_8).readText()
        val exitCode = proc.waitFor()
        assertEquals("node failed: $stderr", 0, exitCode)

        val arr = JSONArray(stdout)
        val seenVersions = mutableSetOf<Int>()
        val reader = QRCodeReader()
        val hints = mapOf(DecodeHintType.CHARACTER_SET to "UTF-8")

        for (i in 0 until arr.length()) {
            val obj: JSONObject = arr.getJSONObject(i)
            val expected = obj.getString("text")
            val size = obj.getInt("size")
            val version = (size - 17) / 4
            seenVersions += version
            val rowsArr = obj.getJSONArray("rows")
            val rows = List(rowsArr.length()) { rowsArr.getString(it) }

            val src = BoolGridLuminanceSource(rows, quiet = 4, scale = 3)
            val bitmap = BinaryBitmap(HybridBinarizer(src))
            val decoded = reader.decode(bitmap, hints)
            assertEquals("QR v$version (len=${expected.toByteArray(Charsets.UTF_8).size}) mismatch", expected, decoded.text)
            reader.reset()
        }

        // Confirm every version 1..14 was exercised and decoded cleanly by ZXing
        for (v in 1..14) {
            assertTrue("Expected QR version $v to be verified, seen=$seenVersions", seenVersions.contains(v))
        }
    }
}
