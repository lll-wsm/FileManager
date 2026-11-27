package com.local.filemanager.share

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.local.filemanager.R
import com.local.filemanager.share.server.ServerManager
import com.local.filemanager.share.service.ShareService
import com.local.filemanager.share.util.NetworkUtils
import com.local.filemanager.share.util.QrCodeGenerator
import com.local.filemanager.ui.AppToast
import com.local.filemanager.ui.FocusScale

/**
 * TV 端共享面板：显示访问地址、二维码和 PIN，并控制共享服务开关。
 *
 * <p>服务是前台服务，面板关闭后共享继续运行；再次打开面板会从绑定到的
 * ServerManager 恢复运行状态。
 */
class ShareController(
    private val activity: Activity,
    parent: ViewGroup,
    private val onClose: () -> Unit
) {
    private val rootView: View = LayoutInflater.from(activity)
        .inflate(R.layout.view_share, parent, false)

    private val statusView: TextView = rootView.findViewById(R.id.share_status)
    private val urlView: TextView = rootView.findViewById(R.id.share_url)
    private val qrView: ImageView = rootView.findViewById(R.id.share_qr)
    private val pinView: TextView = rootView.findViewById(R.id.share_pin)
    private val startStop: TextView = rootView.findViewById(R.id.share_start_stop)
    private val refreshPin: TextView = rootView.findViewById(R.id.share_refresh_pin)
    private val closeView: View = rootView.findViewById(R.id.share_close)

    private var service: ShareService? = null
    private var bound = false
    private var visible = false
    private var lastQrUrl: String? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? ShareService.LocalBinder)?.service
            bound = true
            service?.serverManager?.setStateListener(object : ServerManager.ServerStateListener {
                override fun onServerStarted(ip: String?, httpPort: Int, wsPort: Int) = refreshUi()

                override fun onServerStopped() = refreshUi()

                override fun onLog(log: String?) = Unit
            })
            refreshUi()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
            service = null
            refreshUi()
        }
    }

    init {
        listOf(startStop, refreshPin, closeView).forEach { FocusScale.apply(it, 1.06f) }
        startStop.setOnClickListener { toggleServer() }
        refreshPin.setOnClickListener { refreshPinCode() }
        closeView.setOnClickListener { onClose() }
        // 空白区域只吞掉点击，避免透传到下层的文件浏览界面
        rootView.setOnClickListener { }
    }

    fun view(): View = rootView

    fun isVisible(): Boolean = visible

    fun show() {
        if (visible) return
        visible = true
        bindService()
        refreshUi()
        startStop.post { startStop.requestFocus() }
    }

    fun hide() {
        visible = false
        unbindService()
    }

    /** 窗口重新获得焦点时调用：无焦点视图会让方向键完全失效。 */
    fun ensureFocus() {
        if (!visible || rootView.findFocus() != null) return
        startStop.post { if (visible && rootView.findFocus() == null) startStop.requestFocus() }
    }

    private fun bindService() {
        if (bound) return
        bound = activity.bindService(
            Intent(activity, ShareService::class.java),
            connection,
            Context.BIND_AUTO_CREATE
        )
    }

    private fun unbindService() {
        if (!bound) return
        service?.serverManager?.setStateListener(null)
        runCatching { activity.unbindService(connection) }
        bound = false
        service = null
    }

    private fun toggleServer() {
        val manager = service?.serverManager
        if (manager?.isRunning == true) {
            stopServer(manager)
        } else {
            startServer()
        }
        startStop.postDelayed({ refreshUi() }, 500)
    }

    private fun startServer() {
        val intent = Intent(activity, ShareService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activity.startForegroundService(intent)
            } else {
                activity.startService(intent)
            }
        }.onFailure {
            AppToast.show(activity, activity.getString(R.string.share_start_failed))
        }
        bindService()
    }

    private fun stopServer(manager: ServerManager) {
        // 交给服务自己停：释放前台通知与 WakeLock/WifiLock
        activity.startService(
            Intent(activity, ShareService::class.java).setAction(ShareService.ACTION_STOP_SERVICE)
        )
        runCatching { manager.stopServer() }
    }

    private fun refreshPinCode() {
        service?.serverManager?.sessionManager?.refreshPinCode()
        refreshUi()
    }

    private fun refreshUi() {
        val active = service?.serverManager?.takeIf { it.isRunning }
        statusView.text = activity.getString(
            if (active != null) R.string.share_status_running else R.string.share_status_stopped
        )
        startStop.text = activity.getString(
            if (active != null) R.string.share_stop else R.string.share_start
        )

        if (active != null) {
            val url = "http://${NetworkUtils.getLocalIpAddress(activity)}:${active.httpPort}"
            urlView.text = url
            if (url != lastQrUrl) {
                lastQrUrl = url
                qrView.setImageBitmap(QrCodeGenerator.generateQrCodeBitmap(url, 480, 480))
            }
            qrView.visibility = View.VISIBLE
            pinView.text = active.sessionManager.pinCode
        } else {
            urlView.text = "—"
            qrView.visibility = View.GONE
            qrView.setImageDrawable(null)
            pinView.text = "----"
            lastQrUrl = null
        }
    }
}
