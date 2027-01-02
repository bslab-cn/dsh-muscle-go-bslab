package com.bslab.dshmuscle.debug

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.TokenLedgerModel
import com.bslab.dshmuscle.ui.LocalPalette
import com.bslab.dshmuscle.ui.PocketTheme
import com.bslab.dshmuscle.ui.ThemeMode
import com.bslab.dshmuscle.ui.TokenLedgerSection
import com.bslab.dshmuscle.ui.TokenLedgerUiState
import org.json.JSONObject
import java.io.File

/**
 * Debug only. Files live in filesDir/ledger: m12.json, m01.json, all.json, legacy.json (bridge envelopes).
 * Extras: state = ok | none | fail | stale | loading | legacy, dark = true|false, start = m12|m01|all, shot = name (full-page bitmap).
 */
class LedgerPreviewActivity : ComponentActivity() {
    private fun load(name: String): TokenLedgerUiState? {
        val f = File(filesDir, "ledger/$name.json")
        if (!f.isFile) return null
        val resp = TokenLedgerModel.parse(JSONObject(f.readText()))
        val s = resp.summary ?: return null
        return TokenLedgerUiState(loaded = true, view = s.view, selectedMonth = s.selectedMonth, summary = s)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = intent.getStringExtra("state") ?: "ok"
        val dark = intent.getBooleanExtra("dark", false)
        val start = intent.getStringExtra("start") ?: "m12"
        val shot = intent.getStringExtra("shot")
        val mode = if (dark) ThemeMode.Dark else ThemeMode.Light

        val content: @androidx.compose.runtime.Composable () -> Unit = {
            PocketTheme(mode = mode) {
                val p = LocalPalette.current
                var ledger by remember {
                    mutableStateOf(
                        when (state) {
                            "none" -> TokenLedgerUiState(loaded = true, installed = false)
                            "fail" -> TokenLedgerUiState(loaded = true, error = "连接电脑超时，请确认电脑端 DSH 正在运行")
                            "loading" -> TokenLedgerUiState(loading = true)
                            "legacy" -> load("legacy") ?: TokenLedgerUiState(loaded = true, error = "缺少 legacy.json")
                            "stale" -> (load(start) ?: TokenLedgerUiState()).copy(error = "连接电脑超时，请确认电脑端 DSH 正在运行")
                            else -> load(start) ?: TokenLedgerUiState(loaded = true, error = "缺少 $start.json")
                        },
                    )
                }
                val body: @androidx.compose.runtime.Composable () -> Unit = {
                    Text("额度与用量", color = p.text, modifier = Modifier.padding(bottom = 10.dp))
                    TokenLedgerSection(
                        ledger = ledger,
                        onSelectView = { v -> if (v == "all") load("all")?.let { ledger = it } },
                        onSelectMonth = { m -> load(if (m == "2027-01") "m01" else "m12")?.let { ledger = it } },
                        onRefresh = { },
                    )
                }
                if (shot != null) {
                    Column(Modifier.background(p.card).padding(horizontal = 16.dp, vertical = 12.dp)) { body() }
                } else {
                    Column(Modifier.fillMaxSize().background(p.card).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) { body() }
                }
            }
        }

        if (shot == null) {
            setContent(content = content)
        } else {
            // Full-page capture: measure without a height limit and draw the whole page into one bitmap.
            val cv = ComposeView(this).apply { setContent(content = content) }
            val host = object : FrameLayout(this) {
                override fun onMeasure(w: Int, h: Int) {
                    cv.measure(w, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
                }
                override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                    cv.layout(0, 0, cv.measuredWidth, cv.measuredHeight)
                }
            }
            host.addView(cv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setContentView(host)
            host.postDelayed({
                val w = cv.measuredWidth
                val h = cv.measuredHeight
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                cv.draw(Canvas(bmp))
                File(filesDir, "shots").mkdirs()
                File(filesDir, "shots/${shot}_full.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                var y = 0
                var i = 0
                while (y < h) {
                    val part = Bitmap.createBitmap(bmp, 0, y, w, minOf(1700, h - y))
                    File(filesDir, "shots/${shot}_$i.png").outputStream().use { part.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    y += 1700
                    i += 1
                }
                Log.i("LedgerPreview", "shot $shot ${w}x$h parts=$i")
            }, 1500)
        }
    }
}
