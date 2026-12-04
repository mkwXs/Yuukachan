package com.smartledger.prototype

import android.icu.util.Calendar
import android.icu.util.ChineseCalendar
import android.icu.util.TimeZone
import android.icu.util.ULocale
import java.time.LocalDate
import java.time.MonthDay
import java.time.YearMonth
import java.time.ZoneId

internal enum class MainlandDayStatus(val badge: String, val label: String) {
    Holiday("休", "放假"),
    Workday("班", "调休上班"),
}

internal data class ChineseLifeDay(
    val lunarLabel: String,
    val fullLunarLabel: String,
    val festival: String?,
    val status: MainlandDayStatus?,
)

private val chineseZone = ZoneId.of("Asia/Shanghai")
private val lunarMonths = listOf("正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊")
private val lunarDays = listOf(
    "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
    "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
    "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十",
)
private val solarFestivals = mapOf(
    MonthDay.of(1, 1) to "元旦",
    MonthDay.of(2, 14) to "情人节",
    MonthDay.of(3, 8) to "妇女节",
    MonthDay.of(3, 12) to "植树节",
    MonthDay.of(5, 1) to "劳动节",
    MonthDay.of(5, 4) to "青年节",
    MonthDay.of(6, 1) to "儿童节",
    MonthDay.of(7, 1) to "建党节",
    MonthDay.of(8, 1) to "建军节",
    MonthDay.of(9, 10) to "教师节",
    MonthDay.of(10, 1) to "国庆节",
    MonthDay.of(12, 24) to "平安夜",
    MonthDay.of(12, 25) to "圣诞节",
)
private val lunarFestivals = mapOf(
    (1 to 1) to "春节",
    (1 to 15) to "元宵节",
    (2 to 2) to "龙抬头",
    (5 to 5) to "端午节",
    (7 to 7) to "七夕",
    (7 to 15) to "中元节",
    (8 to 15) to "中秋节",
    (9 to 9) to "重阳节",
    (12 to 8) to "腊八节",
)

// Hong Kong Observatory Gregorian–Lunar conversion tables for 2025–2027.
// https://www.hko.gov.hk/sc/gts/time/conversion.htm
private val qingmingDayInApril = mapOf(2025 to 4, 2026 to 5, 2027 to 5)

private data class MainlandSchedule(
    val daysOff: List<ClosedRange<MonthDay>>,
    val adjustedWorkdays: Set<MonthDay>,
)

private fun holidays(month: Int, from: Int, to: Int = from): ClosedRange<MonthDay> =
    MonthDay.of(month, from)..MonthDay.of(month, to)

private val mainlandSchedules = mapOf(
    // 国办发明电〔2024〕12号
    // https://www.gov.cn/gongbao/2024/issue_11726/material/gwygb202433.pdf#page=24
    2025 to MainlandSchedule(
        daysOff = listOf(
            holidays(1, 1), MonthDay.of(1, 28)..MonthDay.of(2, 4), holidays(4, 4, 6),
            holidays(5, 1, 5), MonthDay.of(5, 31)..MonthDay.of(6, 2), holidays(10, 1, 8),
        ),
        adjustedWorkdays = setOf(
            MonthDay.of(1, 26), MonthDay.of(2, 8), MonthDay.of(4, 27),
            MonthDay.of(9, 28), MonthDay.of(10, 11),
        ),
    ),
    // 国办发明电〔2025〕7号
    // https://big5.www.gov.cn/gate/big5/www.gov.cn/zhengce/zhengceku/202511/content_7047091.htm
    2026 to MainlandSchedule(
        daysOff = listOf(
            holidays(1, 1, 3), holidays(2, 15, 23), holidays(4, 4, 6), holidays(5, 1, 5),
            holidays(6, 19, 21), holidays(9, 25, 27), holidays(10, 1, 7),
        ),
        adjustedWorkdays = setOf(
            MonthDay.of(1, 4), MonthDay.of(2, 14), MonthDay.of(2, 28),
            MonthDay.of(5, 9), MonthDay.of(9, 20), MonthDay.of(10, 10),
        ),
    ),
    // 国办发明电〔2026〕10号
    // https://big5.www.gov.cn/gate/big5/www.gov.cn/zhengce/content/202611/content_7085101.htm
    2027 to MainlandSchedule(
        daysOff = listOf(
            holidays(1, 1, 3), holidays(2, 5, 13), holidays(4, 3, 5), holidays(5, 1, 5),
            holidays(6, 9), holidays(9, 15), holidays(10, 1, 7),
        ),
        adjustedWorkdays = setOf(
            MonthDay.of(1, 31), MonthDay.of(2, 14), MonthDay.of(5, 8), MonthDay.of(9, 26), MonthDay.of(10, 9),
        ),
    ),
)

internal fun hasMainlandHolidaySchedule(year: Int): Boolean = year in mainlandSchedules

internal fun mainlandDayStatus(date: LocalDate): MainlandDayStatus? {
    val schedule = mainlandSchedules[date.year] ?: return null
    val day = MonthDay.from(date)
    return when {
        day in schedule.adjustedWorkdays -> MainlandDayStatus.Workday
        schedule.daysOff.any { day in it } -> MainlandDayStatus.Holiday
        else -> null
    }
}

internal fun chineseLifeMonth(month: YearMonth): Map<LocalDate, ChineseLifeDay> {
    val calendar = ChineseCalendar(TimeZone.getTimeZone(chineseZone.id), ULocale.SIMPLIFIED_CHINESE)
    val firstDate = month.atDay(1)
    var lunar = calendar.lunarParts(firstDate)
    return buildMap {
        for (day in 1..month.lengthOfMonth()) {
            val date = month.atDay(day)
            val tomorrow = calendar.lunarParts(date.plusDays(1))
            val festival = lunar.festival(tomorrow) ?: when {
                date.monthValue == 4 && date.dayOfMonth == qingmingDayInApril[date.year] -> "清明节"
                else -> solarFestivals[MonthDay.from(date)]
            }
            put(
                date,
                ChineseLifeDay(
                    lunarLabel = if (lunar.day == 1) lunar.monthLabel else lunar.dayLabel,
                    fullLunarLabel = "农历${lunar.monthLabel}${lunar.dayLabel}",
                    festival = festival,
                    status = mainlandDayStatus(date),
                ),
            )
            lunar = tomorrow
        }
    }
}

private data class LunarParts(val month: Int, val day: Int, val leap: Boolean) {
    val monthLabel: String get() = if (leap) "闰${lunarMonths[month - 1]}月" else "${lunarMonths[month - 1]}月"
    val dayLabel: String get() = lunarDays[day - 1]

    fun festival(tomorrow: LunarParts): String? = when {
        leap -> null
        month == 12 && tomorrow.month == 1 && tomorrow.day == 1 && !tomorrow.leap -> "除夕"
        else -> lunarFestivals[month to day]
    }
}

private fun ChineseCalendar.lunarParts(localDate: LocalDate): LunarParts {
    timeInMillis = localDate.atTime(12, 0).atZone(chineseZone).toInstant().toEpochMilli()
    return LunarParts(get(Calendar.MONTH) + 1, get(Calendar.DAY_OF_MONTH), get(Calendar.IS_LEAP_MONTH) == 1)
}

