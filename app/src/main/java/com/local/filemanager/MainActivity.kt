package com.local.filemanager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.local.filemanager.ui.BrowserController

class MainActivity : ComponentActivity() {

    private var browser: BrowserController? = null
    private var showingPermission = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshContent()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        refreshContent()

        onBackPressedDispatcher.addCallback(this) {
            val controller = browser
            if (controller == null || !controller.goUp()) finish()
        }
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置页返回后重新判定，无需重启应用
        val existing = browser
        refreshContent()
        // 从查看器或解压返回后刷新目录内容
        if (existing != null && browser === existing) existing.refresh()
    }

    override fun onDestroy() {
        browser?.release()
        browser = null
        super.onDestroy()
    }

    private fun refreshContent() {
        val container = findViewById<FrameLayout>(R.id.container)
        if (hasStorageAccess()) {
            if (browser == null) showBrowser(container)
        } else if (!showingPermission) {
            showPermission(container)
        }
    }

    private fun showBrowser(container: FrameLayout) {
        val controller = BrowserController(this, container)
        container.removeAllViews()
        container.addView(controller.view())
        controller.attach()
        browser = controller
        showingPermission = false
    }

    private fun showPermission(container: FrameLayout) {
        browser = null
        showingPermission = true
        container.removeAllViews()
        val permission = layoutInflater.inflate(R.layout.view_permission, container, false)
        container.addView(permission)
        permission.findViewById<View>(R.id.action).apply {
            setOnClickListener { requestAccess() }
            requestFocus()
        }
    }

    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                .setData(Uri.parse("package:$packageName"))
            runCatching { startActivity(perApp) }.onFailure {
                // 部分电视固件没有单应用入口，退回全局列表
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }
}
