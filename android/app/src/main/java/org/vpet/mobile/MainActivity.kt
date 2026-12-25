package org.vpet.mobile

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var ui: Ui
    private lateinit var prefs: SharedPreferences

    private lateinit var tvStatus: TextView
    private lateinit var progressExtract: ProgressBar
    private lateinit var btnReextract: Button
    private lateinit var permissionCard: View
    private lateinit var btnToggle: Button

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isExtracting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        prefs = getSharedPreferences("vpet_prefs", Context.MODE_PRIVATE)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = night != Configuration.UI_MODE_NIGHT_YES
            isAppearanceLightNavigationBars = isAppearanceLightStatusBars
        }
        setContentView(createUi())
        checkAndExtractAssets(force = false)
    }

    override fun onStart() {
        super.onStart()
        PetOverlayService.onActiveChanged = ::updateControls
    }

    override fun onResume() {
        super.onResume()
        updateControls()
    }

    override fun onStop() {
        PetOverlayService.onActiveChanged = null
        super.onStop()
    }

    private fun updateControls() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val active = PetOverlayService.isActive
        permissionCard.visibility = if (hasOverlay) View.GONE else View.VISIBLE
        btnToggle.text = getString(if (active) R.string.stop_pet else R.string.start_pet)
        btnToggle.isEnabled = active || (hasOverlay && !isExtracting && AssetInstaller.isReady(this))
        ui.styleButton(btnToggle, filled = !active, color = if (active) ui.danger else ui.primary)
        // Replacing the files under a running pet would break its animations.
        btnReextract.isEnabled = !isExtracting && !active
    }

    private fun checkAndExtractAssets(force: Boolean) {
        if (!force && AssetInstaller.isReady(this)) {
            showAssetStatus("Loris is ready", ui.success)
            return
        }

        showAssetStatus("Preparing animations (only once)...", ui.primary, extracting = true)
        thread(name = "vpet-assets") {
            val error = runCatching { AssetInstaller.install(applicationContext, force) }.exceptionOrNull()
            mainHandler.post {
                if (error == null) {
                    showAssetStatus("Loris is ready", ui.success)
                } else {
                    showAssetStatus("Preparing failed: ${error.message}", ui.danger)
                }
            }
        }
    }

    private fun showAssetStatus(message: String, color: Int, extracting: Boolean = false) {
        isExtracting = extracting
        tvStatus.text = message
        tvStatus.setTextColor(color)
        progressExtract.visibility = if (extracting) View.VISIBLE else View.GONE
        updateControls()
    }

    /** Push a changed setting to the pet. When it is not running, it reads the settings on start. */
    private fun notifyPetService(action: String, configure: Intent.() -> Unit = {}) {
        if (!PetOverlayService.isActive) return
        startService(Intent(this, PetOverlayService::class.java).setAction(action).apply(configure))
    }

    private fun togglePet() {
        val intent = Intent(this, PetOverlayService::class.java)
        if (PetOverlayService.isActive) {
            stopService(intent)
            return
        }
        val notifications = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, notifications) != PackageManager.PERMISSION_GRANTED
        ) {
            // The pet also runs without it, but then its notification controls are missing.
            ActivityCompat.requestPermissions(this, arrayOf(notifications), 0)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    // ── Layout ───────────────────────────────────────────────────────────────

    private fun createUi(): View = with(ui) {
        val root = column().apply { setPadding(dp(20), dp(20), dp(20), dp(24)) }
        root.add(text("VPet Mobile", 26f, bold = true))
        root.add(text("Your desktop pet, on your phone", 14f, textSub), top = 2)
        root.add(petCard(this), top = 18)
        permissionCard = permissionCard(this)
        root.add(permissionCard, top = 12)
        root.add(displayCard(this), top = 12)
        root.add(chatCard(this), top = 12)

        ScrollView(this@MainActivity).apply {
            clipToPadding = false
            addView(root)
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout() or
                        WindowInsetsCompat.Type.ime()
                )
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
    }

    private fun petCard(ui: Ui): View = with(ui) {
        card().apply {
            tvStatus = text("Checking...", 15f, bold = true)
            add(tvStatus)
            progressExtract = ProgressBar(
                this@MainActivity, null, android.R.attr.progressBarStyleHorizontal
            ).apply { isIndeterminate = true }
            add(progressExtract, top = 6)
            btnToggle = button(getString(R.string.start_pet), filled = true) { togglePet() }
            add(btnToggle, top = 12)
            add(text("Tap to pet, drag to carry, long-press for the menu.", 13f, textSub), top = 10)
        }
    }

    private fun permissionCard(ui: Ui): View = with(ui) {
        card().apply {
            add(text(getString(R.string.permission_required_title), 15f, danger, bold = true))
            add(text(getString(R.string.permission_required_desc), 13f, textSub), top = 4)
            add(button(getString(R.string.grant_permission), filled = true) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }, top = 10)
        }
    }

    private fun displayCard(ui: Ui): View = with(ui) {
        card().apply {
            add(text("Pet", 16f, bold = true))
            val scale = prefs.getInt("pet_scale_px", 280).coerceIn(MIN_SCALE, MAX_SCALE)
            val size = text(getString(R.string.pixels, scale), 13f, textSub)
            add(row().apply {
                addView(text("Size"), weighted())
                addView(size)
            }, top = 10)
            add(SeekBar(this@MainActivity).apply {
                contentDescription = "Pet size"
                max = MAX_SCALE - MIN_SCALE
                progress = scale - MIN_SCALE
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val px = MIN_SCALE + progress
                        size.text = getString(R.string.pixels, px)
                        prefs.edit().putInt("pet_scale_px", px).apply()
                        notifyPetService(PetOverlayService.ACTION_SET_SCALE) { putExtra("scale_px", px) }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar) {}
                })
            }, top = 6)
            add(SwitchCompat(this@MainActivity).apply {
                text = getString(R.string.auto_walk)
                textSize = 14f
                setTextColor(textMain)
                minHeight = dp(44)
                isChecked = prefs.getBoolean("pet_auto_walk", true)
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean("pet_auto_walk", checked).apply()
                    notifyPetService(PetOverlayService.ACTION_SET_AUTO_WALK)
                }
            }, top = 6)
            btnReextract = button("Repair animations") { checkAndExtractAssets(force = true) }
            add(btnReextract, top = 6)
        }
    }

    private fun chatCard(ui: Ui): View = with(ui) {
        val base = input("https://...", prefs.getString("ai_base", DEFAULT_AI_BASE).orEmpty())
        base.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val key = input("Leave empty for a local server", ApiKeyStore.get(this@MainActivity))
        key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val model = input("Model name", prefs.getString("ai_model", DEFAULT_AI_MODEL).orEmpty())
        model.setSingleLine()
        val prompt = input("How should Loris behave?", prefs.getString("ai_prompt", DEFAULT_AI_PROMPT).orEmpty())
        val timeout = input("25", prefs.getInt("ai_timeout", 25).toString())
        timeout.inputType = InputType.TYPE_CLASS_NUMBER

        card().apply {
            add(text("AI chat", 16f, bold = true))
            add(text("Works with any OpenAI-compatible server.", 13f, textSub), top = 2)
            val presets = row()
            PRESETS.forEachIndexed { index, (label, url, name) ->
                presets.addView(
                    button(label) {
                        base.setText(url)
                        model.setText(name)
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { if (index > 0) marginStart = dp(6) }
                )
            }
            add(HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(presets)
            }, top = 10)
            fun field(label: String, input: EditText) {
                val caption = text(label, 13f, textSub)
                input.id = View.generateViewId()
                caption.labelFor = input.id
                add(caption, top = 12)
                add(input, top = 4)
            }
            field("Server address", base)
            field("API key", key)
            field("Model", model)
            field("Personality", prompt)
            field("Timeout in seconds", timeout)
            add(button("Save", filled = true) {
                prefs.edit()
                    .putString("ai_base", base.text.toString().trim())
                    .putString("ai_model", model.text.toString().trim())
                    .putString("ai_prompt", prompt.text.toString().trim())
                    .putInt("ai_timeout", timeout.text.toString().trim().toIntOrNull() ?: 25)
                    .apply()
                ApiKeyStore.set(this@MainActivity, key.text.toString().trim())
                notifyPetService(PetOverlayService.ACTION_RELOAD_AI)
                Toast.makeText(this@MainActivity, "Saved", Toast.LENGTH_SHORT).show()
            }, top = 14)
        }
    }

    private companion object {
        const val MIN_SCALE = 160
        const val MAX_SCALE = 500
        const val DEFAULT_AI_BASE = "http://192.168.18.7:20128/v1"
        const val DEFAULT_AI_MODEL = "9routerall"
        const val DEFAULT_AI_PROMPT =
            "You are Loris, a lively and affectionate desktop pet. Keep replies concise (1-2 short sentences)."
        val PRESETS = listOf(
            Triple("9router Local", DEFAULT_AI_BASE, DEFAULT_AI_MODEL),
            Triple("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            Triple("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
            Triple("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile")
        )
    }
}
