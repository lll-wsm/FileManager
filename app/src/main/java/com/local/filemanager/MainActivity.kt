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
import com.local.filemanager.share.ShareController
import com.local.filemanager.ui.BrowserController
import com.local.filemanager.ui.StorageAnalysisController

class MainActivity : ComponentActivity() {

    private var browser: BrowserController? = null
    private var share: ShareController? = null
    private var storageAnalysis: StorageAnalysisController? = null
    private var showingPermission = false
    private var askedNotificationPermission = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshContent()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        refreshContent()

        onBackPressedDispatcher.addCallback(this) {
            if (share != null) {
                closeShare()
                return@addCallback
            }
            val analysis = storageAnalysis
            if (analysis != null) {
                if (!analysis.handleBack()) closeStorageAnalysis()
                return@addCallback
            }
            val controller = browser
            if (controller == null || !controller.goUp()) finish()
        }
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置页返回后重新判定，无需重启应用
        val existing = browser
        refreshContent()
        // 查看器返回不重载（保持列表与焦点），只有解压等修改文件的操作才刷新
        if (existing != null && browser === existing) existing.onResumed()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        when {
            share != null -> share?.ensureFocus()
            storageAnalysis != null -> Unit
            else -> browser?.ensureFocus()
        }
    }

    override fun onDestroy() {
        share?.hide()
        storageAnalysis?.hide()
        browser?.release()
        browser = null
        share = null
        storageAnalysis = null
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
        val controller = BrowserController(
            this,
            container,
            onShare = ::showShare,
            onStorageAnalysis = ::showStorageAnalysis
        )
        container.removeAllViews()
        container.addView(controller.view())
        controller.attach()
        browser = controller
        showingPermission = false
    }

    private fun showStorageAnalysis(rootPath: String) {
        if (storageAnalysis != null || share != null) return
        val container = findViewById<FrameLayout>(R.id.container)
        val controller = StorageAnalysisController(this, container, ::closeStorageAnalysis)
        container.addView(controller.view())
        browser?.view()?.visibility = View.INVISIBLE
        controller.show(rootPath)
        storageAnalysis = controller
    }

    private fun closeStorageAnalysis() {
        val controller = storageAnalysis ?: return
        controller.hide()
        (controller.view().parent as? FrameLayout)?.removeView(controller.view())
        storageAnalysis = null
        browser?.view()?.visibility = View.VISIBLE
        browser?.refreshUsage()
        browser?.requestFocus()
    }

    private fun showShare() {
        if (share != null) return
        maybeAskNotificationPermission()
        val container = findViewById<FrameLayout>(R.id.container)
        val controller = ShareController(this, container, ::closeShare)
        container.addView(controller.view())
        // 下层浏览器设为不可见：既不参与焦点寻路，也避免透出画面
        browser?.view()?.visibility = View.INVISIBLE
        controller.show()
        share = controller
    }

    private fun closeShare() {
        val controller = share ?: return
        controller.hide()
        (controller.view().parent as? FrameLayout)?.removeView(controller.view())
        share = null
        browser?.view()?.visibility = View.VISIBLE
        browser?.requestFocus()
    }

    private fun maybeAskNotificationPermission() {
        if (askedNotificationPermission) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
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
