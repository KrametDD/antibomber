package com.defense.antibomber.ui.dashboard

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.defense.antibomber.SmsDeliveryPolicy
import org.fossify.messages.R
import org.fossify.messages.databinding.ItemAntibomberLogBinding

internal data class LogStatusVisuals(
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
    @ColorRes val foregroundColorRes: Int,
    @ColorRes val containerColorRes: Int,
)

internal object LogEntryPresentation {
    fun visualsFor(status: LogEntryStatus): LogStatusVisuals = when (status) {
        LogEntryStatus.INTERCEPTED -> LogStatusVisuals(
            labelRes = R.string.ab_log_badge_intercepted,
            iconRes = R.drawable.ab_ic_event_intercepted,
            foregroundColorRes = R.color.ab_status_intercepted,
            containerColorRes = R.color.ab_status_intercepted_container,
        )
        LogEntryStatus.SILENCED -> LogStatusVisuals(
            labelRes = R.string.ab_log_badge_silenced,
            iconRes = R.drawable.ab_ic_event_silenced,
            foregroundColorRes = R.color.ab_status_silenced,
            containerColorRes = R.color.ab_status_silenced_container,
        )
        LogEntryStatus.DISCARDED -> LogStatusVisuals(
            labelRes = R.string.ab_log_badge_discarded,
            iconRes = R.drawable.ab_ic_event_discarded,
            foregroundColorRes = R.color.ab_status_discarded,
            containerColorRes = R.color.ab_status_discarded_container,
        )
        LogEntryStatus.RESTORED -> LogStatusVisuals(
            labelRes = R.string.ab_log_badge_restored,
            iconRes = R.drawable.ab_ic_event_restored,
            foregroundColorRes = R.color.ab_status_restored,
            containerColorRes = R.color.ab_status_restored_container,
        )
    }

    fun resolvePreviewText(context: Context, item: LogItemUiModel): String {
        if (item.hasBody) {
            return item.previewText ?: context.getString(R.string.ab_empty_sms)
        }
        return if (item.status == LogEntryStatus.RESTORED) {
            context.getString(R.string.ab_log_detail_restored_status)
        } else {
            context.getString(resolveDecisionDescriptionRes(item.entity.decision))
        }
    }

    fun resolveDetailBodyText(
        context: Context,
        body: String?,
        decision: String,
        isRestored: Boolean,
    ): String {
        if (body != null) {
            return if (body.isNotEmpty()) body else context.getString(R.string.ab_empty_sms)
        }
        return if (isRestored) {
            context.getString(R.string.ab_log_detail_restored_status)
        } else {
            context.getString(resolveDecisionDescriptionRes(decision))
        }
    }

    @StringRes
    fun resolveDecisionDescriptionRes(decision: String): Int = when (decision) {
        SmsDeliveryPolicy.Delivery.DISCARD.name -> R.string.ab_log_discarded
        SmsDeliveryPolicy.Delivery.STORE_WITHOUT_ALERT.name -> R.string.ab_log_silenced
        else -> R.string.ab_log_hidden
    }
}

class FilterLogAdapter(
    private val onItemClick: (LogItemUiModel) -> Unit,
    private val onDeleteClick: (LogItemUiModel) -> Unit,
    private val timeFormatter: (Context, Long) -> String = LogTimeFormatter::formatShort,
) : ListAdapter<LogItemUiModel, FilterLogAdapter.LogViewHolder>(DiffCallback) {

    fun getItemAt(position: Int): LogItemUiModel? {
        return if (position in 0 until itemCount) getItem(position) else null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LogViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = ItemAntibomberLogBinding.inflate(inflater, parent, false)
        return LogViewHolder(binding)
    }

    override fun onBindViewHolder(holder: LogViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class LogViewHolder(
        private val binding: ItemAntibomberLogBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: LogItemUiModel) {
            val context = binding.root.context
            val visuals = LogEntryPresentation.visualsFor(item.status)
            val foregroundColor = ContextCompat.getColor(context, visuals.foregroundColorRes)
            val containerColor = ContextCompat.getColor(context, visuals.containerColorRes)

            binding.logStatusBadgeContainer.setCardBackgroundColor(containerColor)
            binding.ivLogStatusIcon.setImageResource(visuals.iconRes)
            binding.ivLogStatusIcon.imageTintList = ColorStateList.valueOf(foregroundColor)
            binding.tvLogStatusBadge.setText(visuals.labelRes)
            binding.tvLogStatusBadge.setTextColor(foregroundColor)

            binding.tvLogSender.text = if (item.isUnknownSender) {
                context.getString(R.string.ab_unknown_sender)
            } else {
                item.displaySender
            }

            val formattedTime = timeFormatter(context, item.entity.receivedAt)
            binding.tvLogTime.text = formattedTime
            binding.tvLogTime.isVisible = formattedTime.isNotEmpty()

            binding.tvLogText.text = LogEntryPresentation.resolvePreviewText(context, item)

            binding.root.setOnClickListener { onItemClick(item) }
            binding.btnDeleteLogItem.setOnClickListener { onDeleteClick(item) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<LogItemUiModel>() {
        override fun areItemsTheSame(oldItem: LogItemUiModel, newItem: LogItemUiModel): Boolean {
            return oldItem.entity.id == newItem.entity.id
        }

        override fun areContentsTheSame(oldItem: LogItemUiModel, newItem: LogItemUiModel): Boolean {
            return oldItem == newItem
        }
    }
}
