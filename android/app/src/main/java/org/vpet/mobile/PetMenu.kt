package org.vpet.mobile

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import org.json.JSONArray
import org.json.JSONObject

/** The floating menu opened by a long press on the pet, and the food store behind it. */
class PetMenu(
    private val service: Context,
    private val windowManager: WindowManager,
    private val enginePtr: Long,
    private val petWindow: () -> WindowManager.LayoutParams,
    private val onClosePet: () -> Unit
) {
    enum class Tab(val label: String) { CHAT("Chat"), FEED("Feed"), WORK("Work") }

    private val handler = Handler(Looper.getMainLooper())
    private var window: View? = null
    private var foodImages: FoodImages? = null
    private var onRefresh: (JSONObject) -> Unit = {}

    private val refresher = object : Runnable {
        override fun run() {
            if (window == null) return
            onRefresh(petState())
            handler.postDelayed(this, 1_000)
        }
    }

    fun dismiss() {
        handler.removeCallbacks(refresher)
        window?.let { runCatching { windowManager.removeView(it) } }
        window = null
        foodImages?.close()
        foodImages = null
    }

    // ── Main menu ────────────────────────────────────────────────────────────

    fun show(initialTab: Tab = Tab.CHAT) {
        dismiss()
        val ui = Ui(service)
        val state = petState()
        with(ui) {
            val card = card()
            val mode = text("", 12f, textSub, bold = true).apply {
                background = shape(soft, 10)
                setPadding(dp(8), dp(3), dp(8), dp(3))
            }
            card.add(header(this, state.optString("name", "Loris"), mode))
            val (summary, refreshSummary) = petSummary(this)
            card.add(summary)

            val job = jobCard(this, state)
            job?.let { card.add(it.first, top = 12) }
            onRefresh = { now ->
                mode.text = modeLabel(now)
                mode.setTextColor(modeColor(this, now))
                refreshSummary(now)
                job?.second?.invoke(now)
            }

            val content = column()
            val tabs = Tab.entries.associateWith { tab -> button(tab.label) {} }
            fun select(selected: Tab) {
                tabs.forEach { (tab, button) -> styleButton(button, filled = tab == selected) }
                content.removeAllViews()
                when (selected) {
                    Tab.CHAT -> fillChat(this, content)
                    Tab.FEED -> fillFeed(this, content)
                    Tab.WORK -> fillWork(this, content, petState())
                }
            }
            tabs.forEach { (tab, button) -> button.setOnClickListener { select(tab) } }
            card.add(row().apply { addEvenly(tabs.values.toList()) }, top = 14)
            card.add(content, top = 10)
            select(initialTab)

            card.add(divider(this), top = 14)
            val sleeping = state.optBoolean("sleeping")
            card.add(row().apply {
                addEvenly(
                    listOf(
                        button(if (sleeping) "Wake up" else "Sleep") {
                            PetBridge.nativeToggleSleep(enginePtr)
                            dismiss()
                        },
                        button("Dance") {
                            PetBridge.nativeDance(enginePtr)
                            dismiss()
                        }
                    )
                )
            }, top = 10)
            card.add(row().apply {
                addEvenly(
                    listOf(
                        button("App settings") {
                            dismiss()
                            service.startActivity(
                                Intent(service, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        },
                        button("Close pet", color = danger) {
                            dismiss()
                            onClosePet()
                        }
                    )
                )
            }, top = 8)

            val screen = service.resources.displayMetrics
            val scroll = LimitedScrollView(service, (screen.heightPixels * 0.85f).toInt())
            scroll.background = card.background
            card.background = null
            scroll.addView(card)
            open(this, scroll, nextToPet = true)
        }
        refresher.run()
    }

    /** Stat bars; the second value updates them from a new state. */
    private fun petSummary(ui: Ui): Pair<View, (JSONObject) -> Unit> = with(ui) {
        val exp = StatBar(this, "EXP", 0xFFE0A526.toInt())
        val food = StatBar(this, "Food", 0xFFE67E50.toInt())
        val drink = StatBar(this, "Drink", 0xFF3BA7C9.toInt())
        val stamina = StatBar(this, "Stamina", 0xFF6FA84B.toInt())
        val mood = StatBar(this, "Mood", 0xFFC76BA5.toInt())
        val health = StatBar(this, "Health", 0xFFE05563.toInt())
        val level = text("", 13f, textSub)
        val buffs = text("", 12f, textSub)
        val view = column().apply {
            add(level)
            add(exp.view, top = 8)
            add(row().apply { addEvenly(listOf(food.view, drink.view), 16) }, top = 8)
            add(row().apply { addEvenly(listOf(stamina.view, mood.view), 16) }, top = 8)
            add(health.view, top = 8)
            add(buffs, top = 6)
        }
        view to { now ->
            val strengthMax = now.optDouble("strength_max", 100.0)
            level.text = service.getString(
                R.string.level_and_money,
                now.optInt("level", 1),
                Ui.money(now.optDouble("money", 0.0))
            )
            exp.set(now.optDouble("exp", 0.0), now.optDouble("exp_need", 100.0))
            food.set(now.optDouble("food", 0.0), strengthMax)
            drink.set(now.optDouble("drink", 0.0), strengthMax)
            stamina.set(now.optDouble("strength", 0.0), strengthMax)
            mood.set(now.optDouble("feeling", 0.0), now.optDouble("feeling_max", 100.0))
            health.set(now.optDouble("health", 0.0), 100.0)
            buffs.text = now.optJSONArray("buffs").objects().joinToString("  ·  ") { buff ->
                val sign = if (buff.optBoolean("debuff")) "−" else "+"
                "$sign ${buff.optString("name")} (${buff.optLong("remaining_secs") / 60 + 1} min)"
            }
            buffs.visibility = if (buffs.text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Progress of the running job, if there is one. */
    private fun jobCard(ui: Ui, state: JSONObject): Pair<View, (JSONObject) -> Unit>? = with(ui) {
        val job = state.optJSONObject("active_work") ?: return null
        val progress = StatBar(this, job.optString("name"), success)
        val view = column().apply {
            background = shape(soft, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            add(progress.view)
            add(button("Stop", color = danger) {
                PetBridge.nativeCancelWork(enginePtr)
                dismiss()
            }, top = 6)
        }
        view to { now ->
            val current = now.optJSONObject("active_work")
            if (current == null) {
                view.visibility = View.GONE
            } else {
                val left = current.optLong("remaining_secs")
                progress.set(
                    current.optDouble("progress", 0.0),
                    1.0,
                    "${current.optString("earned")} · ${left / 60}m ${left % 60}s left"
                )
            }
        }
    }

    private fun fillChat(ui: Ui, content: LinearLayout) = with(ui) {
        fun ask(prompt: String) {
            if (prompt.isBlank()) return
            PetBridge.nativeAskAi(enginePtr, prompt.trim())
            dismiss()
        }

        val chat = input("Say something...").apply {
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { view, action, _ ->
                (action == EditorInfo.IME_ACTION_SEND).also { if (it) ask(view.text.toString()) }
            }
        }
        val line = row()
        line.addView(chat, weighted().apply { marginEnd = dp(8) })
        line.addView(button("Send", filled = true) { ask(chat.text.toString()) })
        content.add(line)
        content.add(row().apply {
            addEvenly(listOf("Hello!", "How are you?", "Tell a joke").map { button(it) { ask(it) } })
        }, top = 8)
    }

    private fun fillFeed(ui: Ui, content: LinearLayout) = with(ui) {
        val prices = foodList().associate { it.optString("name") to it.optDouble("price", 0.0) }
        val quick = listOf("Snack", "Medicine", "Sandwich", "Fruit Juice").map { name ->
            val price = prices[name]?.let(Ui::price) ?: "Free"
            button("$name\n$price") { feed(name) }
        }
        content.add(row().apply { addEvenly(quick.take(2)) })
        content.add(row().apply { addEvenly(quick.drop(2)) }, top = 8)
        content.add(button("Open the store (${prices.size} items)", filled = true) { showStore() }, top = 8)
    }

    private fun fillWork(ui: Ui, content: LinearLayout, state: JSONObject) = with(ui) {
        val level = state.optInt("level", 1)
        val works = parseArray(PetBridge.nativeGetWorkListJson(enginePtr)).objects()
        works.groupBy { it.optString("kind") }.forEach { (kind, jobs) ->
            content.add(text(kind, 13f, textSub, bold = true), top = 6)
            jobs.sortedBy { it.optInt("level_limit") }.forEach { job ->
                val name = job.optString("name")
                val needed = job.optInt("level_limit")
                val detail = if (level >= needed) {
                    "${job.optInt("time_mins")} min · up to ${job.optString("best_reward")}"
                } else {
                    "Needs Lv.$needed"
                }
                content.add(button("$name\n$detail") {
                    PetBridge.nativeStartWork(enginePtr, name)
                    dismiss()
                }.apply { isEnabled = level >= needed }, top = 6)
            }
        }
    }

    private fun feed(name: String) {
        val result = PetBridge.nativeFeed(enginePtr, name)
        if (result.startsWith("feed_error: ")) {
            Toast.makeText(service, result.removePrefix("feed_error: "), Toast.LENGTH_SHORT).show()
        } else {
            dismiss()
        }
    }

    // ── Food store ───────────────────────────────────────────────────────────

    private fun showStore() {
        dismiss()
        val ui = Ui(service)
        val foods = foodList()
        val images = FoodImages(ui.dp(44)).also { foodImages = it }
        with(ui) {
            val card = card()
            val balance = text("", 13f, textSub, bold = true)
            card.add(header(this, "Store", balance))
            onRefresh = { now -> balance.text = Ui.money(now.optDouble("money", 0.0)) }

            val adapter = FoodAdapter(this, images, foods) { feed(it) }
            val search = input("Search...").apply { setSingleLine() }
            card.add(search, top = 10)

            var category: String? = null
            val chips = row()
            val categories = listOf<Pair<String, String?>>("All" to null) +
                foods.map { it.optString("category") }.distinct()
                    .sortedBy { CATEGORIES.keys.indexOf(it) }
                    .map { (CATEGORIES[it] ?: it) to it }
            fun applyFilter() = adapter.filter(search.text.toString().trim(), category)
            val buttons = categories.map { (label, value) -> button(label) {} to value }
            buttons.forEachIndexed { index, (chip, value) ->
                styleButton(chip, filled = value == null)
                chip.setOnClickListener {
                    category = value
                    buttons.forEach { (other, _) -> styleButton(other, filled = other === chip) }
                    applyFilter()
                }
                chips.addView(chip, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (index > 0) marginStart = dp(6) })
            }
            card.add(HorizontalScrollView(service).apply {
                isHorizontalScrollBarEnabled = false
                addView(chips)
            }, top = 8)
            search.doAfterTextChanged { applyFilter() }

            val frame = FrameLayout(service)
            val empty = text("Nothing found", color = textSub).apply { gravity = Gravity.CENTER }
            frame.addView(ListView(service).apply {
                divider = null
                dividerHeight = dp(6)
                this.adapter = adapter
                emptyView = empty
            })
            frame.addView(empty)
            val screenHeight = service.resources.displayMetrics.heightPixels
            val listHeight = (screenHeight - dp(230)).coerceIn(dp(120), dp(440))
            card.addView(
                frame,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, listHeight)
                    .apply { topMargin = dp(10) }
            )
            open(this, card, nextToPet = false)
        }
        refresher.run()
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun header(ui: Ui, title: String, extra: View): LinearLayout = with(ui) {
        row().apply {
            addView(text(title, 18f, bold = true), weighted())
            addView(extra)
            addView(text("✕", 18f, textSub).apply {
                contentDescription = "Close menu"
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                minWidth = dp(40)
                minHeight = dp(40)
                setOnClickListener { dismiss() }
            })
        }
    }

    private fun divider(ui: Ui) = View(service).apply {
        setBackgroundColor(ui.outline)
        minimumHeight = ui.dp(1)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun open(ui: Ui, view: View, nextToPet: Boolean) {
        val screen = service.resources.displayMetrics
        val margin = ui.dp(8)
        val width = (screen.widthPixels - margin * 2).coerceAtMost(ui.dp(380))
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        )
        view.setOnTouchListener { _, event ->
            (event.action == MotionEvent.ACTION_OUTSIDE).also { if (it) dismiss() }
        }
        if (nextToPet) {
            params.gravity = Gravity.TOP or Gravity.START
            val pet = petWindow()
            params.x = (pet.x + (pet.width - width) / 2)
                .coerceIn(margin, (screen.widthPixels - width - margin).coerceAtLeast(margin))
            // Above the pet when there is room, otherwise as low as the screen allows.
            fun place(height: Int) {
                val lowest = (screen.heightPixels - height - margin).coerceAtLeast(margin)
                params.y = (pet.y - height).coerceIn(margin, lowest)
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            place(view.measuredHeight)
            view.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val height = bottom - top
                if (oldBottom != oldTop && height != oldBottom - oldTop) {
                    place(height)
                    view.post {
                        if (window === view) windowManager.updateViewLayout(view, params)
                    }
                }
            }
        } else {
            params.gravity = Gravity.CENTER
        }
        windowManager.addView(view, params)
        window = view
    }

    private fun petState(): JSONObject =
        runCatching { JSONObject(PetBridge.nativeGetStateJson(enginePtr)) }.getOrDefault(JSONObject())

    private fun foodList() = parseArray(PetBridge.nativeGetFoodListJson(enginePtr)).objects()

    private fun parseArray(json: String): JSONArray =
        runCatching { JSONArray(json) }.getOrDefault(JSONArray())

    private fun JSONArray?.objects(): List<JSONObject> =
        this?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }.orEmpty()

    private fun modeLabel(state: JSONObject) = when {
        state.optBoolean("sleeping") -> "Asleep"
        state.optString("mode") == "PoorCondition" -> "Poor condition"
        else -> state.optString("mode", "Normal")
    }

    private fun modeColor(ui: Ui, state: JSONObject) = when (state.optString("mode")) {
        "Happy" -> ui.success
        "PoorCondition", "Ill" -> ui.danger
        else -> ui.textSub
    }

    private companion object {
        /** Store categories in display order. */
        val CATEGORIES = linkedMapOf(
            "Meal" to "Meals",
            "Snack" to "Snacks",
            "Drink" to "Drinks",
            "Functional" to "Functional",
            "Drug" to "Medicine",
            "Gift" to "Gifts"
        )
    }
}
