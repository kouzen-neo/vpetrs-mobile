package org.vpet.mobile

import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** Where [FoodImages] finds the picture of a gallery photo. */
fun photoPath(photo: JSONObject) = "${photo.optString("archive")}::${photo.optString("entry")}"

/** Gallery rows: unlocked photos show their picture, the rest how to get them. */
class PhotoAdapter(
    private val ui: Ui,
    private val images: FoodImages,
    private val photos: List<JSONObject>,
    private val onBuy: (JSONObject) -> Unit,
    private val onView: (JSONObject) -> Unit
) : BaseAdapter() {
    private class Row(val icon: ImageView, val name: TextView, val details: TextView, val action: Button)

    override fun getCount() = photos.size
    override fun getItem(position: Int) = photos[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = false

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: createRow()
        val row = view.tag as Row
        val photo = photos[position]
        val owned = photo.optBoolean("owned")
        val forSale = !owned && !photo.isNull("price")
        images.load(if (owned) photoPath(photo) else "", row.icon)
        row.name.text = if (owned) photo.optString("name") else "🔒 ${photo.optString("name")}"
        row.details.text = if (owned) photo.optString("desc") else photo.optString("requirement")
        row.action.visibility = if (owned || forSale) View.VISIBLE else View.GONE
        row.action.text = if (owned) "View" else Ui.price(photo.optDouble("price", 0.0))
        row.action.setOnClickListener { if (owned) onView(photo) else onBuy(photo) }
        return view
    }

    private fun createRow(): View = with(ui) {
        val icon = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val name = text("", 14f, bold = true)
        val details = text("", 12f, textSub).apply { maxLines = 3 }
        val action = button("", filled = true) {}
        row().apply {
            background = shape(soft, 12)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addView(icon, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(10) })
            addView(column().apply {
                add(name)
                add(details)
            }, weighted().apply { marginEnd = dp(8) })
            addView(action)
            tag = Row(icon, name, details, action)
        }
    }
}
