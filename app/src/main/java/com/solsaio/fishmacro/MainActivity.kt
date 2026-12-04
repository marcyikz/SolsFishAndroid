package com.solsaio.fishmacro

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var overlayStatus: TextView
    private lateinit var accStatus: TextView
    private lateinit var batteryStatus: TextView

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val svc = Intent(this, MacroEngineService::class.java).apply {
                putExtra(MacroEngineService.EXTRA_RESULT_CODE, res.resultCode)
                putExtra(MacroEngineService.EXTRA_RESULT_DATA, res.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc)
            } else {
                startService(svc)
            }
            Toast.makeText(this, "Da bat thanh noi v2! Vao che do cau ca trong Roblox roi bam START.", Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Ban can cap quyen doc man hinh de macro hoat dong.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F1117"))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 52, 44, 52)
        }

        val title = TextView(this).apply {
            text = "SOLS FISH MACRO v2 (ANDROID)"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 10)
        }
        val sub = TextView(this).apply {
            text = "Chuan co che Sol's RNG: Tu cho thanh xanh ngoc (bo qua Bite!), tu cham keo ca, khong bam nham nut Exit."
            textSize = 12f
            setTextColor(Color.parseColor("#949BB0"))
            setPadding(0, 0, 0, 28)
        }
        col.addView(title)
        col.addView(sub)

        overlayStatus = addPermissionCard(col, "1. Quyen hien thi cua so noi (Overlay)", "Cap quyen Overlay") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        accStatus = addPermissionCard(col, "2. Quyen Tro nang (SolsFish Touch Engine)", "Mo cai dat Tro nang") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        batteryStatus = addPermissionCard(col, "3. Tat toi uu hoa pin (chong tat ngam)", "Bo gioi han pin") {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }

        // Tap speed slider (45ms .. 120ms)
        val speedCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#181B24"))
            setPadding(28, 22, 28, 22)
        }
        val curMs = Prefs.getTapIntervalMs(this)
        val speedLbl = TextView(this).apply {
            text = "Toc do cham keo ca: ${curMs}ms (~${1000 / curMs} lan/giay)"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 12)
        }
        val seek = SeekBar(this).apply {
            max = 80 // 40ms .. 120ms
            progress = (curMs - 40L).toInt().coerceIn(0, 80)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val ms = 40L + p
                    Prefs.setTapIntervalMs(this@MainActivity, ms)
                    speedLbl.text = "Toc do cham keo ca: ${ms}ms (~${1000 / ms} lan/giay)"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        speedCard.addView(speedLbl)
        speedCard.addView(seek)
        col.addView(
            speedCard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 24 }
        )

        val launchBtn = Button(this).apply {
            text = "MO THANH DIEU KHIEN NOI (LAUNCH)"
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#0891B2"))
            setPadding(24, 32, 24, 32)
            setOnClickListener { onLaunchClicked() }
        }
        col.addView(
            launchBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        root.addView(col)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
    }

    private fun refreshStatuses() {
        val hasOverlay = Settings.canDrawOverlays(this)
        overlayStatus.text = if (hasOverlay) "Trang thai: DA CAP" else "Trang thai: CHUA CAP"
        overlayStatus.setTextColor(if (hasOverlay) Color.parseColor("#3BA55D") else Color.parseColor("#FAA61A"))

        val hasAcc = FishAccessibilityService.instance != null
        accStatus.text = if (hasAcc) "Trang thai: DA BAT" else "Trang thai: CHUA BAT"
        accStatus.setTextColor(if (hasAcc) Color.parseColor("#3BA55D") else Color.parseColor("#FAA61A"))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val hasBat = pm.isIgnoringBatteryOptimizations(packageName)
        batteryStatus.text = if (hasBat) "Trang thai: DA BO GIOI HAN" else "Trang thai: NEN BAT"
        batteryStatus.setTextColor(if (hasBat) Color.parseColor("#3BA55D") else Color.parseColor("#949BB0"))
    }

    private fun onLaunchClicked() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Hay cap quyen Cua so noi (buoc 1) truoc!", Toast.LENGTH_SHORT).show()
            return
        }
        if (FishAccessibilityService.instance == null) {
            Toast.makeText(this, "Hay bat SolsFish Touch Engine trong Tro nang (buoc 2)!", Toast.LENGTH_LONG).show()
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun addPermissionCard(
        parent: LinearLayout,
        label: String,
        btnText: String,
        onClick: () -> Unit
    ): TextView {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#181B24"))
            setPadding(28, 22, 28, 22)
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Color.WHITE)
        }
        val st = TextView(this).apply {
            text = "Trang thai: ..."
            textSize = 12f
            setPadding(0, 6, 0, 12)
        }
        val btn = Button(this).apply {
            text = btnText
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2B3142"))
            setOnClickListener { onClick() }
        }
        card.addView(tv)
        card.addView(st)
        card.addView(btn)
        parent.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 18 }
        )
        return st
    }
}
