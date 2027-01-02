package com.tokalot.app

import android.Manifest
import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Floats a small waveform button above the keyboard whenever the keyboard is open on an
 * editable (non-password) field in any app. Tap to start/stop, long-press to cancel,
 * tap again while it's transcribing to cancel that too (the recording stays in history),
 * drag to move (the spot is remembered). Drag it into the red zone at the top of the screen
 * to dismiss it; it comes back the next time an input field is focused or the keyboard
 * reopens. If the field or keyboard closes while you talk,
 * recording continues; when you stop, the text goes into the focused field (with no keyboard showing,
 * not in the apps on Settings' clipboard-only list), or to the clipboard if there isn't one.
 * Does nothing (no mic, no model in memory, no network) until you tap.
 */
class OfflineFlowService : AccessibilityService() {

    companion object {
        @Volatile var instance: OfflineFlowService? = null
        /** When Android last started the service (elapsed realtime), and when a keyboard was last seen; for Settings. */
        @Volatile var connectedAt = 0L
        @Volatile var lastKeyboardAt = 0L
        private const val IDLE_ALPHA = 0.76f // resting opacity: just enough to recede; colour (not transparency) does most of the quieting
        private val IDLE_BAR = Color.parseColor("#AEAEB2") // soft grey bars while resting
        private val BUBBLE_TEXT = Color.parseColor("#E2E2E6") // undo / copied hint text, a touch softer than white
        /** Screen-reader actions for the flick menu's choices, in [FlickLayout.MENU]. */
        private val FLICK_IDS = listOf(R.id.flick_note, R.id.flick_reminder, R.id.flick_list, R.id.flick_float)
        private const val PAD_DP = 8        // margin inside the window around the square, for its shadow
        private const val MIN_SAMPLES = Recorder.SAMPLE_RATE / 2 // half a second
        private const val SIDE_ARM_DP = 64 // how far sideways the button is slid to switch a recording to on-device
        private const val AUTO_STOP_MS = 30_000L
        private const val CANCEL_SHOW_MS = 7000L // the cancel X only appears once transcribing has taken this long
        private const val LEARN_WATCH_MS = 120_000L // how long a dictation's text box is looked at again for corrections
        private const val LEARN_EVERY_MS = 1500L
        private const val LOOK_AGAIN = ButtonRules.LOOKS // re-checks (about 4.5 s) after an event while only half of keyboard and text box is found
        private const val AROUND = 64 // characters read either side of the cursor before typing
        /** Placeholders apps show in empty boxes, for apps that don't flag them as hints. */
        private val COMMON_PLACEHOLDERS = setOf(
            "message", "type a message", "text message", "write a message", "send a message",
            "rcs message", "sms message", "chat", "aa", "reply", "add a comment", "search",
        )
    }

    private enum class State { IDLE, STARTING, RECORDING, WORKING }

    private lateinit var wm: WindowManager
    private lateinit var dictation: Dictation
    private val recorder = Recorder()
    private val handler = Handler(Looper.getMainLooper())

    private var button: FrameLayout? = null
    private var bars: BarsView? = null
    private var cancelIcon: ImageView? = null
    // "Slide up to cancel" guide shown above the button while recording (square style only).
    private var track: CancelTrackView? = null
    private var trackParams: WindowManager.LayoutParams? = null
    private var trackAttached = false
    private val trackTravel get() = dp(96)          // how far the button slides to reach the X
    private var buttonBg: ButtonDisc? = null
    private var params: WindowManager.LayoutParams? = null
    private var attached = false
    private var touching = false // don't snap the button back while a finger is on it
    private var dismissed = false // dragged into the top zone; stay hidden until the next field
    private var inDropZone = false
    private var dropZone: FrameLayout? = null
    private var dropIcon: FrameLayout? = null
    private var zoneAttached = false
    private var state = State.IDLE
    private var targetApp: String? = null // app you were in when you tapped the mic
    private var pendingStop = false       // released (hold mode) before the mic finished starting
    private var onDevice = false          // slid sideways while recording: this one is done on the phone
    private var pendingCancel = false
    private var autoStopped = false
    private var workingSince = 0L         // when transcribing began, to ignore a double-tap on "stop"
    private var preparing = false         // WORKING, but a long recording is still being put together (stopAndTranscribe)
    private var prepCancelled = false     // and a cancel came in meanwhile

    private val silenceCheck = object : Runnable {
        override fun run() {
            if (state != State.RECORDING) return
            val quietMs = System.currentTimeMillis() - recorder.lastVoiceAt
            if (quietMs > AUTO_STOP_MS) {
                autoStopped = true
                toast("Stopped after 30 s of silence")
                stopAndTranscribe()
            } else {
                handler.postDelayed(this, 1000)
            }
        }
    }

    private var bubble: View? = null
    private var bubbleAttached = false
    private val hideBubble = Runnable { removeBubble() }

    private val recheck = Runnable { updateButton() }

    // The window is the button body plus a margin on every side (for the shadow).
    private val winW get() = dp(2 * PAD_DP + 48)
    private val winH get() = dp(2 * PAD_DP + 48)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** The accent color with most of its saturation taken out (61% toward grey), for the resting button. */
    private fun washed(c: Int): Int {
        val grey = (0.3f * Color.red(c) + 0.59f * Color.green(c) + 0.11f * Color.blue(c))
        fun mix(v: Int) = (v + (grey - v) * 0.61f).toInt().coerceIn(0, 255)
        return Color.rgb(mix(Color.red(c)), mix(Color.green(c)), mix(Color.blue(c)))
    }

    override fun onServiceConnected() {
        instance = this
        connectedAt = SystemClock.elapsedRealtime()
        log("service started by Android; process up ${SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()} ms; " +
            "Tokalot ${Updater.currentVersion(this)}; Android ${Build.VERSION.RELEASE}; ${Build.MANUFACTURER} ${Build.MODEL}; " +
            "battery ${if (ServiceGuard.batteryUnrestricted(this)) "unrestricted" else "optimised"}")
        ServiceGuard.setWanted(this, true) // so an update that switches it off can be noticed
        ServiceGuard.cancelNote(this)
        ServiceGuard.schedule(this) // the periodic "is it still running?" check
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        dictation = Dictation(applicationContext)
        History.preload(this)
        buildButton()
        Sync.request(this) // picks up dictionary and snippet changes made on another device
        // The keyboard may already be up (the switch was just turned on, or the service restarted):
        // look now rather than wait for the next event.
        lookAgain = LOOK_AGAIN
        handler.postDelayed(recheck, 150)
        applyShortcut()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val type = event.eventType
        // The cursor moves on every letter typed: once the button is up there's nothing to look at.
        if (type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED && attached) return
        // With Tokalot's own keyboard in use the button never shows, so there is nothing to look for. Looking still asked
        // the other app about its text box on every tap, focus and letter typed, and waited for the answer on the main
        // thread, which the keyboard shares: a busy app (one just opening) held the keyboard up with it.
        if (state == State.IDLE && TokalotKeyboard.instance != null) {
            lookForUpdate()
            if (attached) { handler.removeCallbacks(recheck); handler.post(recheck) }
            return
        }
        countEvent(type)
        // Remember the text box the event came from. Some apps (web pages, newer-style screens) never say
        // which box has the keyboard when asked afterwards, which kept the button hidden until the keyboard
        // was closed and opened again; this box is the one to check then.
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED || type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        ) {
            event.source?.takeIf { it.isEditable && it.packageName != packageName }?.let { lastField = it }
        }
        // A new input field taking focus brings a dismissed button back.
        if (dismissed && type == AccessibilityEvent.TYPE_VIEW_FOCUSED &&
            event.source?.isEditable == true
        ) {
            dismissed = false
        }
        lookForUpdate()
        // Cursor moves come with every key on a hardware keyboard: they ask for one more look, not a new round.
        if (type != AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) lookAgain = LOOK_AGAIN
        // Debounce: keyboard open/close fires a burst of window events.
        handler.removeCallbacks(recheck)
        handler.postDelayed(recheck, 150)
    }

    private var lastUpdateLook = 0L

    /**
     * Looks for a new version now and then while the keyboard is in use (the check itself is limited to once
     * every few hours), so the update is already waiting on the Home page when the app is opened. Nothing pops up.
     */
    private fun lookForUpdate() {
        val now = System.currentTimeMillis()
        if (now - lastUpdateLook < 30 * 60 * 1000L) return
        lastUpdateLook = now
        val app = applicationContext
        Thread {
            runCatching {
                Updater.check(app) // quietly: the app shows the update on its Home page, nothing pops up
            }
        }.start()
    }

    override fun onInterrupt() {}

    // Android unbinds the service when it's switched off (an update or crash kills the process instead).
    override fun onUnbind(intent: Intent?): Boolean {
        log("service switched off (unbound)")
        ServiceGuard.setWanted(this, false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        NoteFloat.hostGone(this)
        if (instance != null) log("service destroyed")
        instance = null
        runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcut) }
        handler.removeCallbacksAndMessages(null)
        button?.animate()?.cancel()
        takeLive()?.cancel()
        endDraft()
        handler.removeCallbacks(learnLook)
        if (recorder.isRecording) recorder.stop()
        RecordingService.stop(this)
        detach()
        removeBubble()
        if (::dictation.isInitialized) dictation.shutdown()
        super.onDestroy()
    }

    // ---------- what the keyboard knows (Android 13+) ----------

    /**
     * The text box being edited, as the keyboard sees it, or null when there's none. On Android 13 and newer
     * Android tells the service when a text box starts and stops taking input (flagInputMethodEditor), the same
     * way it tells the keyboard. That's a second, more dependable answer to "is there a text box?" than asking
     * which view has input focus, which some apps answer late or not at all, and it names password boxes.
     */
    @Volatile private var editing: EditorInfo? = null

    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            editing = attribute
            handler.post {
                if (!restarting) log("text box taking input in ${attribute.packageName} (type 0x${Integer.toHexString(attribute.inputType)})")
                lookAgain = LOOK_AGAIN
                handler.removeCallbacks(recheck)
                handler.postDelayed(recheck, 150)
            }
        }

        override fun onFinishInput() {
            super.onFinishInput()
            editing = null
            handler.post {
                handler.removeCallbacks(recheck)
                handler.postDelayed(recheck, 150)
            }
        }
    }

    /** What the keyboard's view of the box says: a plain box (true), a password (false), or nothing known (null). */
    private fun editingPlainBox(): Boolean? {
        val e = editing ?: return null
        if (e.packageName == packageName) return null // Tokalot's own boxes are judged by ownAppInFront()
        return !ButtonRules.isPasswordType(e.inputType)
    }

    // ---------- the log (Settings › Setup › Mic button log) ----------

    private fun log(line: String) = MicLog.add(this, line)

    private val eventCounts = HashMap<Int, Int>()
    private fun countEvent(type: Int) { eventCounts[type] = (eventCounts[type] ?: 0) + 1 }

    /** The events since the last logged decision, briefly, then forgotten. */
    private fun eventNote(): String {
        if (eventCounts.isEmpty()) return ""
        val names = mapOf(
            AccessibilityEvent.TYPE_VIEW_FOCUSED to "focus", AccessibilityEvent.TYPE_VIEW_CLICKED to "tap",
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED to "cursor", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED to "window",
            AccessibilityEvent.TYPE_WINDOWS_CHANGED to "windows",
        )
        val note = eventCounts.entries.joinToString(" ") { (t, n) -> (names[t] ?: "0x${Integer.toHexString(t)}") + (if (n > 1) "×$n" else "") }
        eventCounts.clear()
        return " [$note]"
    }

    private var lastWhy: String? = null

    // ---------- overlay button ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun buildButton() {
        val bg = ButtonDisc(dp(PAD_DP).toFloat(), dp(1).toFloat(), dp(14).toFloat())
        val b = BarsView(this).apply {
            level = { recorder.level }
            // Resting: soft grey bars, the tall one a washed-out accent (full colour comes in when you use it).
            barColor = IDLE_BAR
            accentColor = washed(Prefs(this@OfflineFlowService).accent)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // the frame speaks for it
        }
        // Shown over the dimmed bars while transcribing, when a tap cancels.
        val x = ImageView(this).apply {
            setImageDrawable(this@OfflineFlowService.getDrawable(R.drawable.ic_close)?.mutate()?.apply { setTint(Color.WHITE) })
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val frame = FrameLayout(this).apply {
            background = bg
            alpha = IDLE_ALPHA
            addView(b, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
            addView(x, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            // For screen readers: one labelled, clickable button. Their "activate" arrives as a
            // click rather than a touch, so it is routed to the same tap action (start / stop /
            // cancel, whatever the hold-to-talk setting, since a screen reader can't hold).
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = describe(State.IDLE)
            setOnClickListener { onTap() }
        }
        frame.setOnTouchListener(DragTouch())
        // A screen reader can't flick: the same three choices as actions on the button.
        frame.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (state == State.IDLE && flickOn()) FlickLayout.MENU.forEachIndexed { i, c ->
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(FLICK_IDS[i],
                        if (c == FlickLayout.Choice.FLOAT) "Float a note" else "New ${c.label.lowercase()}"))
                }
            }
            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                val i = FLICK_IDS.indexOf(action)
                if (i in FlickLayout.MENU.indices && state == State.IDLE && flickOn()) { startFromMenu(FlickLayout.MENU[i]); return true }
                return super.performAccessibilityAction(host, action, args)
            }
        }
        button = frame
        bars = b
        cancelIcon = x
        buttonBg = bg
        track = CancelTrackView(this, dp(30).toFloat(), dp(14).toFloat()).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        params = overlayParams(winW, winH)
        buildDropZone()
    }

    /** Show the slide-to-cancel guide above the button (below it if the button is near the top). */
    private fun showTrack() {
        val t = track ?: return
        val p = params ?: return
        if (!attached) return
        val h = trackTravel + dp(26) // room for the X at full size plus its shadow, so it never gets clipped
        val centre = p.y + winH / 2
        t.up = centre - h >= dp(24)
        t.progress = 0f
        val tp = trackParams ?: overlayParams(winW, h).also {
            it.flags = it.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            trackParams = it
        }
        tp.width = winW; tp.height = h
        tp.x = p.x
        tp.y = if (t.up) centre - h else centre
        try {
            if (trackAttached) wm.updateViewLayout(t, tp)
            else { t.alpha = 0f; wm.addView(t, tp); trackAttached = true }
            t.animate().alpha(1f).setDuration(160).start()
        } catch (_: Exception) {}
    }

    private fun hideTrack() {
        if (!trackAttached) return
        try { wm.removeView(track) } catch (_: Exception) {}
        trackAttached = false
    }

    /** Red gradient with an X along the top edge. Fades in while you drag the button. */
    private fun buildDropZone() {
        val icon = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33FFFFFF"))
            }
            val x = ImageView(this@OfflineFlowService).apply {
                setImageDrawable(this@OfflineFlowService.getDrawable(R.drawable.ic_close)?.mutate()?.apply { setTint(Color.WHITE) })
            }
            addView(x, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        val zone = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#F2D93A3A"), Color.parseColor("#00D93A3A"))
            )
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS // drag-only decoration
            addView(icon, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(48)
            })
        }
        dropZone = zone
        dropIcon = icon
    }

    private val zoneHeight get() = dp(150)
    /** The button counts as "in the zone" once its centre is inside the red area. */
    private fun overZone(p: WindowManager.LayoutParams) = p.y + winH / 2 <= dp(110)

    private fun showDropZone(show: Boolean) {
        dropZone?.animate()?.alpha(if (show) 1f else 0f)?.setDuration(140)?.start()
        if (!show) {
            inDropZone = false
            dropIcon?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(100)?.start()
        }
    }

    private fun updateDropHover(p: WindowManager.LayoutParams) {
        val over = overZone(p)
        if (over == inDropZone) return
        inDropZone = over
        dropIcon?.animate()?.scaleX(if (over) 1.3f else 1f)?.scaleY(if (over) 1.3f else 1f)?.setDuration(100)?.start()
        if (over) Haptics.play(this, Haptics.Kind.TICK)
    }

    /** Hide the button until the next input field is focused (or the keyboard reopens). */
    private fun dismissButton() {
        dismissed = true
        showDropZone(false)
        Haptics.play(this, Haptics.Kind.CANCEL)
        detach()
    }

    /**
     * Tap mode:  tap = start/stop, drag = move; while recording, slide up to the X = cancel, long-press = cancel.
     *            Idle, with the flick menu on: hold still, then slide to Note, Reminder or List and let go.
     * Hold mode: hold = talk, release = finish, slide up to the X then release = cancel,
     *            move right away (before the hold kicks in) = drag.
     * Either mode, while recording: slide sideways = do this one on the phone (the button springs back).
     */
    private inner class DragTouch : View.OnTouchListener {
        private val slop = ViewConfiguration.get(this@OfflineFlowService).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var longPressed = false
        private var holding = false   // hold-to-talk recording in progress
        private var inCancelZone = false
        private var sliding = false   // square style, recording: sliding toward the cancel X
        private var slideP = 0f
        private var sideways = false  // recording: sliding left or right, to switch this one to on-device
        private var menuOpen = false  // flick menu: held without moving, now picking Note, Reminder or List
        private val longPress = Runnable {
            if (!dragging) {
                longPressed = true
                if (state == State.IDLE && flickOn() && !Prefs(this@OfflineFlowService).holdToTalk) {
                    menuOpen = openFlickMenu(hint = false)
                } else cancel()
            }
        }
        private val holdStart = Runnable {
            if (!dragging && state == State.IDLE && attached) {
                holding = true
                startRecording()
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val p = params ?: return false
            val holdMode = Prefs(this@OfflineFlowService).holdToTalk
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y
                    dragging = false; longPressed = false; holding = false; inCancelZone = false
                    sliding = false; slideP = 0f; sideways = false; sideNoted = false; menuOpen = false
                    inDropZone = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start() // a small press-in
                    if (holdMode && state == State.IDLE) handler.postDelayed(holdStart, 220)
                    else handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (menuOpen) { flickTo(dx, dy); return true }
                    val canSlide = holding || state == State.RECORDING
                    // The first move past the slop picks the direction: mostly sideways = on-device, else the cancel guide.
                    if (canSlide && !sliding && (sideways || (abs(dx) > slop && abs(dx) > abs(dy) * 1.2f))) {
                        if (!sideways) { sideways = true; handler.removeCallbacks(longPress) }
                        val reach = dp(SIDE_ARM_DP).toFloat()
                        p.x = startX + dx.coerceIn(-reach * 1.25f, reach * 1.25f).toInt()
                        p.y = startY
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                        if (abs(dx) >= reach && !onDevice) armOnDevice()
                    } else if (canSlide && (sliding || abs(dx) > slop || abs(dy) > slop)) {
                        // Square style while recording: the button only moves along the guide toward
                        // the X. Most of the way there and a release cancels.
                        if (!sliding) {
                            sliding = true
                            handler.removeCallbacks(longPress)
                            if (!trackAttached) showTrack()
                        }
                        val up = track?.up ?: true
                        val toward = if (up) -dy else dy
                        val pNew = (toward / trackTravel).coerceIn(0f, 1f)
                        if ((pNew >= CancelTrackView.ARM) != (slideP >= CancelTrackView.ARM))
                            Haptics.play(this@OfflineFlowService, Haptics.Kind.TICK)
                        slideP = pNew
                        track?.progress = pNew
                        p.x = startX
                        p.y = startY + ((if (up) -1 else 1) * pNew * trackTravel).toInt()
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                    } else if (holding) {
                        // Slide well away from the button to arm cancel; the button dims to show it.
                        val far = kotlin.math.hypot(dx, dy) > dp(90)
                        if (far != inCancelZone) {
                            inCancelZone = far
                            v.alpha = if (far) 0.35f else 1f
                            Haptics.play(this@OfflineFlowService, Haptics.Kind.TICK)
                        }
                    } else {
                        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                            dragging = true
                            handler.removeCallbacks(longPress)
                            handler.removeCallbacks(holdStart)
                            v.alpha = 1f
                            if (state == State.IDLE) showDropZone(true)
                        }
                        if (dragging) {
                            // Only an idle button can be thrown away; mid-recording it stays put.
                            val canDismiss = state == State.IDLE
                            p.x = startX + dx.toInt()
                            p.y = startY + dy.toInt()
                            clamp(p, allowTop = canDismiss)
                            try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                            if (canDismiss) updateDropHover(p)
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    touching = false
                    handler.removeCallbacks(longPress)
                    handler.removeCallbacks(holdStart)
                    when {
                        menuOpen -> {
                            menuOpen = false
                            val picked = flickMenu?.selected
                            closeFlickMenu()
                            picked?.let { startFromMenu(it) }
                        }
                        sideways -> {
                            p.x = startX; p.y = startY
                            try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                            if (holding) finishRecording()
                        }
                        sliding -> {
                            // Back to where it started, then cancel or carry on.
                            val armed = slideP >= CancelTrackView.ARM
                            p.x = startX; p.y = startY
                            try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                            track?.progress = 0f
                            when {
                                armed -> cancel()
                                holding -> finishRecording()
                            }
                        }
                        holding -> { v.alpha = 1f; if (inCancelZone) cancel() else finishRecording() }
                        dragging -> {
                            if (inDropZone && state == State.IDLE) {
                                handler.post { dismissButton() }
                            } else {
                                showDropZone(false)
                                clamp(p)
                                try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                                savePosition(p)
                                if (state == State.IDLE) v.alpha = IDLE_ALPHA
                            }
                        }
                        holdMode && state == State.IDLE -> toast("Hold the button to talk")
                        !longPressed -> onTap()
                    }
                    holding = false
                    releasePress(v) // after the action, so a state change's animation reset can't leave it half-scaled
                }
                MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    handler.removeCallbacks(longPress)
                    handler.removeCallbacks(holdStart)
                    if (dragging) showDropZone(false)
                    if (menuOpen) { menuOpen = false; closeFlickMenu() }
                    if (sliding || sideways) { p.x = startX; p.y = startY; try { wm.updateViewLayout(v, p) } catch (_: Exception) {}; track?.progress = 0f }
                    if (holding) finishRecording()
                    holding = false
                    releasePress(v)
                }
            }
            return true
        }

        /** Slid far enough sideways: this dictation skips the cloud speech service. */
        private fun armOnDevice() {
            if (!ModelManager.forDictation(this@OfflineFlowService)) {
                if (!sideNoted) {
                    sideNoted = true
                    toast(if (Prefs(this@OfflineFlowService).onDeviceAllowed) "Download an on-device model in Tokalot's settings first" else "The on-device model is turned off in Tokalot's settings")
                }
                return
            }
            onDevice = true
            takeLive()?.cancel() // stop sending pieces to the cloud while the rest is said
            Haptics.play(this@OfflineFlowService, Haptics.Kind.TICK)
            toast("On-device for this one")
        }
        private var sideNoted = false

        private fun releasePress(v: View) {
            v.animate().scaleX(1f).scaleY(1f).setDuration(180)
                .setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
        }
    }

    // ---------- flick menu (beta): hold the button, slide to Note, Reminder or List ----------

    private var flickMenu: FlickMenuView? = null
    private var flickAttached = false
    private var flickAnim: android.animation.Animator? = null

    /** Tap mode with voice notes on, and not switched off in Settings › Recording. */
    private fun flickOn(): Boolean = Prefs(this).let { it.notesBeta && it.flickMenu && !it.holdToTalk }

    /**
     * Puts the three choices around the button, turned away from any screen edge it's near. [hint]: the one-time pulse
     * that shows the menu exists. True if it's showing.
     */
    private fun openFlickMenu(hint: Boolean): Boolean {
        val p = params ?: return false
        if (!attached) return false
        val dm = resources.displayMetrics
        val v = flickMenu ?: FlickMenuView(this, Prefs(this).accent).also { flickMenu = it }
        flickAnim?.cancel()
        v.items = FlickLayout.layout(
            (p.x + winW / 2).toFloat(), (p.y + winH / 2).toFloat(), dm.widthPixels.toFloat(), dm.heightPixels.toFloat(),
            v.reach, v.itemR * 1.5f, dp(8).toFloat(), // the 1.5 leaves room for the label beyond each circle
            FlickLayout.MENU,
        )
        v.selected = null
        v.pulse = 0f
        try {
            if (!flickAttached) {
                val fp = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                fp.flags = fp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                fp.x = 0; fp.y = 0
                v.alpha = 0f
                wm.addView(v, fp)
                flickAttached = true
            }
            v.animate().alpha(1f).setDuration(if (hint) 260 else 120).start()
        } catch (_: Exception) { return false }
        if (!hint) Haptics.play(this, Haptics.Kind.TICK)
        return true
    }

    /** The finger moved [dx], [dy] from where it pressed: light the choice it points at. */
    private fun flickTo(dx: Float, dy: Float) {
        val v = flickMenu ?: return
        val pick = FlickLayout.pick(dx, dy, v.items, dp(30).toFloat())
        if (pick != v.selected) {
            v.selected = pick
            if (pick != null) Haptics.play(this, Haptics.Kind.TICK)
        }
    }

    private fun closeFlickMenu() {
        flickAnim?.cancel(); flickAnim = null
        val v = flickMenu ?: return
        if (!flickAttached) return
        flickAttached = false
        // Removed at once (not after a fade), so a quick press again can put it straight back.
        v.animate().cancel()
        try { wm.removeView(v) } catch (_: Exception) {}
    }

    /**
     * The first time the button shows after the update (with the menu on): the three choices fade in around it, pulse
     * twice and go, so people know it's there. Only ever once; holding the button brings the menu back any time.
     */
    private fun maybeShowFlickHint() {
        val prefs = Prefs(this)
        if (prefs.flickHintShown || !flickOn()) return
        handler.postDelayed({
            if (!attached || touching || state != State.IDLE || prefs.flickHintShown) return@postDelayed
            if (!openFlickMenu(hint = true)) return@postDelayed
            prefs.flickHintShown = true
            val v = flickMenu ?: return@postDelayed
            val reduce = android.provider.Settings.Global.getFloat(contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            flickAnim = android.animation.ValueAnimator.ofFloat(0f, 1f, 0f, 1f, 0f).apply {
                duration = if (reduce) 1 else 1600
                startDelay = 250
                addUpdateListener { v.pulse = it.animatedValue as Float }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        // Stays up a moment longer when motion is off, since nothing pulsed.
                        if (!cancelled) handler.postDelayed({ if (!touching) closeFlickMenu() }, if (reduce) 2000 else 500)
                    }
                })
                start()
            }
        }, 700)
    }

    /** Picked in the flick menu (or a screen reader's action): record that kind of note now, as the tile does. */
    private fun startFromMenu(c: FlickLayout.Choice) {
        if (state != State.IDLE) return
        // Float isn't a recording: it puts a note over the screen to read while recording elsewhere.
        if (c == FlickLayout.Choice.FLOAT) { NoteFloat.toggle(this); return }
        val mode = when (c) {
            FlickLayout.Choice.NOTE -> Manual.NOTE
            FlickLayout.Choice.REMINDER -> Manual.REMINDER
            FlickLayout.Choice.LIST -> Manual.LIST
            FlickLayout.Choice.FLOAT -> return
        }
        manual = mode
        startRecording()
        if (state == State.IDLE) { manual = null; return } // setup isn't finished; the app was opened instead
        targetApp = null // written in the plain style, not the app's
        updateButton()
        toast(when (c) {
            FlickLayout.Choice.NOTE -> "Voice note · tap to finish"
            FlickLayout.Choice.REMINDER -> "Reminder · say what and when, tap to finish"
            FlickLayout.Choice.LIST -> "Checklist · say the items, tap to finish"
            FlickLayout.Choice.FLOAT -> ""
        })
    }

    private fun overlayParams(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    /** The text box that has input focus, if there is one and it isn't a password box. */
    private fun focusedEditable(): AccessibilityNodeInfo? = (lookForBox() as? Found.Box)?.node

    private sealed class Found {
        class Box(val node: AccessibilityNodeInfo) : Found()
        object Password : Found()
        object None : Found()
        val kind get() = when (this) { is Box -> ButtonRules.Box.FIELD; Password -> ButtonRules.Box.PASSWORD; None -> ButtonRules.Box.NONE }
    }

    private fun lookForBox(): Found {
        // The "active" window is sometimes the keyboard itself, or briefly missing while it slides up,
        // so look through every app window for the field that has input focus.
        val roots = sequenceOf(rootInActiveWindow) + windows.asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.map { it.root }
        for (root in roots) {
            if (root == null || root.packageName == packageName) continue // not inside our own app
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: continue
            // A popup or second window can hold input focus on something that isn't a text box
            // while the text box sits in another window, so keep looking rather than stop here.
            if (node.isPassword) return Found.Password
            if (node.isEditable) return Found.Box(node)
            // Termux's terminal isn't a text box to Android, but it takes typed text like one (see [deliver]).
            if (AppContext.isTerminal(node.packageName?.toString())) return Found.Box(node)
        }
        // Nothing reported input focus. The box the last tap or focus came from still counts if it's
        // still on screen, focused and editable.
        val last = lastField ?: return Found.None
        if (!last.refresh() || !last.isFocused || !last.isEditable) {
            lastField = null
            return Found.None
        }
        return if (last.isPassword) Found.Password else Found.Box(last)
    }

    /**
     * The words on screen in the app being typed in, for the keyboard's "Read the conversation" (see
     * [ScreenWords]): what the app's windows show as text, without what is in text boxes (the user's own
     * typing) or password fields, at most [max] characters, the lowest on screen kept (the newest messages).
     * Returns null when there is nothing to read. Nothing is kept here.
     */
    fun screenText(max: Int): String? {
        val roots = (sequenceOf(runCatching { rootInActiveWindow }.getOrNull()) + runCatching { windows }.getOrDefault(emptyList()).asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.map { runCatching { it.root }.getOrNull() })
            .filterNotNull().filter { it.packageName != packageName }.distinctBy { it.windowId }.toList()
        val parts = ArrayList<String>()
        var nodes = 0
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (++nodes > 600 || depth > 40) return
            if (n.isPassword || n.isEditable) return
            if (n.isVisibleToUser) n.text?.toString()?.takeIf { it.isNotBlank() && it.length <= 2000 }?.let { parts += it }
            for (i in 0 until n.childCount) runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
        }
        for (r in roots) runCatching { walk(r, 0) }
        if (parts.isEmpty()) return null
        val sb = StringBuilder()
        for (p in parts.asReversed()) {
            if (sb.length + p.length + 1 > max) break
            sb.insert(0, p + "\n")
        }
        return sb.toString().ifBlank { null }
    }

    /** Tokalot's own screen is in front: its boxes have no use for the button. */
    private fun ownAppInFront(): Boolean {
        if (editing?.packageName == packageName) return true
        return runCatching { rootInActiveWindow?.packageName == packageName }.getOrDefault(false)
    }

    private var lastField: AccessibilityNodeInfo? = null // the text box the last focus, tap or cursor move came from

    private var lookAgain = 0 // re-checks left while only one of keyboard and text box has been found

    private fun updateButton() {
        try {
            updateButtonNow()
        } catch (e: Exception) {
            // Asking Android about another app's window can fail at any moment (the window just went away, the app is
            // stuck). That must never take the service down with it, which would leave no button at all: note it, look again.
            log("error while deciding: ${e.javaClass.simpleName} ${e.message?.take(100).orEmpty()}")
            lastWhy = null
            if (lookAgain > 0) {
                lookAgain--
                handler.removeCallbacks(recheck)
                handler.postDelayed(recheck, 500)
            }
        }
    }

    private fun updateButtonNow() {
        // Idle: only show when the keyboard is actually up on something that takes text (see ButtonRules).
        // Recording/transcribing: stay visible even if the field or keyboard closed.
        if (state == State.IDLE) {
            // Tokalot's own keyboard has the mic on its bar: the button would only be in the way.
            if (TokalotKeyboard.shown || TokalotKeyboard.instance != null) { detach(); return }
            val keyboard = keyboardTop() != null
            if (keyboard) lastKeyboardAt = SystemClock.elapsedRealtime()
            if (!keyboard) dismissed = false // keyboard closed: forget
            val found = lookForBox()
            val d = ButtonRules.decide(keyboard, found.kind, editingPlainBox(), ownAppInFront(), dismissed, lookAgain)
            // Each change of mind goes in the log once, with the events that led to it. The looks in a round all share one line.
            if (d.why != lastWhy) {
                lastWhy = d.why
                log(d.why + eventNote())
            }
            if (d.again) {
                // Half there: the keyboard is up but no text box was found, or a text box is selected but the
                // keyboard isn't listed yet. Either one can be reported a moment after the event that announced
                // it, with no further event, which left the button hidden until the keyboard was closed and
                // opened again. Look again a few times before giving up.
                lookAgain--
                handler.removeCallbacks(recheck)
                handler.postDelayed(recheck, d.delayMs)
            }
            if (!d.show) {
                detach()
                return
            }
        }
        if (touching) return
        val p = params ?: return
        val (tx, ty) = targetPosition()
        if (!attached) {
            p.x = tx; p.y = ty
            button?.alpha = 0f
            button?.scaleX = 1f; button?.scaleY = 1f // never come back mid-press
            try {
                // The drop zone goes in first (invisible) so it sits underneath the button.
                if (!zoneAttached) {
                    val zp = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, zoneHeight)
                    zp.flags = zp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    zp.x = 0; zp.y = 0
                    dropZone?.alpha = 0f
                    wm.addView(dropZone, zp)
                    zoneAttached = true
                }
                wm.addView(button, params)
                attached = true
            } catch (e: Exception) {
                // The window couldn't be added (Android hasn't finished connecting the service, or has quietly dropped it).
                // Try again shortly rather than wait for the next event, and say so in the log.
                log("couldn't put the button on screen: ${e.javaClass.simpleName} ${e.message?.take(100).orEmpty()}")
                lastWhy = null
                if (lookAgain > 0) {
                    lookAgain--
                    handler.removeCallbacks(recheck)
                    handler.postDelayed(recheck, 500)
                }
                return
            }
            log("button shown")
            maybeShowFlickHint()
            button?.animate()?.alpha(if (state == State.IDLE) IDLE_ALPHA else 1f)?.setDuration(140)?.start()
            return
        }
        if (tx != p.x || ty != p.y) {
            // The spot changes when the screen turns, the keyboard changes height, or the position was reset in the app.
            p.x = tx; p.y = ty
            try { wm.updateViewLayout(button, p) } catch (_: Exception) {}
            if (state == State.RECORDING) showTrack() // keep the cancel guide with the button
        }
    }

    private fun keyboardTop(): Int? {
        val kb = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        val r = Rect()
        kb.getBoundsInScreen(r)
        return if (r.height() > 0) r.top else null
    }

    // The button stays where it was last dragged to; upright and sideways each keep their own spot ("px"/"py"
    // and "lx"/"ly"). Dropped above the keyboard, the spot is on the screen, but a taller keyboard (numbers,
    // emoji, a toolbar) never covers it: the button sits just above that keyboard until it shrinks again.
    // Dropped onto the keyboard, the spot is on the keyboard ("pk"/"lk": how far below its top edge), so it
    // stays at the same place on the keys however tall the keyboard is.
    private fun overlayPrefs() = getSharedPreferences("overlay", Context.MODE_PRIVATE)
    private fun sideways() = resources.displayMetrics.let { it.widthPixels > it.heightPixels }

    private fun targetPosition(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val sp = overlayPrefs()
        val (kx, ky) = if (sideways()) "lx" to "ly" else "px" to "py"
        val kk = if (sideways()) "lk" else "pk"
        val maxX = dm.widthPixels - winW
        val maxY = dm.heightPixels - winH
        if (sp.contains(kx) && sp.contains(ky)) {
            var y = sp.safeInt(ky, 0)
            val top = keyboardTop()
            if (top != null) {
                y = when {
                    sp.contains(kk) -> top + sp.safeInt(kk, 0)           // on the keyboard: same place on it
                    top > dm.heightPixels / 3 -> minOf(y, top - winH)    // above it: never under a taller one
                    else -> y                                            // a keyboard filling the screen: leave it
                }
            }
            return sp.safeInt(kx, 0).coerceIn(0, maxX) to y.coerceIn(dp(24), maxY)
        }
        // No spot yet: the right edge, just above the keyboard. Measured once, then kept. ("x" and "above"
        // are where earlier versions kept a position that moved with the keyboard.)
        val x = sp.safeInt("x", dm.widthPixels - winW - dp(12 - PAD_DP)).coerceIn(0, maxX)
        val middle = x to (dm.heightPixels * 55 / 100).coerceIn(dp(24), maxY)
        // A keyboard that fills the screen (sideways) leaves no "above": use the middle, and don't keep it.
        val top = keyboardTop()?.takeIf { it > dm.heightPixels / 3 } ?: return middle
        val y = (top - winH - sp.safeInt("above", dp(8 - PAD_DP))).coerceIn(dp(24), maxY)
        // Keyboards slide up and then often add a row. Keep the spot only once the same height is seen twice.
        if (top == settledTop) sp.edit().putInt(kx, x).putInt(ky, y).apply()
        settledTop = top
        return x to y
    }

    private var settledTop = -1 // the keyboard's top edge at the last look, while no spot is saved yet

    /** The screen turned: move to that orientation's spot without waiting for an accessibility event. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        settledTop = -1
        handler.removeCallbacks(recheck)
        handler.postDelayed(recheck, 300)
    }

    private fun clamp(p: WindowManager.LayoutParams, allowTop: Boolean = false) {
        val dm = resources.displayMetrics
        p.x = p.x.coerceIn(0, dm.widthPixels - winW)
        p.y = p.y.coerceIn(if (allowTop) 0 else dp(24), dm.heightPixels - winH)
    }

    private fun savePosition(p: WindowManager.LayoutParams) {
        val (kx, ky) = if (sideways()) "lx" to "ly" else "px" to "py"
        val kk = if (sideways()) "lk" else "pk"
        val e = overlayPrefs().edit().putInt(kx, p.x).putInt(ky, p.y)
        // Dropped with its middle over the keyboard: keep it at that place on the keyboard.
        val top = keyboardTop()
        if (top != null && p.y + winH / 2 > top) e.putInt(kk, p.y - top) else e.remove(kk)
        e.apply()
    }

    private fun detach() {
        touching = false
        hideTrack()
        closeFlickMenu()
        if (attached) {
            try { wm.removeView(button) } catch (_: Exception) {}
            attached = false
            log("button hidden")
        }
        if (zoneAttached) {
            try { wm.removeView(dropZone) } catch (_: Exception) {}
            zoneAttached = false
        }
    }

    /** What a screen reader says for the button: the action a tap would take right now. */
    private fun describe(s: State) = when (s) {
        State.IDLE -> "Start dictation"
        State.STARTING, State.RECORDING -> "Stop and transcribe"
        State.WORKING -> "Transcribing"
    }

    /** Transcribing is taking a while: an X over the dimmed ripple shows that a tap now cancels. */
    private val showCancel = Runnable {
        if (state == State.WORKING) {
            cancelIcon?.visibility = View.VISIBLE
            bars?.alpha = 0.35f
            button?.contentDescription = "Cancel transcription"
        }
    }

    private fun setState(s: State) {
        state = s
        if (s == State.IDLE) { manual = null; endDraft() }
        button?.contentDescription = describe(s)
        // A normal transcription takes a second or two; only offer to cancel when it drags on.
        handler.removeCallbacks(showCancel)
        cancelIcon?.visibility = View.GONE
        bars?.alpha = 1f
        if (s == State.WORKING) handler.postDelayed(showCancel, CANCEL_SHOW_MS)
        else { handler.removeCallbacks(ringTick); buttonBg?.progress = -1f }
        buttonBg?.active = s != State.IDLE
        button?.animate()?.cancel()
        button?.alpha = if (s == State.IDLE) IDLE_ALPHA else 1f
        // Keep the screen awake from tap to finished text, so it can't sleep mid-sentence.
        params?.let { p ->
            val keepOn = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            p.flags = if (s == State.IDLE) p.flags and keepOn.inv() else p.flags or keepOn
            if (attached) try { wm.updateViewLayout(button, p) } catch (_: Exception) {}
        }
        // Resting: soft grey with a washed-out accent bar, so it sits quietly but is still easy to find.
        // Listening: bars in full accent color (amber by default). Transcribing: white ripple.
        val accent = Prefs(this).accent
        val listening = s == State.STARTING || s == State.RECORDING
        bars?.barColor = when {
            listening -> accent
            s == State.WORKING -> Color.WHITE
            else -> IDLE_BAR
        }
        bars?.accentColor = when (s) {
            State.WORKING -> null
            State.IDLE -> washed(accent)
            else -> accent
        }
        if (s == State.RECORDING) showTrack() else hideTrack()
        bars?.mode = when (s) {
            State.IDLE, State.STARTING -> BarsView.Mode.IDLE
            State.RECORDING -> BarsView.Mode.LISTENING
            State.WORKING -> BarsView.Mode.WORKING
        }
    }

    // ---------- starting by hand: Quick Settings tiles and the accessibility shortcut ----------

    /** NOTE, REMINDER and LIST all make a voice note; the last two set it up as a reminder or a checklist. */
    enum class Manual { DICTATE, NOTE, REMINDER, LIST;
        val isNote get() = this != DICTATE
        val kind get() = when (this) { REMINDER -> Plans.Kind.REMINDER; LIST -> Plans.Kind.LIST; else -> null }
    }

    /** How the recording in progress was started when it wasn't the button: by a tile or the shortcut. */
    private var manual: Manual? = null

    /**
     * Starts a dictation with no text box needed (a Quick Settings tile, or the accessibility shortcut).
     * DICTATE types into the selected text box, and copies the text if there isn't one; NOTE saves it
     * to Notes and copies it. The button shows wherever it was last put, and a tap on it finishes. Called again
     * while recording, it finishes too, so a second tap on the tile stops.
     */
    fun startByHand(mode: Manual) {
        handler.post {
            when (state) {
                State.RECORDING -> { stopAndTranscribe(); return@post }
                State.STARTING -> { pendingStop = true; return@post }
                State.WORKING -> return@post
                State.IDLE -> {}
            }
            // Close the notification shade first, so the button and the app underneath can be seen
            // and the app's text box (if any) is the one in front when the recording starts.
            if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            handler.postDelayed({
                if (state != State.IDLE) return@postDelayed
                manual = mode
                startRecording()
                if (state == State.IDLE) { manual = null; return@postDelayed } // setup isn't finished; the app was opened instead
                if (mode.isNote) targetApp = null    // a note is written in the plain style, not the app's
                updateButton()
            }, 300)
        }
    }

    private val shortcut = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            when (Prefs(this@OfflineFlowService).shortcutAction) {
                "dictate" -> startByHand(Manual.DICTATE)
                "note" -> startByHand(Manual.NOTE)
                else -> toast("Pick what this shortcut does in Tokalot › Settings › Recording & look")
            }
        }
    }

    /**
     * Listens for Android's accessibility shortcut (holding both volume keys, or the accessibility button or
     * gesture), Android 11 and newer. The service asks for it in res/xml-v30/accessibility_config.xml: Android
     * only reads that from there, and without it the shortcut switches Tokalot off and on instead of reaching
     * here. Which gesture runs it is picked in Android's own Settings › Accessibility › Tokalot.
     */
    private fun applyShortcut() {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching { accessibilityButtonController.registerAccessibilityButtonCallback(shortcut) }
    }

    /**
     * A finished voice note: kept on the Notes page and on the clipboard. [offerTyping]: it was a note because it
     * started with a note phrase while a text box was open, so a tap types it there instead (and drops the note),
     * in case the phrase was just how the sentence began.
     */
    private fun saveNote(text: String, offerTyping: Boolean = false, kind: Plans.Kind? = null, askAi: Boolean = false, said: String? = null) {
        // A reminder or a list is worked out on the phone at once, so its alarm is set straight away; the AI then tidies
        // it in the background (see Reminders.refine).
        val made = kind?.let { Plans.local(it, text, java.time.ZonedDateTime.now()) }
        val id = runCatching { Notes.add(this, made?.text?.ifEmpty { null } ?: text, plan = made?.plan) }.getOrNull()
        copyToClipboard(text)
        if (id != null && askAi) Reminders.refine(this, id, text, kind, made) { label -> runCatching { toast(label) } }
        val saved = made?.let { Reminders.savedLabel(it) } ?: "Saved to Notes"
        if (offerTyping) {
            showBubble("$saved · tap to type it here instead", 6000) {
                id?.let { runCatching { Notes.delete(this, it) } }
                // "Remind me at 6 to call you" was meant for the text box: typed with its start phrase, as said.
                deliver(said ?: text)
            }
            return
        }
        if (id == null) { toast("Couldn't save to Notes · copied"); return }
        showBubble("$saved · copied") {
            startActivity(
                Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.Tab.NOTES.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
    }

    // ---------- result bubble ("hint") ----------

    /** Small graphite label near the button (e.g. "Copied ✓ …"). */
    private fun showBubble(label: String, durationMs: Long = 4000, onClick: () -> Unit) {
        removeBubble()
        val dm = resources.displayMetrics
        val tv = TextView(this).apply {
            text = label.replace('\n', ' ')
            setTextColor(BUBBLE_TEXT)
            textSize = 13f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = bubbleBackground()
            maxWidth = dm.widthPixels - dp(24)
            setOnClickListener { removeBubble(); onClick() }
        }
        attachBubble(tv, durationMs)
    }

    /** Same graphite as the resting button, slightly rounded corners and a faint rim, so it reads as part of it. */
    /** Just the undo arrow in a small graphite rounded square. */
    private fun showUndoChip(durationMs: Long) {
        removeBubble()
        val iv = ImageView(this).apply {
            setImageDrawable(this@OfflineFlowService.getDrawable(R.drawable.ic_undo)?.mutate()?.apply { setTint(BUBBLE_TEXT) })
            background = bubbleBackground()
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "Undo the dictation"
            setOnClickListener { removeBubble(); undoInsert() }
        }
        attachBubble(FrameLayout(this).apply {
            // 36dp to look at; the frame keeps it a comfortable size to tap
            addView(iv, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            minimumWidth = winW; minimumHeight = dp(44) // as wide as the button window, so it sits centred over it
        }, durationMs)
    }

    private fun bubbleBackground() = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.parseColor("#E6505055"), Color.parseColor("#E6333336"))
    ).apply {
        cornerRadius = dp(8).toFloat()
        setStroke(dp(1), Color.parseColor("#1FFFFFFF"))
    }

    /**
     * The same pill with two separately tappable halves: the undo arrow and "My wording", which swaps the
     * AI's polished text for the user's own words. Shown when "Polish my wording" is on.
     */
    private fun showSwapBubble(plain: String, entryId: Long?, durationMs: Long) {
        removeBubble()
        fun part(label: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
            text = label
            setTextColor(BUBBLE_TEXT)
            textSize = 13f
            maxLines = 1
            gravity = Gravity.CENTER
            minHeight = dp(40)
            minWidth = dp(56)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            contentDescription = desc
            setOnClickListener { removeBubble(); onClick() }
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bubbleBackground()
            addView(ImageView(this@OfflineFlowService).apply {
                setImageDrawable(this@OfflineFlowService.getDrawable(R.drawable.ic_undo)?.mutate()?.apply { setTint(BUBBLE_TEXT) })
                setPadding(dp(12), dp(10), dp(10), dp(10))
                contentDescription = "Undo the dictation"
                setOnClickListener { removeBubble(); undoInsert() }
            }, LinearLayout.LayoutParams(dp(42), dp(40)))
            addView(View(this@OfflineFlowService).apply {
                setBackgroundColor(Color.parseColor("#26FFFFFF"))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(1), dp(18)))
            addView(part("My wording", "Use my own wording") { useMyWording(plain, entryId) })
        }
        attachBubble(pill, durationMs)
    }

    private fun attachBubble(view: View, durationMs: Long) {
        val dm = resources.displayMetrics
        val bp = params ?: return
        val p = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        // Line the bubble up with whichever side of the screen the button is on.
        if (bp.x + winW / 2 > dm.widthPixels / 2) {
            p.gravity = Gravity.TOP or Gravity.END
            p.x = dm.widthPixels - bp.x - winW
        } else {
            p.gravity = Gravity.TOP or Gravity.START
            p.x = bp.x
        }
        p.y = if (bp.y > dp(90)) bp.y - dp(56) else bp.y + winH + dp(8)
        try {
            wm.addView(view, p)
            bubble = view
            bubbleAttached = true
            handler.postDelayed(hideBubble, durationMs)
        } catch (_: Exception) {}
    }

    private fun removeBubble() {
        handler.removeCallbacks(hideBubble)
        if (bubbleAttached) {
            try { wm.removeView(bubble) } catch (_: Exception) {}
            bubbleAttached = false
        }
        bubble = null
    }

    // ---------- dictation flow ----------

    private fun onTap() {
        when (state) {
            State.IDLE -> startRecording()
            State.RECORDING -> stopAndTranscribe()
            // A tap cancels once the X is showing (the callback in stopAndTranscribe() does the rest).
            // Before that it does nothing, so a double-tap on "stop" can't cancel. A long press cancels at any time.
            State.WORKING -> if (SystemClock.elapsedRealtime() - workingSince > CANCEL_SHOW_MS) cancel()
            State.STARTING -> {}
        }
    }

    /** Hold mode release: stop now, or as soon as the mic has actually started. */
    private fun finishRecording() {
        when (state) {
            State.RECORDING -> stopAndTranscribe()
            State.STARTING -> pendingStop = true
            else -> {}
        }
    }

    /** Tokalot's keyboard opened or closed. */
    fun keyboardChanged() {
        handler.post { updateButton() }
    }

    fun stopFromNotification() {
        handler.post { if (state == State.RECORDING) stopAndTranscribe() }
    }

    private fun startRecording() {
        val prefs = Prefs(this)
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val sttOk = prefs.cloudSttReady || ModelManager.forDictation(this)
        if (!micOk || !sttOk) {
            Haptics.play(this, Haptics.Kind.ERROR)
            toast("Finish setup in the Tokalot app first")
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        removeBubble()
        stopWatching(learn = true) // a correction made before this dictation still counts (its note stays up)
        lastInsert = null
        targetApp = rootInActiveWindow?.packageName?.toString()?.takeIf { it != packageName }
        pendingStop = false; pendingCancel = false; autoStopped = false; onDevice = false
        dictation.warmUp() // open connections to the providers while you talk
        setState(State.STARTING)
        // Start the mic foreground service first, then open the mic once Android confirms it.
        var began = false
        // Settings › Recording › Microphone: a connected Bluetooth headset's mic first, for notes (or everything).
        val headset = prefs.headsetMic && (manual?.isNote == true || prefs.headsetMicAll) && HeadsetMic.find(this) != null
        val open = open@{ mic: android.media.AudioDeviceInfo? ->
            if (state != State.STARTING) { HeadsetMic.release(this); return@open }
            run {
                recorder.onFull = {
                    handler.post {
                        if (state == State.RECORDING) {
                            toast("Reached 5 minutes. Transcribing…")
                            stopAndTranscribe()
                        }
                    }
                }
                recorder.onLost = {
                    handler.post {
                        if (state == State.RECORDING) {
                            toast("The microphone stopped. Transcribing what was recorded…")
                            stopAndTranscribe()
                        }
                    }
                }
                recorder.cueSamples = if (prefs.sounds) Sounds.CUE_SAMPLES else 0
                if (recorder.start(mic) { HeadsetMic.release(this) }) {
                    if (mic != null) toast("Recording with ${mic.productName.toString().ifBlank { "the headset" }}")
                    else if (headset) toast("Couldn't reach the headset mic. Using the phone's.")
                    draftText = ""
                    captionOn = prefs.liveCaption
                    draft = LiveDraft(this, recorder, dictation.newLive()) { showCaption(it) }.also { it.start() }
                    setState(State.RECORDING)
                    Haptics.play(this, Haptics.Kind.START)
                    when {
                        pendingCancel -> cancel()
                        pendingStop -> stopAndTranscribe()
                        // Started by hand there's nothing to hold, so it works like tap mode.
                        prefs.autoStop && (!prefs.holdToTalk || manual != null) -> handler.postDelayed(silenceCheck, 1000)
                        else -> {}
                    }
                } else {
                    RecordingService.stop(this)
                    setState(State.IDLE)
                    Haptics.play(this, Haptics.Kind.ERROR)
                    toast("Couldn't open the microphone")
                    updateButton()
                }
            }
        }
        val begin = {
            if (!began && state == State.STARTING) {
                began = true
                if (headset) HeadsetMic.connect(this) { mic -> open(mic) } else open(null)
            }
        }
        RecordingService.onReady = { handler.post { begin() } }
        try {
            RecordingService.start(this)
        } catch (_: Exception) {
            RecordingService.onReady = null
            handler.post { begin() }
        }
        handler.postDelayed({ begin() }, 1000) // safety net if the service never reports back
    }

    // ---------- progress ring while transcribing ----------
    // An estimate, not a measurement: the services don't report how far along they are. The ring moves at the
    // pace it expects (speech-to-text, then cleanup), slows as it nears the end of each step so it never claims
    // to be finished early, and jumps on when a step really completes.
    // People move between Wi-Fi, good signal and bad, so the pace comes from the connection as it is now:
    //  - in a long dictation, from how long the pieces sent during this very recording took;
    //  - otherwise from what this kind of connection (Wi-Fi or mobile data) has been taking, scaled by a
    //    quick timing of the service made while the user was talking, against what that timing usually is.

    private var ringFrom = 0L          // when transcribing started
    private var ringStage1At = 0L      // when the speech step was seen to be done
    private var ringStt = 1f           // expected milliseconds for speech-to-text
    private var ringClean = 1f         // and for cleanup
    private var ringRate = 6f
    private var ringShown = 0f
    private val ringTick = object : Runnable {
        override fun run() {
            if (state != State.WORKING) return
            val now = SystemClock.elapsedRealtime()
            val stage = dictation.stage
            if (stage >= 1 && ringStage1At == 0L) {
                ringStage1At = now
                ringClean = (ringRate * dictation.stageChars).coerceAtLeast(500f) // the real length is known now
            }
            fun ease(x: Float) = 1f - kotlin.math.exp(-1.8f * x)
            val share = ringStt / (ringStt + ringClean)
            val target = when (stage) {
                0 -> share * ease((now - ringFrom) / ringStt)
                1 -> share + (1f - share) * ease((now - ringStage1At) / ringClean)
                else -> 1f
            } * 0.97f
            ringShown = maxOf(ringShown, ringShown + (target - ringShown) * 0.2f) // smooth, and never backwards
            buttonBg?.progress = ringShown
            handler.postDelayed(this, 33)
        }
    }

    /**
     * audioSeconds: how much speech still has to be recognised (only the tail, when pieces were sent early).
     * pieceRate: what those pieces took, in milliseconds per second of audio (0 if there were none).
     */
    private fun startRing(audioSeconds: Float, pieceRate: Float) {
        val prefs = Prefs(this)
        val kind = Link.kind(this)
        val usual = prefs.rate("stt_$kind", if (kind == "cell") 300f else 150f)
        val ping = dictation.pingMs
        // How this moment compares with what this kind of connection usually is: 1 = the same.
        val now = when {
            pieceRate > 0f -> pieceRate / usual
            ping > 0 -> ping / prefs.rate("ping_$kind", ping.toFloat())
            else -> 1f
        }.coerceIn(0.6f, 5f)
        // Cleanup sends very little, so a slow link holds it up less than it holds up the audio.
        ringRate = prefs.rate("clean_$kind", 6f) * (1f + (now - 1f) * 0.5f)
        ringStt = ((if (pieceRate > 0f) pieceRate else usual * now) * audioSeconds.coerceAtLeast(3f)).coerceAtLeast(600f)
        ringClean = (ringRate * audioSeconds * 13f).coerceAtLeast(500f) // about 13 characters a second of speech
        ringFrom = SystemClock.elapsedRealtime()
        ringStage1At = 0L
        ringShown = 0f
        buttonBg?.progress = 0f
        handler.removeCallbacks(ringTick)
        handler.post(ringTick)
    }

    /**
     * The words shown above the button while the user talks (see [LiveDraft]). Long dictations are also sent for
     * transcription at each pause ([LiveStt]), and the draft owns those pieces until the recording stops.
     */
    private var draft: LiveDraft? = null
    /** The last draft shown, kept after the dictation ends so a failed one can still hand it over. */
    private var draftText = ""

    /** Takes the pieces sent so far out of the recording loop; the caller either uses them or cancels them. */
    private fun takeLive(): LiveStt? = draft?.stopRecording()

    private fun endDraft() {
        draft?.close()
        draft = null
        removeCaption()
    }

    // The draft sits in a dark caption above (or below) the button, the same look as the undo bubble.
    // It can't be touched, so it never gets in the way of the app underneath.
    private var caption: TextView? = null
    private var captionParams: WindowManager.LayoutParams? = null

    /** Settings › Recording › "Caption above the floating mic", read when the recording starts. */
    private var captionOn = true

    private fun showCaption(text: String) {
        if (state != State.RECORDING && state != State.WORKING) return
        draftText = text // kept even with the caption off, so a dictation that fails can still hand it over
        if (text.isBlank() || !captionOn) return
        val bp = params ?: return
        if (!attached) return
        val dm = resources.displayMetrics
        val tv = caption ?: TextView(this).apply {
            setTextColor(BUBBLE_TEXT)
            textSize = 14f
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.START // the newest words stay in view
            background = bubbleBackground()
            setPadding(dp(14), dp(8), dp(14), dp(8))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tv.text = text
        val maxW = minOf(dm.widthPixels - dp(32), dp(320))
        tv.maxWidth = maxW
        tv.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val p = captionParams ?: overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT).also {
            it.flags = it.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            captionParams = it
        }
        if (bp.x + winW / 2 > dm.widthPixels / 2) {
            p.gravity = Gravity.TOP or Gravity.END
            p.x = maxOf(dp(16), dm.widthPixels - bp.x - winW)
        } else {
            p.gravity = Gravity.TOP or Gravity.START
            p.x = maxOf(dp(16), bp.x)
        }
        val above = bp.y - tv.measuredHeight - dp(4)
        p.y = if (above > dp(40)) above else bp.y + winH + dp(4)
        try {
            if (caption == null) { wm.addView(tv, p); caption = tv } else wm.updateViewLayout(tv, p)
        } catch (_: Exception) {}
    }

    private fun removeCaption() {
        caption?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        caption = null
    }

    /** The dictation couldn't finish: the rough draft, if there was one, is copied so it isn't lost. */
    private fun copyDraft(rough: String): Boolean {
        if (rough.isBlank()) return false
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Tokalot", rough))
        return true
    }

    private fun cancel() {
        if (state == State.STARTING) { pendingCancel = true; return }
        if (state == State.WORKING) { if (preparing) prepCancelled = true else dictation.cancel(); return }
        if (state != State.RECORDING) return
        takeLive()?.cancel()
        handler.removeCallbacks(silenceCheck)
        Haptics.play(this, Haptics.Kind.CANCEL)
        recorder.stop()
        RecordingService.stop(this)
        setState(State.IDLE)
        toast("Cancelled")
        updateButton()
    }

    private fun stopAndTranscribe() {
        val mode = manual // setState(IDLE) forgets it
        val early = takeLive()
        handler.removeCallbacks(silenceCheck)
        Haptics.play(this, Haptics.Kind.STOP)
        val voiceEnd = recorder.lastVoiceSample
        val speech = recorder.speechSamples
        val taken = recorder.stopMic()
        early?.lastVoice = voiceEnd
        RecordingService.stop(this)
        // After an auto-stop, drop the trailing 30 s of silence: less to upload, and Whisper
        // tends to invent words ("Thank you.") in long silences.
        val keep = if (autoStopped && voiceEnd > 0) (voiceEnd + Recorder.SAMPLE_RATE).coerceAtMost(taken.size) else taken.size
        val local = onDevice
        if (keep < Recorder.SAMPLE_RATE * 10) { transcribe(taken.audio(keep), speech, early, mode, local); return }
        // A long recording is put together off the main thread (up to ~19 MB), so the button doesn't freeze meanwhile.
        setState(State.WORKING)
        workingSince = SystemClock.elapsedRealtime()
        preparing = true
        prepCancelled = false
        Thread {
            val audio = taken.audio(keep)
            handler.post {
                preparing = false
                if (state != State.WORKING) { early?.cancel(); return@post }
                transcribe(audio, speech, early, mode, local)
                // Cancelled while it was being put together: cancelled like any other, so it's kept in history.
                if (prepCancelled && state == State.WORKING) dictation.cancel()
            }
        }.start()
    }

    /** Main thread. Sends a finished recording off for transcription, unless it's too short or silent. */
    private fun transcribe(audio: Recorder.Audio, speech: Int, early: LiveStt?, mode: Manual?, local: Boolean = false) {
        val samples = audio.samples
        if (samples.size < MIN_SAMPLES) {
            early?.cancel()
            setState(State.IDLE)
            updateButton()
            return
        }
        // Android feeds silence (not an error) when it blocks background mic access.
        if (audio.peak < 0.0005f) {
            early?.cancel()
            setState(State.IDLE)
            Haptics.play(this, Haptics.Kind.ERROR)
            toast("The mic only picked up silence. Android may have blocked it.")
            updateButton()
            return
        }
        // A quick tap with nothing said: Whisper turns room noise into "Thank you." (300 ms of sound = speech).
        val heard = speech >= Recorder.SAMPLE_RATE * 3 / 10
        if (!heard && samples.size < Recorder.SAMPLE_RATE * 5 / 2) {
            early?.cancel()
            setState(State.IDLE)
            toast("Didn't catch anything")
            updateButton()
            return
        }
        setState(State.WORKING)
        workingSince = SystemClock.elapsedRealtime()
        val seconds = samples.size / Recorder.SAMPLE_RATE.toFloat()
        startRing(if ((early?.pieceCount ?: 0) > 0) minOf(seconds, 10f) else seconds, early?.lastRate ?: 0f)
        val spot = if (mode?.isNote == true) null else cursorSpot()
        dictation.process(samples, targetApp, sparse = !heard, live = early, spot = spot, onDevice = local,
            noteMode = mode?.isNote == true, plans = true) { outcome, err ->
            val rough = draftText
            setState(State.IDLE)
            when {
                // Nothing is typed; the recording is in the app's history with a Transcribe button.
                err == Dictation.CANCELLED -> {
                    Haptics.play(this, Haptics.Kind.CANCEL)
                    toast(if (copyDraft(rough)) "Cancelled. The rough draft is copied." else "Cancelled")
                }
                err == Dictation.TIMED_OUT -> {
                    Haptics.play(this, Haptics.Kind.ERROR)
                    toast(if (copyDraft(rough)) "Timed out. The rough draft is copied; open Tokalot to try again." else "Timed out. Open Tokalot to try it again.")
                }
                err != null -> { Haptics.play(this, Haptics.Kind.ERROR); toast(if (copyDraft(rough)) "$err The rough draft is copied." else err) }
                outcome == null || outcome.text.isEmpty() -> {
                    Haptics.play(this, Haptics.Kind.ERROR); toast("Didn't catch anything")
                }
                else -> {
                    when {
                        // From the Voice note tile: the AI (when cleanup is on) also sees if it's a reminder or a list.
                        // From the flick menu's Reminder or List: that's what it becomes, whatever was said.
                        mode != null && mode.isNote -> saveNote(outcome.text, kind = mode.kind ?: outcome.plan, askAi = true)
                        // Said "Note this…" (or "Remind me at…", "Make a list…"): a note, with the choice to type it
                        // after all if a text box was open.
                        outcome.note -> saveNote(outcome.text, offerTyping = focusedEditable()?.let { mayType(it) } == true,
                            kind = outcome.plan, askAi = outcome.plan != null, said = outcome.said)
                        else -> deliver(outcome.text, outcome.plain, outcome.entryId, outcome.fitted)
                    }
                    Haptics.play(this, Haptics.Kind.DONE)
                    outcome.warning?.let { toast(it) }
                }
            }
            updateButton()
        }
    }

    // ---------- text insertion ----------

    /** Types into the focused field, or copies to the clipboard if there isn't one. */
    // ---------- learning names and terms from corrections (off unless switched on; see Learn) ----------

    private var learnText: String? = null   // the dictation whose text box is being looked at again
    private var learnUntil = 0L
    private var learnSeen: String? = null   // the corrected word found at the last look
    private var learnStable: String? = null // the same word found three looks running (unchanged for 3 s, so not caught mid-typing)
    private var learnSame = 0               // looks in a row that found learnSeen
    private var learnMisses = 0             // looks in a row that didn't find the dictation
    private val learnLook = Runnable { lookForCorrection() }

    private fun watchForCorrection(text: String) {
        stopWatching(learn = false)
        if (!Prefs(this).learnWords) return
        learnText = text
        learnUntil = SystemClock.elapsedRealtime() + LEARN_WATCH_MS
        handler.postDelayed(learnLook, LEARN_EVERY_MS)
    }

    private fun lookForCorrection() {
        val text = learnText ?: return
        val field = runCatching { focusedEditable()?.text?.toString() }.getOrNull()
        val prefs = Prefs(this)
        val seen = field?.let { Learn.look(text, it, prefs.words, english = !prefs.autoLanguage) }
        // The dictation is gone (sent, cleared, or the text box was left): what was last seen stands.
        // One look that finds nothing can be the app redrawing; two in a row is gone.
        if (seen == null || !seen.found) {
            if (++learnMisses >= 2) stopWatching(learn = true) else handler.postDelayed(learnLook, LEARN_EVERY_MS)
            return
        }
        learnMisses = 0
        learnSame = if (seen.word != null && seen.word == learnSeen) learnSame + 1 else 1
        learnStable = seen.word?.takeIf { learnSame >= 3 }
        learnSeen = seen.word
        if (SystemClock.elapsedRealtime() > learnUntil) stopWatching(learn = true)
        else handler.postDelayed(learnLook, LEARN_EVERY_MS)
    }

    /** learn: add the correction that was seen, if there was one. False when the dictation itself was undone. */
    private fun stopWatching(learn: Boolean) {
        handler.removeCallbacks(learnLook)
        val word = learnStable
        learnText = null; learnSeen = null; learnStable = null; learnMisses = 0; learnSame = 0
        if (!learn || word == null) return
        val prefs = Prefs(this)
        if (prefs.words.any { it.equals(word, ignoreCase = true) }) return
        prefs.words = prefs.words + word
        prefs.learnedWords = prefs.learnedWords + word
        // The note sits by the button. With the button off screen, or Undo still showing there, say it another way.
        if (!attached || bubbleAttached) {
            toast("Tokalot learned “$word”. Remove it in Dictionary if that's wrong.")
            return
        }
        showBubble("Learned “$word” · tap to undo", 6000) {
            val p = Prefs(this)
            p.words = p.words - word
            p.learnedWords = p.learnedWords - word
            toast("Removed “$word”")
        }
    }

    /** fitted: the AI cleanup already chose the first capital for where the text goes (see [fitHere]). */
    private fun deliver(text: String, plain: String? = null, entryId: Long? = null, fitted: Boolean = false) {
        // Typed into the selected text box, keyboard or not, except in the apps set to get the clipboard
        // (launchers to start with: Niagara's home screen keeps its app search selected out of sight).
        val node = focusedEditable()?.takeIf { mayType(it) }
        // A terminal gets the text as typed keys, where a line break (\n or \r) is Enter and would run what came before it.
        if (node != null && AppContext.isTerminal(node.packageName?.toString()) && (text.contains('\n') || text.contains('\r'))) {
            return deliver(text.replace(Regex("""\s*[\r\n]+\s*"""), " ").trim(), null, entryId, fitted)
        }
        fitCaps = !fitted
        lastFitted = null
        if (node == null || !insert(node, text)) {
            copyToClipboard(text)
            showBubble("Copied ✓  $text") { copyToClipboard(text); toast("Copied") }
        } else if (lastInsert != null) {
            watchForCorrection(lastFitted ?: text)
            // plain: the AI polished the wording, so offer the user's own words next to Undo.
            if (plain != null) showSwapBubble(plain, entryId, 7000)
            else showUndoChip(5000)
        }
    }

    /** Whether dictated text may go into [node]: always with a keyboard showing, otherwise unless its app is set to get the clipboard. */
    private fun mayType(node: AccessibilityNodeInfo) =
        typingVisible() || node.packageName?.toString() !in Prefs(this).clipboardApps

    /** A keyboard is on screen: the on-screen one, or a hardware keyboard that's plugged in and open. */
    private fun typingVisible(): Boolean {
        if (keyboardTop() != null) return true
        val c = resources.configuration
        return c.keyboard == android.content.res.Configuration.KEYBOARD_QWERTY &&
            c.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO
    }

    /** What the last insert did, so Undo can reverse exactly that. */
    private sealed class LastInsert {
        /** Typed at the cursor; [replaced] is the selection it overwrote, if any. */
        class Typed(val piece: String, val replaced: String) : LastInsert()
        /**
         * The whole field was rewritten; [before] is what it held, [caret]..[end] the selection the
         * text went into, [after] what the field holds now.
         */
        class Rewritten(
            val node: AccessibilityNodeInfo, val before: String, val caret: Int, val end: Int, val after: String,
        ) : LastInsert()
    }
    private var lastInsert: LastInsert? = null

    private fun undoInsert() {
        val li = lastInsert ?: return
        lastInsert = null
        stopWatching(learn = false)
        val ok = when (li) {
            is LastInsert.Typed -> undoTyped(li)
            is LastInsert.Rewritten -> undoRewritten(li)
        }
        if (!ok) toast("Couldn't undo here")
    }

    /**
     * "My wording": takes the just-inserted text back out and puts [plain] (the user's own words)
     * in its place, then offers Undo for that. Only when the insert can still be undone safely;
     * otherwise the text is left alone. Either way the history entry switches to the user's wording.
     */
    private fun useMyWording(plain: String, entryId: Long?) {
        val li = lastInsert
        lastInsert = null
        stopWatching(learn = false)
        // Never let the history (a long one to load, or a full disk) hold up or crash the service.
        entryId?.let { id -> val app = applicationContext; Thread { runCatching { History.useOwnWording(app, id, plain) } }.start() }
        fitCaps = true
        val ok = when (li) {
            is LastInsert.Typed -> swapTyped(li, plain)
            is LastInsert.Rewritten -> swapRewritten(li, plain)
            null -> false
        }
        if (ok) showUndoChip(5000)
        else toast("Couldn't swap it here. Your wording is in history.")
    }

    // ---------- fitting into the sentence around the cursor (Settings: Style › Fit into the sentence) ----------

    private var fitCaps = true          // the first letter may be lowercased here (false when the AI already chose it)
    private var lastFitted: String? = null // the dictation as it was actually typed, after fitting

    /** [text] fitted to the characters either side of the cursor, as the insert is about to type it. */
    private fun fitHere(text: String, before: CharSequence, after: CharSequence): String {
        val prefs = Prefs(this)
        val out = if (prefs.fitSentence) TextTools.fit(text, TextTools.spot(before, after), prefs.words, fitCaps) else text
        lastFitted = out
        return out
    }

    /**
     * Where the cursor sits in the focused text box, from the few characters either side of it, so the AI
     * cleanup can be told "mid-sentence" (the characters themselves are never sent). Null: no text box,
     * nothing around the cursor, or the setting is off.
     */
    private fun cursorSpot(): TextTools.Spot? {
        if (!Prefs(this).fitSentence) return null
        if (focusedEditable()?.let { mayType(it) } != true) return null // the text will be copied, not typed
        val spot = runCatching {
            val ic = if (Build.VERSION.SDK_INT >= 33) inputMethod?.currentInputConnection else null
            val around = if (Build.VERSION.SDK_INT >= 33) ic?.getSurroundingText(AROUND, AROUND, 0) else null
            if (around != null) {
                val chars = around.text
                val start = minOf(around.selectionStart, around.selectionEnd).coerceIn(0, chars.length)
                val end = maxOf(around.selectionStart, around.selectionEnd).coerceIn(start, chars.length)
                TextTools.spot(chars.subSequence(0, start), chars.subSequence(end, chars.length))
            } else {
                val f = focusedEditable()?.let { fieldState(it) } ?: return null
                TextTools.spot(f.text.substring(0, f.start), f.text.substring(f.end))
            }
        }.getOrNull()
        return spot?.takeUnless { it.plain }
    }

    /** A text box's real text (empty while it only shows its placeholder) and its selection, in order and in range. */
    private class FieldState(val text: String, val start: Int, val end: Int)

    private fun fieldState(node: AccessibilityNodeInfo): FieldState {
        // Empty boxes report their placeholder ("Message", "Search"…) as their text. Some apps
        // (e.g. WhatsApp) don't flag that reliably, so also compare against the hint itself.
        val raw = node.text?.toString() ?: ""
        val hintText = node.hintText?.toString()
        val caretAtStart = node.textSelectionStart <= 0 && node.textSelectionEnd <= 0
        val looksLikePlaceholder = caretAtStart &&
            raw.trim().trimEnd('…', '.').lowercase() in COMMON_PLACEHOLDERS
        val hint = node.isShowingHintText || raw.isEmpty() || (hintText != null && raw == hintText) || looksLikePlaceholder
        val current = if (hint) "" else raw
        var start = if (hint) 0 else node.textSelectionStart
        var end = if (hint) 0 else node.textSelectionEnd
        if (start < 0 || end < 0) { start = current.length; end = current.length }
        if (start > end) { val t = start; start = end; end = t }
        start = start.coerceAtMost(current.length)
        end = end.coerceAtMost(current.length)
        return FieldState(current, start, end)
    }

    /**
     * Three ways in, best first:
     *  1. Android 13+: type at the cursor through the field's own input connection, the way a
     *     keyboard does. Nothing else in the field is touched, so rich editors keep their
     *     formatting (a Gmail signature, mentions, links).
     *  2. Read the field, splice the text in and write the whole thing back (plain text only).
     *  3. Paste at the cursor, for fields that refuse 2.
     */
    private fun insert(node: AccessibilityNodeInfo, text: String): Boolean {
        lastInsert = null
        return typeAtCursor(text) || rewriteField(node, text)
    }

    /** False means "not available here" (older Android, or no connection to the field): nothing was typed. */
    private fun typeAtCursor(text: String): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            val ic = inputMethod?.currentInputConnection ?: return false
            // A little text either side of the cursor is enough to decide about spaces.
            val around = ic.getSurroundingText(AROUND, AROUND, 0) ?: return false
            val chars = around.text
            val start = minOf(around.selectionStart, around.selectionEnd)
            val end = maxOf(around.selectionStart, around.selectionEnd)
            if (start < 0 || end > chars.length) return false
            val piece = TextTools.pad(
                fitHere(text, chars.subSequence(0, start), chars.subSequence(end, chars.length)),
                before = if (start > 0) chars[start - 1] else null,
                after = if (end < chars.length) chars[end] else null,
            )
            ic.commitText(piece, 1, null) // replaces the selection, if there is one
            lastInsert = LastInsert.Typed(piece, chars.subSequence(start, end).toString())
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun undoTyped(li: LastInsert.Typed): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            val ic = inputMethod?.currentInputConnection ?: return false
            val n = li.piece.length
            val around = ic.getSurroundingText(n, 0, 0) ?: return false
            val caret = around.selectionStart
            // Only when the cursor still sits right after what was typed; anything else
            // (the user typed on, moved, or sent the message) and this would delete the wrong text.
            if (caret != around.selectionEnd || caret < n) return false
            if (around.text.subSequence(caret - n, caret).toString() != li.piece) return false
            ic.deleteSurroundingText(n, 0)
            if (li.replaced.isNotEmpty()) ic.commitText(li.replaced, 1, null)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Undoes [li] and types [text] in the same place, as one edit. False: nothing was changed. */
    private fun swapTyped(li: LastInsert.Typed, text: String): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            val ic = inputMethod?.currentInputConnection ?: return false
            val n = li.piece.length
            // One more character either side than the piece itself, to decide about spaces again.
            val around = ic.getSurroundingText(n + 1, 1, 0) ?: return false
            val chars = around.text
            val caret = around.selectionStart
            // Same check as undoTyped: the cursor must still sit right after what was typed.
            if (caret != around.selectionEnd || caret < n || caret > chars.length) return false
            if (chars.subSequence(caret - n, caret).toString() != li.piece) return false
            val piece = TextTools.pad(
                fitHere(text, chars.subSequence(0, caret - n), chars.subSequence(caret, chars.length)),
                before = if (caret > n) chars[caret - n - 1] else null,
                after = if (caret < chars.length) chars[caret] else null,
            )
            ic.deleteSurroundingText(n, 0)
            ic.commitText(piece, 1, null)
            lastInsert = LastInsert.Typed(piece, li.replaced)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun rewriteField(node: AccessibilityNodeInfo, text: String): Boolean {
        val f = fieldState(node)
        val current = f.text
        val start = f.start
        val end = f.end

        val piece = TextTools.pad(
            fitHere(text, current.substring(0, start), current.substring(end)),
            before = if (start > 0) current[start - 1] else null,
            after = if (end < current.length) current[end] else null,
        )
        val updated = current.substring(0, start) + piece + current.substring(end)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            lastInsert = LastInsert.Rewritten(node, current, start, end, updated)
            val caret = start + piece.length
            val sel = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
            return true
        }
        // Some fields refuse SET_TEXT; try pasting at the cursor instead.
        return paste(node, piece)
    }

    /** Rewrites the field as it was before [li], with [text] where the dictation went. False: nothing was changed. */
    private fun swapRewritten(li: LastInsert.Rewritten, text: String): Boolean {
        // Only when the field still holds exactly what the insert left there.
        if (!li.node.refresh() || (li.node.text?.toString() ?: "") != li.after) return false
        val piece = TextTools.pad(
            fitHere(text, li.before.substring(0, li.caret), li.before.substring(li.end)),
            before = if (li.caret > 0) li.before[li.caret - 1] else null,
            after = if (li.end < li.before.length) li.before[li.end] else null,
        )
        val updated = li.before.substring(0, li.caret) + piece + li.before.substring(li.end)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        if (!li.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        lastInsert = LastInsert.Rewritten(li.node, li.before, li.caret, li.end, updated)
        val caret = li.caret + piece.length
        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
        }
        li.node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        return true
    }

    private fun undoRewritten(li: LastInsert.Rewritten): Boolean {
        li.node.refresh()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, li.before)
        }
        if (!li.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, li.caret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, li.caret)
        }
        li.node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        return true
    }

    /**
     * Pastes [piece] at the cursor, then gives the clipboard back what it held. Android only
     * lets a background service read the clipboard in some situations; when it can't be read
     * (or was empty) the clipboard is emptied instead, so the dictation doesn't stay on it.
     */
    private fun paste(node: AccessibilityNodeInfo, piece: String): Boolean {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previous = runCatching { cm.primaryClip }.getOrNull()
        copyToClipboard(piece)
        if (!node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return false
        // The paste is handled by the other app a moment later, so don't swap it back too soon.
        handler.postDelayed({
            runCatching {
                when {
                    previous != null -> cm.setPrimaryClip(previous)
                    Build.VERSION.SDK_INT >= 28 -> cm.clearPrimaryClip()
                    else -> cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }, 800)
        return true
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Tokalot", text))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
