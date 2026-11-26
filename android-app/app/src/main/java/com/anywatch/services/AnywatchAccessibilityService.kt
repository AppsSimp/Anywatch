package com.anywatch.services

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import com.anywatch.core.AccountSyncStep
import com.anywatch.core.AnywatchSettings
import com.anywatch.core.RemoteTriggerConfig
import com.anywatch.core.RemoteTriggerType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object RemoteKeyRecorder {
    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    private var listener: ((Int) -> Unit)? = null

    fun startRecording(onKeyCaptured: (Int) -> Unit) {
        listener = onKeyCaptured
        isRecording = true
    }

    fun stopRecording() {
        isRecording = false
        listener = null
    }

    internal fun dispatchCapturedKey(keyCode: Int): Boolean {
        if (!isRecording) return false
        listener?.invoke(keyCode)
        return true
    }
}

class AnywatchAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var settings: AnywatchSettings

    private var ignoredPackages: Set<String> = emptySet()

    // Remote key state machine
    private var pendingLongPressRunnable: Runnable? = null
    private var pendingDoubleTapRunnable: Runnable? = null
    private var lastTapTimeMs: Long = 0L
    private var lastTapKeyCode: Int = KeyEvent.KEYCODE_UNKNOWN
    private var longPressTriggered: Boolean = false
    private var sequenceFirstKeyTimeMs: Long = 0L
    private var awaitingSecondKey: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        settings = AnywatchSettings(applicationContext)
        refreshIgnoredPackages()
        Log.i(TAG, "AnywatchAccessibilityService connected")
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        pendingLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDoubleTapRunnable?.let { mainHandler.removeCallbacks(it) }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        // Required override; no-op
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        if (ev.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = ev.packageName?.toString() ?: return
        if (pkg.isBlank() || pkg in ignoredPackages) return
        lastForegroundPackage = pkg
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (RemoteKeyRecorder.isRecording) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                RemoteKeyRecorder.dispatchCapturedKey(event.keyCode)
            }
            return true
        }

        val config = settings.remoteTrigger.value
        if (!config.enabled) return super.onKeyEvent(event)

        return when (config.type) {
            RemoteTriggerType.SINGLE -> handleSingleKey(event, config)
            RemoteTriggerType.DOUBLE -> handleDoubleKey(event, config)
            RemoteTriggerType.LONG -> handleLongKey(event, config)
            RemoteTriggerType.SEQUENCE -> handleSequenceKey(event, config)
        }
    }

    private fun handleSingleKey(event: KeyEvent, config: RemoteTriggerConfig): Boolean {
        if (event.keyCode != config.keyCode1) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            triggerHandoffPicker()
        }
        return true
    }

    private fun handleDoubleKey(event: KeyEvent, config: RemoteTriggerConfig): Boolean {
        if (event.keyCode != config.keyCode1) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val now = SystemClock.uptimeMillis()
            if (lastTapKeyCode == event.keyCode && now - lastTapTimeMs <= DOUBLE_TAP_WINDOW_MS) {
                pendingDoubleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                lastTapTimeMs = 0L
                triggerHandoffPicker()
                return true
            } else {
                lastTapKeyCode = event.keyCode
                lastTapTimeMs = now
            }
        }
        return false
    }

    private fun handleLongKey(event: KeyEvent, config: RemoteTriggerConfig): Boolean {
        if (event.keyCode != config.keyCode1) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    longPressTriggered = false
                    pendingLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                    val runnable = Runnable {
                        longPressTriggered = true
                        triggerHandoffPicker()
                    }
                    pendingLongPressRunnable = runnable
                    mainHandler.postDelayed(runnable, config.longPressMs.coerceAtLeast(300L))
                }
                return longPressTriggered
            }
            KeyEvent.ACTION_UP -> {
                pendingLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingLongPressRunnable = null
                val consumed = longPressTriggered
                longPressTriggered = false
                return consumed
            }
        }
        return false
    }

    private fun handleSequenceKey(event: KeyEvent, config: RemoteTriggerConfig): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        val now = SystemClock.uptimeMillis()

        if (awaitingSecondKey && now - sequenceFirstKeyTimeMs <= SEQUENCE_WINDOW_MS) {
            if (event.keyCode == config.keyCode2) {
                awaitingSecondKey = false
                triggerHandoffPicker()
                return true
            }
        }

        if (event.keyCode == config.keyCode1) {
            awaitingSecondKey = true
            sequenceFirstKeyTimeMs = now
            return false
        }

        awaitingSecondKey = false
        return false
    }

    private fun triggerHandoffPicker() {
        AnywatchForegroundService.openDevicePicker(applicationContext)
    }

    fun executeAccountSyncSteps(targetPackage: String, steps: List<AccountSyncStep>) {
        serviceScope.launch {
            for (step in steps) {
                when (step.action) {
                    "launch_app" -> {
                        launchPackage(targetPackage)
                        delay(400L)
                    }
                    "delay" -> {
                        delay(step.delay_ms ?: 500L)
                    }
                    "wait_for_text" -> {
                        val text = step.value ?: step.target_text ?: continue
                        val timeout = step.timeout_ms ?: 4000L
                        waitForNodeWithText(text, timeout)
                    }
                    "click_text" -> {
                        val text = step.target_text ?: step.value ?: continue
                        clickNodeWithText(text, clickChild = false)
                    }
                    "click_first_child" -> {
                        val text = step.target_text ?: step.value ?: continue
                        clickNodeWithText(text, clickChild = true)
                    }
                }
            }
        }
    }

    private fun launchPackage(packageName: String) {
        val pm = packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        runCatching { startActivity(intent) }
    }

    private suspend fun waitForNodeWithText(text: String, timeoutMs: Long): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val root = rootInActiveWindow
            if (root != null) {
                val matches = root.findAccessibilityNodeInfosByText(text)
                if (!matches.isNullOrEmpty()) {
                    return matches.firstOrNull()
                }
            }
            delay(200L)
        }
        return null
    }

    private fun clickNodeWithText(text: String, clickChild: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(text) ?: return false
        for (node in matches) {
            if (clickChild) {
                // Search for a clickable sibling/child in the container
                val parent = node.parent
                if (parent != null) {
                    for (i in 0 until parent.childCount) {
                        val child = parent.getChild(i) ?: continue
                        if (child != node && child.isClickable) {
                            if (child.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                        }
                        findFirstClickableDescendant(child)?.let { clickable ->
                            if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                        }
                    }
                }
            }
            if (performClickUpHierarchy(node)) return true
        }
        return false
    }

    private fun findFirstClickableDescendant(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstClickableDescendant(child)
            if (found != null) return found
        }
        return null
    }

    private fun performClickUpHierarchy(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    private fun refreshIgnoredPackages() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val imePackages = imm?.enabledInputMethodList?.map { it.packageName }.orEmpty()
        ignoredPackages = buildSet {
            add("com.android.systemui")
            add(packageName)
            addAll(imePackages)
        }
    }

    companion object {
        private const val TAG = "AnywatchAccessibility"
        private const val DOUBLE_TAP_WINDOW_MS = 400L
        private const val SEQUENCE_WINDOW_MS = 1500L

        @Volatile
        var instance: AnywatchAccessibilityService? = null
            private set

        @Volatile
        var lastForegroundPackage: String? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return false
            val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            return enabledServices.any {
                it.resolveInfo.serviceInfo.packageName == context.packageName &&
                    it.resolveInfo.serviceInfo.name == AnywatchAccessibilityService::class.java.name
            }
        }
    }
}
