package com.defense.antibomber.ui.dashboard

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import java.util.Date

object LogTimeFormatter {
    private const val SHORT_PAST_FLAGS: Int =
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME

    private const val FULL_DATE_TIME_FLAGS: Int =
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME

    fun formatShort(context: Context, receivedAt: Long): String {
        if (receivedAt <= 0L) return ""
        return if (DateUtils.isToday(receivedAt)) {
            DateFormat.getTimeFormat(context).format(Date(receivedAt))
        } else {
            DateUtils.formatDateTime(context, receivedAt, SHORT_PAST_FLAGS)
        }
    }

    fun formatFull(context: Context, receivedAt: Long): String {
        if (receivedAt <= 0L) return ""
        return DateUtils.formatDateTime(context, receivedAt, FULL_DATE_TIME_FLAGS)
    }
}
