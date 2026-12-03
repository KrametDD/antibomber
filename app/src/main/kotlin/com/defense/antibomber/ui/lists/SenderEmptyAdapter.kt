package com.defense.antibomber.ui.lists

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberSenderListEmptyBinding

enum class SenderEmptyState {
    HIDDEN,
    LIST_EMPTY,
    NO_MATCHES,
}

class SenderEmptyAdapter : RecyclerView.Adapter<SenderEmptyAdapter.EmptyViewHolder>() {

    var currentState: SenderEmptyState = SenderEmptyState.HIDDEN
        private set

    fun submitState(isListEmpty: Boolean, hasAnyEntriesInActiveTab: Boolean) {
        val next = when {
            !isListEmpty -> SenderEmptyState.HIDDEN
            hasAnyEntriesInActiveTab -> SenderEmptyState.NO_MATCHES
            else -> SenderEmptyState.LIST_EMPTY
        }
        updateState(next)
    }

    fun updateState(next: SenderEmptyState) {
        val previous = currentState
        if (previous == next) return
        val wasVisible = previous != SenderEmptyState.HIDDEN
        val isVisible = next != SenderEmptyState.HIDDEN
        currentState = next
        when {
            !wasVisible && isVisible -> notifyItemInserted(0)
            wasVisible && !isVisible -> notifyItemRemoved(0)
            wasVisible && isVisible -> notifyItemChanged(0)
        }
    }

    override fun getItemCount(): Int = if (currentState == SenderEmptyState.HIDDEN) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EmptyViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = AntibomberSenderListEmptyBinding.inflate(inflater, parent, false)
        return EmptyViewHolder(binding)
    }

    override fun onBindViewHolder(holder: EmptyViewHolder, position: Int) {
        holder.bind(currentState)
    }

    class EmptyViewHolder(
        private val binding: AntibomberSenderListEmptyBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(state: SenderEmptyState) {
            when (state) {
                SenderEmptyState.LIST_EMPTY -> {
                    binding.ivEmptySendersIcon.setImageResource(R.drawable.ab_ic_lists)
                    binding.tvEmptySendersMessage.setText(R.string.ab_senders_empty)
                }
                SenderEmptyState.NO_MATCHES -> {
                    binding.ivEmptySendersIcon.setImageResource(R.drawable.ab_ic_search)
                    binding.tvEmptySendersMessage.setText(R.string.ab_senders_no_matches)
                }
                SenderEmptyState.HIDDEN -> Unit
            }
        }
    }
}
