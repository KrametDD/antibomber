package com.defense.antibomber.ui.dashboard

import androidx.annotation.StringRes
import com.defense.antibomber.SmsDeliveryPolicy
import org.fossify.messages.R

data class DeliveryModeOption(
    val mode: SmsDeliveryPolicy.Mode,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
    val supportsKeepIntercepted: Boolean,
) {
    companion object {
        val SILENT: DeliveryModeOption = DeliveryModeOption(
            mode = SmsDeliveryPolicy.Mode.SILENT,
            titleRes = R.string.ab_delivery_mode_silent_title,
            descriptionRes = R.string.ab_delivery_mode_silent_desc,
            supportsKeepIntercepted = false,
        )

        val DISCARD_BLOCKED: DeliveryModeOption = DeliveryModeOption(
            mode = SmsDeliveryPolicy.Mode.DISCARD_BLOCKED,
            titleRes = R.string.ab_delivery_mode_discard_blocked_title,
            descriptionRes = R.string.ab_delivery_mode_discard_blocked_desc,
            supportsKeepIntercepted = false,
        )

        val DISCARD_OUTSIDE_ALLOWLIST: DeliveryModeOption = DeliveryModeOption(
            mode = SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST,
            titleRes = R.string.ab_delivery_mode_discard_outside_title,
            descriptionRes = R.string.ab_delivery_mode_discard_outside_desc,
            supportsKeepIntercepted = true,
        )

        val ALL: List<DeliveryModeOption> = listOf(
            SILENT,
            DISCARD_BLOCKED,
            DISCARD_OUTSIDE_ALLOWLIST,
        )

        fun forMode(mode: SmsDeliveryPolicy.Mode): DeliveryModeOption = when (mode) {
            SmsDeliveryPolicy.Mode.SILENT -> SILENT
            SmsDeliveryPolicy.Mode.DISCARD_BLOCKED -> DISCARD_BLOCKED
            SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST -> DISCARD_OUTSIDE_ALLOWLIST
        }

        fun fromModeName(name: String?): DeliveryModeOption = when (name) {
            SmsDeliveryPolicy.Mode.SILENT.name -> SILENT
            SmsDeliveryPolicy.Mode.DISCARD_BLOCKED.name -> DISCARD_BLOCKED
            SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST.name -> DISCARD_OUTSIDE_ALLOWLIST
            else -> forMode(SmsDeliveryPolicy.readMode(name))
        }
    }
}
