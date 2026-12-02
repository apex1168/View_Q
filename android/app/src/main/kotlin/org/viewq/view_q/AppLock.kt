package org.viewq.view_q

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import kotlin.math.roundToInt

internal class AppLock(private val activity: Activity) {
    private val prefs = activity.getSharedPreferences("app-lock", Context.MODE_PRIVATE)
    private val enabled get() = prefs.contains("verifier")
    private val dark get() = activity.getPreferences(Context.MODE_PRIVATE).getBoolean("dark_theme", true)
    private val content get() = activity.findViewById<View>(android.R.id.content)
    private var unlocked = false
    private var dialog: Dialog? = null
    private var pinScreen: PinScreen? = null

    fun prepareWindow() {
        if (enabled) secure(true)
    }

    fun hideLockedContent() {
        if (enabled && !unlocked) content.visibility = View.INVISIBLE
    }

    private fun secure(active: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        if (active) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
    }

    fun resume() {
        if (!enabled || unlocked || dialog != null) return
        prepareWindow()
        hideLockedContent()
        showPin(Stage.UNLOCK)
    }

    fun pause() {
        unlocked = false
        hideLockedContent()
        close()
    }

    private fun close() {
        pinScreen?.clear()
        pinScreen = null
        val previous = dialog
        dialog = null
        previous?.dismiss()
    }

    fun settings() {
        if ((enabled && !unlocked) || dialog != null) return
        if (!enabled) {
            showPin(Stage.SET)
            return
        }
        val theme = if (dark) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert
        val options = AlertDialog.Builder(activity, theme).setTitle("App lock")
            .setItems(arrayOf("Change PIN", "Turn off app lock")) { _, choice ->
                close()
                showPin(Stage.CURRENT, turnOff = choice == 1)
            }
            .setNegativeButton("Cancel", null)
            .create()
        options.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        options.setOnDismissListener { if (dialog === options) dialog = null }
        dialog = options
        options.show()
    }

    private enum class Stage(val title: String, val verifiesPin: Boolean = false) {
        UNLOCK("Unlock View Q", true),
        CURRENT("Enter current PIN", true),
        SET("Set a PIN"),
        CONFIRM("Confirm your PIN")
    }

    private fun showPin(stage: Stage, turnOff: Boolean = false) {
        val theme = if (dark) android.R.style.Theme_Material_NoActionBar
            else android.R.style.Theme_Material_Light_NoActionBar
        val windowDialog = Dialog(activity, theme)
        windowDialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val screen = PinScreen(stage, turnOff, dark)
        windowDialog.setContentView(screen.root)
        windowDialog.setCancelable(stage != Stage.UNLOCK)
        windowDialog.setCanceledOnTouchOutside(false)
        windowDialog.setOnDismissListener {
            screen.clear()
            if (dialog === windowDialog) {
                dialog = null
                pinScreen = null
            }
        }
        val window = checkNotNull(windowDialog.window)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.setWindowAnimations(0)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        pinScreen = screen
        dialog = windowDialog
        windowDialog.show()
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        WindowCompat.getInsetsController(window, screen.root).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        ViewCompat.requestApplyInsets(screen.root)
    }

    private fun remainingLockout() =
        (prefs.getLong("until", 0) - System.currentTimeMillis()).coerceAtLeast(0)

    private fun verify(pin: String): Boolean {
        val now = System.currentTimeMillis()
        if (remainingLockout() > 0) return false
        val expected = Base64.decode(prefs.getString("verifier", ""), Base64.NO_WRAP)
        if (MessageDigest.isEqual(signature(pin, false), expected)) {
            prefs.edit().remove("attempts").remove("until").apply()
            return true
        }
        val count = prefs.getInt("attempts", 0) + 1
        prefs.edit().putInt("attempts", count)
            .putLong("until", if (count >= 5) now + 30_000 else 0L).commit()
        return false
    }

    private fun signature(pin: String, create: Boolean): ByteArray {
        val alias = "ViewQ.AppLock"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey(alias, null) as? SecretKey ?: run {
            check(create)
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
            }.generateKey()
        }
        return Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(pin.toByteArray(Charsets.US_ASCII))
    }

    private inner class PinScreen(
        private var stage: Stage,
        private val turnOff: Boolean,
        private val darkMode: Boolean
    ) {
        private val backgroundColor = if (darkMode) Color.BLACK else 0xFFF7F7F7.toInt()
        private val foregroundColor = if (darkMode) Color.WHITE else Color.BLACK
        private val secondary = if (darkMode) 0xFFBDBDBD.toInt() else 0xFF555555.toInt()
        private val keyColor = if (darkMode) 0xFF1C1C1C.toInt() else Color.WHITE
        private val outline = if (darkMode) 0xFF777777.toInt() else 0xFF767676.toInt()
        private val handler = Handler(Looper.getMainLooper())
        private val entry = StringBuilder(6)
        private var firstPin: String? = null
        private var submitting = false
        private var error = ""
        private val title = label(24f, foregroundColor)
        private val message = label(14f, secondary)
        private val dots = LinearLayout(activity).apply { gravity = Gravity.CENTER }
        private val keys = mutableListOf<Button>()
        private lateinit var backspace: Button
        private val alternate = button("", Color.TRANSPARENT, 14f)
        private val cancel = button("", Color.TRANSPARENT, 14f)
        private val tick = Runnable { update() }

        val root = ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(backgroundColor)
            isVerticalScrollBarEnabled = false
        }

        init {
            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            root.addView(body, FrameLayout.LayoutParams(-1, -2))
            ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                body.setPadding(safe.left + dp(16), safe.top + dp(20), safe.right + dp(16), safe.bottom + dp(8))
                insets
            }
            body.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))
            body.addView(ImageView(activity).apply {
                setImageResource(R.mipmap.ic_launcher)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(52), dp(52)))
            title.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            ViewCompat.setAccessibilityHeading(title, true)
            body.addView(title, centered(top = 12))
            body.addView(dots, centered(top = 16))
            repeat(6) {
                dots.addView(View(activity).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                    marginStart = dp(7)
                    marginEnd = dp(7)
                })
            }
            message.minLines = 1
            message.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            body.addView(message, centered(top = 12))

            val keypad = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            body.addView(keypad, centered(top = 12))
            repeat(4) { row ->
                val line = LinearLayout(activity)
                keypad.addView(line, LinearLayout.LayoutParams(-1, -2))
                repeat(3) { column ->
                    val position = row * 3 + column
                    val key = when (position) {
                        9 -> View(activity)
                        11 -> button("\u232b", keyColor, 24f).also {
                            backspace = it
                            it.contentDescription = "Backspace"
                            it.setOnClickListener {
                                if (entry.isNotEmpty() && !submitting) {
                                    entry.setLength(entry.length - 1)
                                    update()
                                }
                            }
                        }
                        else -> {
                            val digit = if (position == 10) '0' else '1' + position
                            button(digit.toString(), keyColor, 24f).also {
                                keys.add(it)
                                it.setOnClickListener { enter(digit) }
                            }
                        }
                    }
                    line.addView(key, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        marginStart = dp(4)
                        marginEnd = dp(4)
                        topMargin = dp(4)
                        bottomMargin = dp(4)
                    })
                }
            }
            alternate.text = "Choose a different PIN"
            alternate.setOnClickListener {
                firstPin = null
                transition(Stage.SET)
            }
            body.addView(alternate, centered())
            cancel.text = if (stage == Stage.UNLOCK) "Exit View Q" else "Cancel"
            cancel.setOnClickListener {
                if (stage == Stage.UNLOCK) activity.finish()
                else close()
            }
            body.addView(cancel, centered())
            body.addView(View(activity), LinearLayout.LayoutParams(1, 0, 2f))
            transition(stage)
        }

        private fun dp(value: Int) = (activity.resources.displayMetrics.density * value).roundToInt()

        private fun centered(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(top)
        }

        private fun label(size: Float, color: Int) = TextView(activity).apply {
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
        }

        private fun round(color: Int, radius: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

        private fun button(label: String, color: Int, size: Float) = Button(activity).apply {
            text = label
            textSize = size
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(if (color == Color.TRANSPARENT) 48 else 52)
            minimumHeight = minHeight
            setPadding(dp(4), dp(4), dp(4), dp(4))
            stateListAnimator = null
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(outline, if (color == Color.TRANSPARENT) secondary else foregroundColor)
            ))
            val feedback = if (darkMode) 0x33FFFFFF else 0x22000000
            background = RippleDrawable(
                ColorStateList.valueOf(feedback), round(color, 12), round(Color.WHITE, 12)
            )
        }

        private fun transition(next: Stage) {
            stage = next
            error = ""
            title.text = next.title
            alternate.visibility = if (next == Stage.CONFIRM) View.VISIBLE else View.GONE
            update()
        }

        private fun update() {
            handler.removeCallbacks(tick)
            val wait = if (stage.verifiesPin) remainingLockout() else 0L
            val text = if (wait > 0) {
                val seconds = (wait + 999) / 1000
                handler.postDelayed(tick, (wait - 1) % 1000 + 1)
                "Try again in $seconds ${if (seconds == 1L) "second" else "seconds"}."
            } else error.ifEmpty { if (stage == Stage.SET) "Choose six digits." else "" }
            if (message.text.toString() != text) message.text = text
            for (index in 0 until dots.childCount) {
                dots.getChildAt(index).background = round(
                    if (index < entry.length) foregroundColor else Color.TRANSPARENT, 12
                ).apply { setStroke(dp(1), if (index < entry.length) foregroundColor else outline) }
            }
            dots.contentDescription = "${entry.length} of 6 PIN digits entered"
            val canEnter = wait == 0L && !submitting
            keys.forEach { it.isEnabled = canEnter }
            backspace.isEnabled = canEnter && entry.isNotEmpty()
        }

        private fun enter(digit: Char) {
            if (submitting || entry.length >= 6 || (stage.verifiesPin && remainingLockout() > 0)) return
            error = ""
            entry.append(digit)
            if (entry.length < 6) {
                update()
                return
            }
            submitting = true
            val pin = entry.toString()
            entry.setLength(0)
            try {
                submit(pin)
            } catch (_: Exception) {
                error = "Could not access the secure PIN key."
            } finally {
                submitting = false
                if (pinScreen === this) update()
            }
        }

        private fun submit(pin: String) {
            when (stage) {
                Stage.SET -> {
                    firstPin = pin
                    transition(Stage.CONFIRM)
                }
                Stage.CONFIRM -> {
                    if (pin != firstPin) {
                        error = "PINs do not match. Try again."
                        return
                    }
                    val verifier = Base64.encodeToString(signature(pin, true), Base64.NO_WRAP)
                    if (!prefs.edit().putString("verifier", verifier).commit()) {
                        error = "Could not save PIN."
                        return
                    }
                    secure(true)
                    unlocked = true
                    close()
                    Toast.makeText(activity, "App lock enabled", Toast.LENGTH_SHORT).show()
                }
                Stage.UNLOCK, Stage.CURRENT -> {
                    if (!verify(pin)) {
                        error = if (remainingLockout() > 0) "" else "Incorrect PIN. Try again."
                        return
                    }
                    when {
                        stage == Stage.UNLOCK -> {
                            unlocked = true
                            close()
                            content.visibility = View.VISIBLE
                        }
                        !turnOff -> transition(Stage.SET)
                        prefs.edit().clear().commit() -> {
                            close()
                            secure(false)
                        }
                        else -> error = "Could not turn off app lock."
                    }
                }
            }
        }

        fun clear() {
            handler.removeCallbacks(tick)
            entry.setLength(0)
            firstPin = null
        }
    }
}
