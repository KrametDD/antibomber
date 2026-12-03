package com.defense.antibomber.ui.dashboard

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberLogEmptyBinding

enum class EmptyLogState {
    HIDDEN,
    NO_EVENTS_YET,
    NO_MATCHES,
}

class EmptyLogAdapter : RecyclerView.Adapter<EmptyLogAdapter.EmptyViewHolder>() {

    var currentState: EmptyLogState = EmptyLogState.HIDDEN
        private set

    fun submitState(isListEmpty: Boolean, hasAnyLogEntries: Boolean) {
        val next = when {
            !isListEmpty -> EmptyLogState.HIDDEN
            hasAnyLogEntries -> EmptyLogState.NO_MATCHES
            else -> EmptyLogState.NO_EVENTS_YET
        }
        updateState(next)
    }

    fun updateState(next: EmptyLogState) {
        val previous = currentState
        if (previous == next) return
        val wasVisible = previous != EmptyLogState.HIDDEN
        val isVisible = next != EmptyLogState.HIDDEN
        currentState = next
        when {
            !wasVisible && isVisible -> notifyItemInserted(0)
            wasVisible && !isVisible -> notifyItemRemoved(0)
            wasVisible && isVisible -> notifyItemChanged(0)
        }
    }

    override fun getItemCount(): Int = if (currentState == EmptyLogState.HIDDEN) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EmptyViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = AntibomberLogEmptyBinding.inflate(inflater, parent, false)
        return EmptyViewHolder(binding)
    }

    override fun onBindViewHolder(holder: EmptyViewHolder, position: Int) {
        holder.bind(currentState)
    }

    class EmptyViewHolder(
        private val binding: AntibomberLogEmptyBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(state: EmptyLogState) {
            when (state) {
                EmptyLogState.NO_EVENTS_YET -> {
                    binding.ivEmptyLogIcon.setImageResource(R.drawable.ab_ic_shield_inactive)
                    binding.tvEmptyLogMessage.setText(R.string.ab_empty_log)
                }
                EmptyLogState.NO_MATCHES -> {
                    binding.ivEmptyLogIcon.setImageResource(R.drawable.ab_ic_search)
                    binding.tvEmptyLogMessage.setText(R.string.ab_senders_no_matches)
                }
                EmptyLogState.HIDDEN -> Unit
            }
        }
    }
}
