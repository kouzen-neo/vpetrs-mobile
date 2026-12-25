package org.vpet.mobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors

/** Decodes food pictures at about [sizePx] on a background thread. */
class FoodImages(private val sizePx: Int) {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun load(path: String, into: ImageView) {
        into.tag = path
        val cached = cache.get(path)
        into.setImageBitmap(cached)
        if (cached != null || path.isEmpty()) return
        executor.execute {
            val bitmap = decode(path) ?: return@execute
            cache.put(path, bitmap)
            // The row may show another food by now.
            main.post { if (into.tag == path) into.setImageBitmap(bitmap) }
        }
    }

    fun close() {
        executor.shutdownNow()
    }

    private fun decode(path: String): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        options.inSampleSize = 1
        while (minOf(options.outWidth, options.outHeight) / (options.inSampleSize * 2) >= sizePx) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(path, options)
    }
}

class FoodAdapter(
    private val ui: Ui,
    private val images: FoodImages,
    private val foods: List<JSONObject>,
    private val onBuy: (String) -> Unit
) : BaseAdapter() {
    private var shown = foods

    private class Row(val icon: ImageView, val name: TextView, val details: TextView, val buy: Button)

    fun filter(query: String, category: String?) {
        shown = foods.filter {
            it.optString("name").contains(query, ignoreCase = true) &&
                (category == null || it.optString("category") == category)
        }
        notifyDataSetChanged()
    }

    override fun getCount() = shown.size
    override fun getItem(position: Int) = shown[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = false

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: createRow()
        val row = view.tag as Row
        val food = shown[position]
        val name = food.optString("name")
        images.load(food.optString("image_path"), row.icon)
        row.name.text = name
        row.details.text = listOf("effects", "buffs", "desc")
            .map { food.optString(it).trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        row.buy.text = Ui.price(food.optDouble("price", 0.0))
        row.buy.contentDescription = "Buy $name"
        row.buy.setOnClickListener { onBuy(name) }
        return view
    }

    private fun createRow(): View = with(ui) {
        val icon = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val name = text("", 14f, bold = true)
        val details = text("", 12f, textSub)
        val buy = button("", filled = true) {}
        row().apply {
            background = shape(soft, 12)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })
            addView(column().apply {
                add(name)
                add(details)
            }, weighted().apply { marginEnd = dp(8) })
            addView(buy)
            tag = Row(icon, name, details, buy)
        }
    }
}
