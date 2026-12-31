package com.dnt.hyperos4viethoa.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.dnt.hyperos4viethoa.R
import com.dnt.hyperos4viethoa.data.BloatwareItem

class BloatwareAdapter(
    private val onToggleSelect: (BloatwareItem, Boolean) -> Unit,
    private val onRestoreClick: (BloatwareItem) -> Unit
) : RecyclerView.Adapter<BloatwareAdapter.VH>() {

    private var items: List<BloatwareItem> = emptyList()

    fun submitList(list: List<BloatwareItem>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_bloatware, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvTitle.text = item.title
        holder.tvPkg.text = "${item.packageName} • ${item.category} • ${item.safetyLevel}"
        holder.tvDesc.text = item.description

        holder.cbSelect.setOnCheckedChangeListener(null)
        holder.cbSelect.isChecked = item.isSelected
        holder.cbSelect.isEnabled = item.isInstalled
        holder.cbSelect.setOnCheckedChangeListener { _, checked ->
            item.isSelected = checked
            onToggleSelect(item, checked)
        }

        if (item.isInstalled) {
            holder.tvStatus.text = "Đang cài"
            holder.btnRestore.visibility = View.GONE
        } else {
            holder.tvStatus.text = "Đã gỡ / Không có"
            holder.btnRestore.visibility = View.VISIBLE
            holder.btnRestore.setOnClickListener { onRestoreClick(item) }
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val cbSelect: CheckBox = v.findViewById(R.id.cbBloatSelect)
        val tvTitle: TextView = v.findViewById(R.id.tvBloatTitle)
        val tvPkg: TextView = v.findViewById(R.id.tvBloatPkg)
        val tvDesc: TextView = v.findViewById(R.id.tvBloatDesc)
        val tvStatus: TextView = v.findViewById(R.id.tvBloatStatus)
        val btnRestore: Button = v.findViewById(R.id.btnBloatRestore)
    }
}
