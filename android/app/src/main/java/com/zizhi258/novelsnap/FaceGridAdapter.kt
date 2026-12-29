package com.zizhi258.novelsnap

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class FaceGridAdapter(
    private val baseUrlProvider: () -> String,
    private val onSelect: (FaceItem) -> Unit,
) : RecyclerView.Adapter<FaceGridAdapter.VH>() {

    private var items: List<FaceItem> = emptyList()
    private var selectedFile: String = ""

    fun submit(list: List<FaceItem>, selected: String) {
        items = list
        selectedFile = selected
        notifyDataSetChanged()
    }

    fun setSelected(file: String) {
        selectedFile = file
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_face_card, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val active = item.file.equals(selectedFile, ignoreCase = true)
        holder.root.setBackgroundResource(
            if (active) R.drawable.bg_face_card_active else R.drawable.bg_face_card
        )
        holder.label.text = item.label
        holder.tags.text = item.tags.ifBlank { item.file.removeSuffix(".safetensors") }

        if (item.previewUrl.isBlank()) {
            holder.thumb.setImageDrawable(null)
            holder.thumb.visibility = View.GONE
            holder.special.visibility = View.VISIBLE
            holder.special.text = if (item.file == "none") "✕" else "✦"
        } else {
            holder.special.visibility = View.GONE
            holder.thumb.visibility = View.VISIBLE
            holder.thumb.tag = item.previewUrl
            val baseUrl = baseUrlProvider()
            val cached = BitmapCache.get("$baseUrl${item.previewUrl}")
            if (cached != null) {
                holder.thumb.setImageBitmap(cached)
            } else {
                holder.thumb.setImageDrawable(null)
                BitmapCache.load(baseUrl, item.previewUrl) { url, bmp ->
                    if (holder.thumb.tag == url && bmp != null) {
                        holder.thumb.setImageBitmap(bmp)
                    }
                }
            }
        }

        holder.root.setOnClickListener {
            selectedFile = item.file
            notifyDataSetChanged()
            onSelect(item)
        }
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val root: View = view.findViewById(R.id.faceCardRoot)
        val thumb: ImageView = view.findViewById(R.id.ivItemThumb)
        val special: TextView = view.findViewById(R.id.tvItemSpecial)
        val label: TextView = view.findViewById(R.id.tvItemLabel)
        val tags: TextView = view.findViewById(R.id.tvItemTags)
    }
}
