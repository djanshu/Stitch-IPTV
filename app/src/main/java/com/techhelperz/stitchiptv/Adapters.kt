package com.techhelperz.stitchiptv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** Category chips row (horizontal). */
class CategoryAdapter(
    private val onClick: (String) -> Unit
) : RecyclerView.Adapter<CategoryAdapter.Holder>() {

    private var items: List<String> = emptyList()
    var selected: String = "All"

    fun submit(list: List<String>, selectedCategory: String) {
        items = list
        selected = selectedCategory
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.categoryName)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val category = items[position]
        holder.name.text = category
        holder.name.isSelected = category == selected
        holder.itemView.setOnClickListener { onClick(category) }
    }

    override fun getItemCount(): Int = items.size
}

/** Channel / movie / series cards, in grid or list layout. */
class EntryAdapter(
    private val grid: Boolean,
    private val isFavorite: (Entry) -> Boolean,
    private val onClick: (Entry, Int) -> Unit,
    private val onLongClick: (Entry) -> Unit
) : RecyclerView.Adapter<EntryAdapter.Holder>() {

    private var items: List<Entry> = emptyList()

    fun submit(list: List<Entry>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val logo: ImageView = view.findViewById(R.id.logo)
        val name: TextView = view.findViewById(R.id.name)
        val subtitle: TextView = view.findViewById(R.id.subtitle)
        val fav: TextView = view.findViewById(R.id.fav)
        val quality: TextView = view.findViewById(R.id.quality)
        val rating: TextView = view.findViewById(R.id.rating)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val layout = if (grid) R.layout.item_entry_grid else R.layout.item_entry_list
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = items[position]
        holder.name.text = entry.name
        val epg = if (entry.section == Section.LIVE) EpgStore.line(entry) else null
        holder.subtitle.text = epg ?: listOfNotNull(yearOf(entry.name), entry.category).distinct().joinToString("  •  ")
        holder.fav.text = if (isFavorite(entry)) "★" else ""
        val q = qualityOf(entry.name)
        holder.quality.text = q ?: ""
        holder.quality.visibility = if (q == null) View.GONE else View.VISIBLE
        val r = ratingOf(entry)
        holder.rating.text = r ?: ""
        holder.rating.visibility = if (r == null) View.GONE else View.VISIBLE
        ImageLoader.load(entry.logo, holder.logo)
        holder.itemView.setOnClickListener { onClick(entry, holder.bindingAdapterPosition) }
        holder.itemView.setOnLongClickListener {
            onLongClick(entry)
            true
        }
    }

    override fun getItemCount(): Int = items.size
}

fun qualityOf(name: String): String? {
    val n = name.uppercase()
    return when {
        "4K" in n || "UHD" in n -> "4K"
        "1080" in n || "FHD" in n -> "1080p"
        "720" in n -> "720p"
        Regex("\\bHD\\b").containsMatchIn(n) -> "HD"
        else -> null
    }
}

fun ratingOf(entry: Entry): String? {
    val plot = entry.plot ?: return null
    val m = Regex("(?:rating|imdb)\\D{0,6}([0-9](?:\\.[0-9])?)", RegexOption.IGNORE_CASE)
        .find(plot) ?: return null
    return m.groupValues[1]
}

fun yearOf(name: String): String? =
    Regex("\\b(19|20)\\d{2}\\b").find(name)?.value
