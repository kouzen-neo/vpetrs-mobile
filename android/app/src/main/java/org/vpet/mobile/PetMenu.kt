package org.vpet.mobile

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import org.json.JSONArray
import org.json.JSONObject

/** The bottom sheet opened by a long press on the pet. */
class PetMenu(
    private val service: Context,
    private val windowManager: WindowManager,
    private val enginePtr: Long,
    private val onClosePet: () -> Unit
) {
    /** Screens of the menu, laid out like the submenus of the desktop pet. */
    enum class Page(val title: String) {
        MAIN(""), CHAT("Chat"), STORE("Store"), BAG("Backpack"), WORK("Work / Study / Play"),
        TRAVEL("Travel"), SCHEDULE("Schedule"), AGENCY("Agency"), GALLERY("Gallery"),
        SETTINGS("Settings")
    }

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

    // ── Pages ────────────────────────────────────────────────────────────────

    fun show(page: Page = Page.MAIN) {
        dismiss()
        val ui = Ui(service)
        when (page) {
            Page.MAIN -> showMain(ui)
            Page.STORE, Page.BAG -> showFoods(ui, page)
            Page.GALLERY -> showGallery(ui)
            else -> showSheet(ui, page)
        }
    }

    private fun showMain(ui: Ui) = with(ui) {
        val state = petState()
        val life = lifeState()
        val card = card()
        val mode = text("", 12f, textSub, bold = true).apply {
            background = shape(soft, 10)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        card.add(header(this, state.optString("name", "Loris"), mode))
        val (summary, refreshSummary) = petSummary(this)
        card.add(summary)

        val job = jobCard(this, state)
        job?.let { card.add(it.first, top = 10) }

        card.add(divider(this), top = 10)
        val trip = life.optJSONObject("trip")
        if (trip != null) {
            val place = trip.optString("place")
            card.add(entry(this, "Call back from the $place", "${trip.optInt("mins_left")} min") {
                act("recall")
                show()
            })
        }
        val bag = foodList().sumOf { it.optInt("owned") }
        card.add(entry(this, "Work / Study / Play", chevron = true) { show(Page.WORK) })
        card.add(entry(this, "Store", Ui.money(state.optDouble("money", 0.0)), true) { show(Page.STORE) })
        card.add(entry(this, "Backpack", bag.toString(), true) { show(Page.BAG) })
        card.add(row().apply {
            addEvenly(
                listOf(
                    button("Quick Snack") { actAndClose("quick_snack") },
                    button("Quick Drink") { actAndClose("quick_drink") }
                )
            )
        }, top = 4)

        card.add(divider(this), top = 10)
        card.add(row().apply {
            val sleeping = state.optBoolean("sleeping")
            addEvenly(
                listOf(
                    button("Chat") { show(Page.CHAT) },
                    button("Dance") {
                        PetBridge.nativeDance(enginePtr)
                        dismiss()
                    },
                    button(if (sleeping) "Wake up" else "Sleep") {
                        PetBridge.nativeToggleSleep(enginePtr)
                        dismiss()
                    }
                )
            )
        }, top = 10)

        card.add(divider(this), top = 10)
        card.add(entry(this, "Travel", chevron = true) { show(Page.TRAVEL) })
        card.add(entry(this, "Schedule", chevron = true) { show(Page.SCHEDULE) })
        card.add(entry(this, "Gallery", life.optInt("photos_owned").toString(), true) { show(Page.GALLERY) })
        val focus = life.optJSONObject("focus")
        val focusLabel = when {
            focus == null -> "Focus Mode (25 min)"
            focus.optBoolean("resting") -> "Stop Focus (break, ${focus.optInt("mins_left")} min)"
            else -> "Stop Focus (${focus.optInt("mins_left")} min left)"
        }
        card.add(entry(this, focusLabel) { actAndClose("focus") })

        card.add(divider(this), top = 10)
        card.add(entry(this, "Settings", chevron = true) { show(Page.SETTINGS) })
        card.add(row().apply {
            addEvenly(listOf(button("Close pet", color = danger) {
                dismiss()
                onClosePet()
            }))
        }, top = 4)

        onRefresh = { now ->
            mode.text = modeLabel(now)
            mode.setTextColor(modeColor(this, now))
            refreshSummary(now)
            job?.second?.invoke(now)
        }
        openScrolling(this, card)
        refresher.run()
    }

    /** A page that is a scrolling list of rows and buttons. */
    private fun showSheet(ui: Ui, page: Page) = with(ui) {
        val card = card()
        val balance = text(Ui.money(petState().optDouble("money", 0.0)), 13f, textSub, bold = true)
        card.add(header(this, page.title, balance, back = if (page == Page.AGENCY) Page.SCHEDULE else Page.MAIN))
        onRefresh = { now -> balance.text = Ui.money(now.optDouble("money", 0.0)) }
        val content = column()
        card.add(content, top = 6)
        when (page) {
            Page.CHAT -> fillChat(this, content)
            Page.WORK -> fillWork(this, content)
            Page.TRAVEL -> fillTravel(this, content)
            Page.SCHEDULE -> fillSchedule(this, content)
            Page.AGENCY -> fillAgency(this, content)
            Page.SETTINGS -> fillSettings(this, content)
            else -> Unit
        }
        openScrolling(this, card)
        refresher.run()
    }

    /** Stat bars; the second value updates them from a new state. */
    private fun petSummary(ui: Ui): Pair<View, (JSONObject) -> Unit> = with(ui) {
        val exp = StatBar(this, "EXP", 0xFFDBBC7F.toInt())
        val food = StatBar(this, "Food", 0xFFE69875.toInt())
        val drink = StatBar(this, "Drink", 0xFF7FBBB3.toInt())
        val stamina = StatBar(this, "Stamina", 0xFFA7C080.toInt())
        val mood = StatBar(this, "Mood", 0xFFD699B6.toInt())
        val health = StatBar(this, "Health", 0xFFE67E80.toInt())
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
                show()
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

    private fun fillWork(ui: Ui, content: LinearLayout) = with(ui) {
        val level = petState().optInt("level", 1)
        val works = workList()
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

    private fun fillTravel(ui: Ui, content: LinearLayout): Unit = with(ui) {
        val life = lifeState()
        val money = petState().optDouble("money", 0.0)
        val trip = life.optJSONObject("trip")
        if (trip != null) {
            content.add(text("Away at the ${trip.optString("place")}, back in ${trip.optInt("mins_left")} min.", 14f))
            content.add(button("Call back now", color = danger) {
                act("recall")
                show()
            }, top = 10)
            return
        }
        content.add(text("The pet leaves for a while and brings back souvenirs.", 13f, textSub))
        life.optJSONArray("destinations").objects().forEach { place ->
            val name = place.optString("name")
            val cost = place.optDouble("cost", 0.0)
            val detail = "${place.optInt("mins")} min · ${place.optInt("souvenirs")} souvenirs"
            content.add(button("$name  ${Ui.price(cost)}\n$detail", filled = true) {
                actAndClose("trip:$name")
            }.apply { isEnabled = money >= cost }, top = 8)
        }
    }

    private fun fillSchedule(ui: Ui, content: LinearLayout) = with(ui) {
        val life = lifeState()
        val plan = life.optJSONArray("plan")
        val steps = (0 until (plan?.length() ?: 0)).map { plan!!.optString(it) }
        val running = life.optBoolean("running")
        if (steps.isEmpty()) {
            content.add(text("Nothing planned yet. Add work and breaks below.", 13f, textSub))
        } else {
            content.add(text(steps.mapIndexed { i, step -> "${i + 1}. $step" }.joinToString("\n"), 14f))
        }
        fun change(action: String) {
            act(action)
            show(Page.SCHEDULE)
        }
        content.add(row().apply {
            addEvenly(
                listOf(
                    button(if (running) "Stop" else "Start", filled = true) { change("plan_run") }
                        .apply { isEnabled = steps.isNotEmpty() },
                    button("+ Break") { change("plan_break") },
                    button("Clear", color = danger) { change("plan_clear") }
                )
            )
        }, top = 10)
        content.add(entry(this, "Agency packages", chevron = true) { show(Page.AGENCY) }, top = 8)
        content.add(divider(this), top = 6)
        val level = petState().optInt("level", 1)
        workList().filter { level >= it.optInt("level_limit") }.forEach { job ->
            val name = job.optString("name")
            content.add(entry(this, "+ $name", job.optString("kind")) { change("plan_add:$name") })
        }
    }

    private fun fillAgency(ui: Ui, content: LinearLayout) = with(ui) {
        val life = lifeState()
        content.add(text("A package lets scheduled jobs run for several days. The agency keeps a commission.", 13f, textSub))
        val signed = life.optJSONArray("signed")
        for (i in 0 until (signed?.length() ?: 0)) {
            content.add(text("✓ ${signed!!.optString(i)}", 13f, success, bold = true), top = 6)
        }
        life.optJSONArray("packages").objects().forEachIndexed { index, offer ->
            val percent = (offer.optDouble("commission", 0.0) * 100).toInt()
            val label = "${offer.optString("name")}  ${Ui.price(offer.optDouble("price", 0.0))}"
            val detail = "${offer.optString("kind")} · ${offer.optInt("days")} days · $percent% commission"
            content.add(button("$label\n$detail") {
                act("package:$index")
                show(Page.AGENCY)
            }, top = 8)
        }
    }

    private fun fillSettings(ui: Ui, content: LinearLayout) = with(ui) {
        val prefs = lifeState().optJSONObject("prefs") ?: JSONObject()
        fun toggle(label: String, value: String, key: String) =
            content.add(entry(this, label, value) {
                act("pref:$key")
                show(Page.SETTINGS)
            })
        fun switch(label: String, field: String) =
            toggle(label, if (prefs.optBoolean(field)) "On" else "Off", field)
        toggle("Liveliness", prefs.optString("liveliness"), "liveliness")
        switch("Random naps", "naps")
        switch("Follow the clock", "clock")
        switch("Notice when I'm away", "away")
        switch("Daily gift", "gift")
        content.add(divider(this), top = 8)
        content.add(entry(this, "Birthday party") { actAndClose("party") })
        content.add(entry(this, "App settings (size, AI chat)", chevron = true) {
            dismiss()
            service.startActivity(
                Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        })
    }

    private fun feed(name: String) {
        val result = PetBridge.nativeFeed(enginePtr, name)
        if (result.startsWith("feed_error: ")) {
            toast(result.removePrefix("feed_error: "))
        } else {
            dismiss()
        }
    }

    // ── Store and backpack ───────────────────────────────────────────────────

    private fun showFoods(ui: Ui, page: Page) {
        val bag = page == Page.BAG
        val foods = foodList()
        val images = FoodImages(ui.dp(56)).also { foodImages = it }
        with(ui) {
            val card = card()
            val balance = text("", 13f, textSub, bold = true)
            card.add(header(this, page.title, balance, back = Page.MAIN))
            onRefresh = { now -> balance.text = Ui.money(now.optDouble("money", 0.0)) }

            lateinit var adapter: FoodAdapter
            // Buying keeps the store open; the backpack is where food is eaten.
            val pick = { name: String ->
                if (bag) {
                    feed(name)
                } else if (act("buy:$name")) {
                    adapter.update(foodList())
                    onRefresh(petState())
                    toast("$name is in the backpack")
                }
            }
            adapter = FoodAdapter(this, images, foods, bag, pick)
            val search = input("Search...").apply { setSingleLine() }
            card.add(search, top = 10)

            var category: String? = null
            val chips = row()
            fun applyFilter() = adapter.filter(search.text.toString().trim(), category)
            val categories = listOf<Pair<String, String?>>("All" to null) +
                foods.filter { !bag || it.optInt("owned") > 0 }.map { it.optString("category") }.distinct()
                    .sortedBy { CATEGORIES.keys.indexOf(it) }
                    .map { (CATEGORIES[it] ?: it) to it }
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
            applyFilter()

            val frame = FrameLayout(service)
            val empty = text(if (bag) "Nothing here yet" else "Nothing found", color = textSub).apply { gravity = Gravity.CENTER }
            frame.addView(ListView(service).apply {
                divider = null
                dividerHeight = dp(6)
                this.adapter = adapter
                emptyView = empty
            })
            frame.addView(empty)
            val screenHeight = service.resources.displayMetrics.heightPixels
            val listHeight = (screenHeight - dp(230)).coerceIn(dp(120), dp(480))
            card.addView(
                frame,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, listHeight)
                    .apply { topMargin = dp(10) }
            )
            open(this, card)
        }
        refresher.run()
    }

    // ── Gallery ──────────────────────────────────────────────────────────────

    private fun showGallery(ui: Ui) {
        val photos = parseArray(PetBridge.nativeLifeJson(enginePtr, true)).objects()
        val images = FoodImages(ui.dp(72)).also { foodImages = it }
        with(ui) {
            val card = card()
            val owned = photos.count { it.optBoolean("owned") }
            val count = text("$owned / ${photos.size}", 13f, textSub, bold = true)
            card.add(header(this, Page.GALLERY.title, count, back = Page.MAIN))
            val list = ListView(service).apply {
                divider = null
                dividerHeight = dp(6)
                adapter = PhotoAdapter(this@with, images, photos, ::buyPhoto, ::showPhoto)
            }
            val screenHeight = service.resources.displayMetrics.heightPixels
            card.addView(
                list,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (screenHeight - dp(140)).coerceIn(dp(120), dp(520))
                ).apply { topMargin = dp(10) }
            )
            open(this, card)
        }
    }

    private fun buyPhoto(photo: JSONObject) {
        if (act("buy_photo:${photo.optString("id")}")) show(Page.GALLERY)
    }

    /** One unlocked picture, as large as the screen allows. */
    private fun showPhoto(photo: JSONObject) {
        dismiss()
        val ui = Ui(service)
        val screen = service.resources.displayMetrics
        val images = FoodImages(screen.widthPixels).also { foodImages = it }
        with(ui) {
            val card = card()
            card.add(header(this, photo.optString("name"), text("", 13f), back = Page.GALLERY))
            val picture = ImageView(service).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = photo.optString("name")
            }
            images.load(photoPath(photo), picture)
            card.addView(
                picture,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (screen.heightPixels * 0.55f).toInt()
                ).apply { topMargin = dp(8) }
            )
            val desc = photo.optString("desc")
            if (desc.isNotEmpty()) card.add(text(desc, 13f, textSub), top = 8)
            openScrolling(this, card)
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** A tall row for a finger: label, value and an arrow when it opens a page. */
    private fun entry(
        ui: Ui,
        label: String,
        value: String = "",
        chevron: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout = with(ui) {
        row().apply {
            minimumHeight = dp(48)
            setPadding(dp(8), 0, dp(8), 0)
            addView(text(label, 15f), weighted())
            addView(text(value, 13f, textSub))
            if (chevron) addView(text("  ›", 20f, textSub))
            val ripple = ColorStateList.valueOf(soft)
            background = RippleDrawable(ripple, null, shape(surface, 10))
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun header(
        ui: Ui,
        title: String,
        extra: View,
        back: Page? = null
    ): LinearLayout = with(ui) {
        row().apply {
            if (back != null) {
                addView(text("‹", 28f, textSub).apply {
                    contentDescription = "Back"
                    gravity = Gravity.CENTER
                    minWidth = dp(40)
                    minHeight = dp(44)
                    setOnClickListener { show(back) }
                })
            }
            addView(text(title, 18f, bold = true), weighted())
            addView(extra)
            addView(text("✕", 18f, textSub).apply {
                contentDescription = "Close menu"
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                minWidth = dp(44)
                minHeight = dp(44)
                setOnClickListener { dismiss() }
            })
        }
    }

    private fun divider(ui: Ui) = View(service).apply {
        setBackgroundColor(ui.outline)
        minimumHeight = ui.dp(1)
    }

    private fun openScrolling(ui: Ui, card: LinearLayout) {
        val screen = service.resources.displayMetrics
        val scroll = LimitedScrollView(service, (screen.heightPixels * 0.85f).toInt())
        scroll.background = card.background
        card.background = null
        scroll.addView(card)
        open(ui, scroll)
    }

    /** Attach [view] as a sheet at the bottom of the screen, within reach of the thumb. */
    @SuppressLint("ClickableViewAccessibility")
    private fun open(ui: Ui, view: View) {
        val screen = service.resources.displayMetrics
        val margin = ui.dp(8)
        val params = WindowManager.LayoutParams(
            (screen.widthPixels - margin * 2).coerceAtMost(ui.dp(440)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        params.y = margin
        view.setOnTouchListener { _, event ->
            (event.action == MotionEvent.ACTION_OUTSIDE).also { if (it) dismiss() }
        }
        windowManager.addView(view, params)
        window = view
    }

    private fun petState(): JSONObject = parseObject(PetBridge.nativeGetStateJson(enginePtr))

    private fun lifeState(): JSONObject = parseObject(PetBridge.nativeLifeJson(enginePtr, false))

    private fun parseObject(json: String?): JSONObject =
        runCatching { JSONObject(json.orEmpty()) }.getOrDefault(JSONObject())

    /** Run a daily-life command, showing why when it is refused. */
    private fun act(action: String): Boolean {
        val result = PetBridge.nativeLifeAction(enginePtr, action)
        if (result != "ok") toast(result)
        return result == "ok"
    }

    private fun actAndClose(action: String) {
        if (act(action)) dismiss()
    }

    private fun toast(message: String) = Toast.makeText(service, message, Toast.LENGTH_SHORT).show()

    private fun foodList() = parseArray(PetBridge.nativeGetFoodListJson(enginePtr)).objects()

    private fun workList() = parseArray(PetBridge.nativeGetWorkListJson(enginePtr)).objects()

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
