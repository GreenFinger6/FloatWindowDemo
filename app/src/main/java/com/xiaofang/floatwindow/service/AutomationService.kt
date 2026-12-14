package com.xiaofang.floatwindow.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import org.opencv.core.Point
import kotlin.coroutines.resume

class AutomationService : AccessibilityService() {

    companion object {
        // 单例引用，方便在 FloatWindowService 中直接调用
        var instance: AutomationService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    /**
     * 在屏幕指定坐标执行点击
     */
    suspend fun click(x: Float, y: Float, duration: Long = 100L): Boolean =
        suspendCancellableCoroutine { continuation ->
        // 获取当前屏幕的绝对像素宽高
        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels

        // 自动转换逻辑：判断是否在 [0, 1] 范围内
        val finalX = if (x in 0f..1f) x * screenWidth else x
        val finalY = if (y in 0f..1f) y * screenHeight else y

        android.util.Log.d("Automation", "点击坐标: ($finalX, $finalY)")

        val path = Path().apply {
            moveTo(finalX, finalY)
            lineTo(finalX, finalY)
        }

        // 构建点击手势
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()

        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (continuation.isActive) continuation.resume(true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                android.util.Log.e("Automation", "点击被取消: 可能是由于物理触摸冲突，触发防长按安全释放")
                sendSafetyRelease()
                if (continuation.isActive) continuation.resume(false)
            }
        }, null)
    }

    suspend fun click(pair: Pair<Float, Float>, duration: Long = 50L) = click(pair.first, pair.second, duration)
    suspend fun click(point: Point, duration: Long = 50L) = click(point.x.toFloat(), point.y.toFloat(), duration)

    /**
     * 执行双击操作
     * @param interval 两次点击之间的间隔时间，通常 100ms-200ms 是双击的理想区间
     */
    suspend fun doubleClick(x: Float, y: Float, interval: Long = 150L): Boolean {
        // 执行第一次点击
        val firstClickSuccess = click(x, y, 50L)
        if (!firstClickSuccess) return false

        // 关键：等待一个短间隔，让系统识别为“双击”而不是两次独立的点击
        kotlinx.coroutines.delay(interval)

        // 执行第二次点击
        return click(x, y, 50L)
    }

    /**
     * 在屏幕上执行滑动/拖动（支持 Ease-Out 缓动及“踩刹车”防惯性飘移机制）
     * @param start 滑动起始坐标
     * @param end 滑动结束坐标
     * @param duration 滑动持续时间（毫秒），默认 500ms。
     * @param withBrake 是否在滑动结束后在终点自动轻触一下“踩刹车”打断惯性滚动，默认 true。
     */
    suspend fun swipe(start: Pair<Float, Float>, end: Pair<Float, Float>, duration: Long = 500L, withBrake: Boolean = true): Boolean {
        val success = swipeInternal(start, end, duration)
        if (success && withBrake) {
            // 刹车机制：滑动结束后在起点和终点的中点轻触一下，瞬间打断惯性滚动/Fling
            kotlinx.coroutines.delay(60L)
            val midX = (start.first + end.first) / 2f
            val midY = (start.second + end.second) / 2f
            click(midX, midY, 15L)
        }
        return success
    }

    private suspend fun swipeInternal(start: Pair<Float, Float>, end: Pair<Float, Float>, duration: Long): Boolean =
        suspendCancellableCoroutine { continuation ->

            val metrics = resources.displayMetrics
            val fStartX = if (start.first in 0f..1f) start.first * metrics.widthPixels else start.first
            val fStartY = if (start.second in 0f..1f) start.second * metrics.heightPixels else start.second
            val fEndX = if (end.first in 0f..1f) end.first * metrics.widthPixels else end.first
            val fEndY = if (end.second in 0f..1f) end.second * metrics.heightPixels else end.second

            val path = Path().apply {
                moveTo(fStartX, fStartY)
                lineTo(fEndX, fEndY)
            }

            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
                .build()

            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    android.util.Log.e("Automation", "滑动被取消: 可能是由于物理触摸冲突，触发防长按安全释放")
                    sendSafetyRelease()
                    if (continuation.isActive) continuation.resume(false)
                }
            }, null)
        }

    /**
     * 发送一个极短的安全释放手势（在 (0,0) 位置触发 10ms 点击），
     * 用于在手势被误触打断（onCancelled）时强行向系统注入 ACTION_UP，防止目标应用陷入持续长按状态。
     */
    private fun sendSafetyRelease() {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try {
                val path = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(0f, 0f)
                }
                val safetyGesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, 10L))
                    .build()
                dispatchGesture(safetyGesture, null, null)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, 100L) // 延迟发送，避开用户真实触摸落下的瞬间并发冲突
    }

    /**
     * 根据包名打开指定应用
     */
    fun openApp(packageName: String): Boolean {
        return try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                android.util.Log.d("Automation", "成功发起打开应用请求: $packageName")
                true
            } else {
                android.util.Log.e("Automation", "打开应用失败：未找到包名 $packageName 的启动意图（请确认该应用是否已安装）")
                false
            }
        } catch (e: Exception) {
            android.util.Log.e("Automation", "打开应用异常 ($packageName): ${e.message}", e)
            false
        }
    }

    /**
     * 根据包名关闭指定应用（通过无障碍服务打开系统应用详情页并自动点击“强行停止”）
     */
    suspend fun closeApp(packageName: String): Boolean {
        return try {
            // 1. 打开系统设置中的应用详情页
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)

            // 2. 等待设置页面打开
            kotlinx.coroutines.delay(1200L)

            // 3. 利用无障碍节点查找“强行停止”或“结束运行”按钮并点击
            val rootNode = rootInActiveWindow
            if (rootNode == null) {
                android.util.Log.e("Automation", "关闭应用失败：无法获取当前活动的无障碍窗口根节点")
                return false
            }

            val stopNode = findNodeByText(rootNode, "强行停止") ?: findNodeByText(rootNode, "结束运行")
            if (stopNode != null && stopNode.isClickable) {
                stopNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                android.util.Log.d("Automation", "已点击强行停止按钮")
                kotlinx.coroutines.delay(600L)

                // 4. 处理弹出的确认对话框（点击“确定”或再次“强行停止”）
                val confirmRoot = rootInActiveWindow
                if (confirmRoot != null) {
                    val confirmNode = findNodeByText(confirmRoot, "确定") ?: findNodeByText(confirmRoot, "强行停止")
                    confirmNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    android.util.Log.d("Automation", "已确认强行停止弹窗")
                }

                // 5. 关闭设置页并返回主页面/桌面
                kotlinx.coroutines.delay(600L)
                performGlobalAction(GLOBAL_ACTION_HOME)
                true
            } else {
                android.util.Log.w("Automation", "未找到可点击的强行停止按钮（可能应用已经处于关闭状态）")
                false
            }
        } catch (e: Exception) {
            android.util.Log.e("Automation", "关闭应用异常 ($packageName): ${e.message}", e)
            false
        }
    }

    /**
     * 递归遍历无障碍节点树，查找包含指定文本的节点。
     * 如果匹配的节点本身不可点击，会自动向上寻找其最近的、可点击的父节点返回。
     *
     * @param node 当前遍历的根节点
     * @param text 要搜索的目标文本
     * @return 匹配的目标节点或其可点击父节点，未找到返回 null
     */
    private fun findNodeByText(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if (node.text != null && node.text.toString().contains(text)) {
            if (node.isClickable) return node
            // 如果自身不可点击，尝试返回其可点击的父节点
            var parent = node.parent
            while (parent != null) {
                if (parent.isClickable) return parent
                parent = parent.parent
            }
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findNodeByText(child, text)
            if (found != null) return found
        }
        return null
    }

    /**
    * 模拟按下系统返回键
    * @return 执行指令是否成功
    */

    fun performBack(): Boolean {
        // GLOBAL_ACTION_BACK 是无障碍服务内置的全局动作常量
        val success = performGlobalAction(GLOBAL_ACTION_BACK)
        if (success) {
            android.util.Log.d("Automation", "执行系统返回操作成功")
        }
        return success
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 必须重写，但如果不处理系统事件可以留空
    }

    override fun onInterrupt() {
        instance = null
    }
}