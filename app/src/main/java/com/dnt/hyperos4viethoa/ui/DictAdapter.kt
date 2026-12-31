package com.dnt.hyperos4viethoa.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.dnt.hyperos4viethoa.R
import com.dnt.hyperos4viethoa.data.DictEntry

class DictAdapter(
    private val onDeleteCustom: (DictEntry) -> Unit
) : RecyclerView.Adapter<DictAdapter.VH>() {

    private var items: List<DictEntry> = emptyList()

    fun submitList(list: List<DictEntry>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_dict_entry, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvSource.text = item.source
        holder.tvTarget.text = item.target
        holder.tvBadge.visibility = if (item.isCustom) View.VISIBLE else View.GONE
        holder.btnDelete.visibility = if (item.isCustom) View.VISIBLE else View.GONE
        holder.btnDelete.setOnClickListener { onDeleteCustom(item) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvSource: TextView = v.findViewById(R.id.tvDictSource)
        val tvTarget: TextView = v.findViewById(R.id.tvDictTarget)
        val tvBadge: TextView = v.findViewById(R.id.tvDictBadge)
        val btnDelete: ImageButton = v.findViewById(R.id.btnDeleteDict)
    }
}
