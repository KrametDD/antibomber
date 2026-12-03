package com.defense.antibomber.ui.lists

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.defense.antibomber.data.SenderRuleEntity
import com.defense.antibomber.domain.SenderKind
import org.fossify.messages.R
import org.fossify.messages.databinding.ItemSenderEntryBinding

class SenderEntriesAdapter(
    private val onItemClick: (SenderRuleEntity) -> Unit,
    private val onEditClick: (SenderRuleEntity) -> Unit,
    private val onDeleteClick: (SenderRuleEntity) -> Unit,
) : ListAdapter<SenderRuleEntity, SenderEntriesAdapter.SenderEntryViewHolder>(DiffCallback) {

    fun getItemAt(position: Int): SenderRuleEntity? {
        return if (position in 0 until itemCount) getItem(position) else null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SenderEntryViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = ItemSenderEntryBinding.inflate(inflater, parent, false)
        return SenderEntryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SenderEntryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class SenderEntryViewHolder(
        private val binding: ItemSenderEntryBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(rule: SenderRuleEntity) {
            val iconRes = when (rule.kind) {
                SenderKind.PHONE -> R.drawable.ab_ic_phone
                SenderKind.ALPHANUMERIC -> R.drawable.ab_ic_alphanumeric
            }
            binding.ivSenderKindIcon.setImageResource(iconRes)
            binding.tvSenderDisplay.text = rule.displayLabel

            val showNormalized = rule.kind == SenderKind.PHONE && rule.normalizedKey != rule.displayLabel
            binding.tvSenderNormalized.isVisible = showNormalized
            binding.tvSenderNormalized.text = if (showNormalized) rule.normalizedKey else ""

            binding.root.setOnClickListener { onItemClick(rule) }
            binding.btnEditSender.setOnClickListener { onEditClick(rule) }
            binding.btnDeleteSender.setOnClickListener { onDeleteClick(rule) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<SenderRuleEntity>() {
        override fun areItemsTheSame(oldItem: SenderRuleEntity, newItem: SenderRuleEntity): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: SenderRuleEntity, newItem: SenderRuleEntity): Boolean {
            return oldItem == newItem
        }
    }
}
