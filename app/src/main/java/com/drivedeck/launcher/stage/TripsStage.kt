package com.drivedeck.launcher.stage

import com.drivedeck.launcher.ui.ThemeInflater
import com.drivedeck.launcher.ui.Palette
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R
import com.drivedeck.launcher.drive.DayStat
import com.drivedeck.launcher.drive.TripBook
import com.drivedeck.launcher.drive.TripStore
import com.drivedeck.launcher.drive.TripSummary
import com.drivedeck.launcher.ui.BarChartView
import com.drivedeck.launcher.ui.Fonts
import com.drivedeck.launcher.ui.SegmentedView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Trip statistics.
 *
 *  Month    → year chips, month chips (only months with data), day chips
 *             ("Whole month" + only days with data). Chart: km per day.
 *  Year     → year chips. Chart: km per month (tap a month to open it).
 *  All time → chart: km per year (tap a year to open it).
 *
 * The selection is remembered while the app runs. Data refreshes live while
 * driving; chips are only rebuilt when the set of dates changes.
 */
class TripsStage(
    parentScope: CoroutineScope,
    private val useMph: Boolean,
    private var accent: Int,
    private val onBack: () -> Unit = {},
) : Stage(StageId.TRIPS) {

    private val stageJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + stageJob)

    private var root: View? = null
    private var modeView: SegmentedView? = null
    private var chart: BarChartView? = null
    private var lastChipKey: String? = null

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_trips, parent, false)
        root = v
        val ctx = v.context
        v.findViewById<View>(R.id.trips_back).setOnClickListener { onBack() }
        modeView = v.findViewById<SegmentedView>(R.id.trips_mode).apply {
            setOptions(
                arrayOf(
                    ctx.getString(R.string.trips_mode_month),
                    ctx.getString(R.string.trips_mode_year),
                    ctx.getString(R.string.trips_mode_all),
                ),
            )
            select(mode, animate = false)
            onSelected = { i ->
                mode = i
                render()
            }
        }
        chart = v.findViewById<BarChartView>(R.id.trips_chart).apply {
            accent = this@TripsStage.accent
            onBarTap = ::onBarTap
        }
        statLabel(v, R.id.stat_distance, R.string.trips_distance)
        statLabel(v, R.id.stat_avg, R.string.trips_avg_speed)
        statLabel(v, R.id.stat_time, R.string.trips_drive_time)
        render()
        return v
    }

    override fun onVisible() {
        // Live while driving: the service bumps the revision on every counted fix.
        scope.launch { TripStore.revision.collect { render() } }
    }

    override fun onHidden() {
        stageJob.children.forEach { it.cancel() }
    }

    override fun onDestroyView() {
        stageJob.cancel()
        root = null
        modeView = null
        chart = null
        lastChipKey = null
    }

    fun onAccent(color: Int) {
        accent = color
        chart?.accent = color
    }

    // ------------------------------------------------------------------ render

    private fun render() {
        val v = root ?: return
        val book = TripStore.snapshot()
        val empty = book.isEmpty
        v.findViewById<View>(R.id.trips_empty).visibility = if (empty) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.trips_content).visibility = if (empty) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.trips_filters).visibility = if (empty) View.GONE else View.VISIBLE
        if (empty) return

        // Keep the selection on dates that exist (first run: the latest day driven).
        val years = book.years()
        if (selYear !in years) {
            val latest = book.latestDay!!
            selYear = latest / 10_000
            selMonth = latest / 100 % 100
            selDay = 0
        }
        val months = book.months(selYear)
        if (selMonth !in months) {
            selMonth = months.last()
            selDay = 0
        }
        val days = book.days(selYear, selMonth)
        if (selDay != 0 && selDay !in days) selDay = 0

        renderChips(v, years, months, days)
        when (mode) {
            MODE_MONTH -> if (selDay > 0) renderDay(v, book) else renderMonth(v, book)
            MODE_YEAR -> renderYear(v, book)
            else -> renderAll(v, book)
        }
    }

    private fun renderChips(v: View, years: List<Int>, months: List<Int>, days: List<Int>) {
        val key = "$mode|$selYear|$selMonth|$selDay|$years|$months|$days"
        if (key == lastChipKey) return
        lastChipKey = key
        val ctx = v.context
        val yearRow = v.findViewById<HorizontalScrollView>(R.id.trips_years)
        val monthRow = v.findViewById<HorizontalScrollView>(R.id.trips_months)
        val dayRow = v.findViewById<HorizontalScrollView>(R.id.trips_days)
        yearRow.visibility = if (mode == MODE_ALL) View.GONE else View.VISIBLE
        monthRow.visibility = if (mode == MODE_MONTH) View.VISIBLE else View.GONE
        dayRow.visibility = if (mode == MODE_MONTH) View.VISIBLE else View.GONE

        fillChips(yearRow, years.map { it.toString() to it }, selYear) { y ->
            selYear = y
            selDay = 0
            render()
        }
        val shortMonths = DateFormatSymbols.getInstance().shortMonths
        fillChips(monthRow, months.map { shortMonths[it - 1] to it }, selMonth) { m ->
            selMonth = m
            selDay = 0
            render()
        }
        val dayFmt = SimpleDateFormat("EEE d", Locale.getDefault())
        val dayChips = listOf(ctx.getString(R.string.trips_whole_month) to 0) +
            days.map { dayFmt.format(date(selYear, selMonth, it).time) to it }
        fillChips(dayRow, dayChips, selDay) { d ->
            selDay = d
            render()
        }
    }

    private fun renderDay(v: View, book: TripBook) {
        val ctx = v.context
        val stat = book.day(key(selYear, selMonth, selDay)) ?: DayStat(key(selYear, selMonth, selDay))
        val cal = date(selYear, selMonth, selDay)
        setPeriod(
            v,
            SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(cal.time),
            if (stat.day == TripStore.dayKey(System.currentTimeMillis())) ctx.getString(R.string.trips_today_live) else "",
        )
        val sum = TripSummary.of(listOf(stat))
        setCards(v, sum)
        setStat(v, R.id.stat_extra, speedValue(stat.maxKmh), speedUnit(ctx), R.string.trips_top_speed)
        dailyChart(v, book, selected = selDay - 1)
    }

    private fun renderMonth(v: View, book: TripBook) {
        val ctx = v.context
        val sum = TripSummary.of(book.inMonth(selYear, selMonth))
        val name = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(date(selYear, selMonth, 1).time)
        setPeriod(v, name, daysLine(ctx, sum))
        setCards(v, sum)
        setStat(v, R.id.stat_extra, sum.days.toString(), "", R.string.trips_days_driven)
        dailyChart(v, book, selected = -1)
    }

    private fun renderYear(v: View, book: TripBook) {
        val ctx = v.context
        val sum = TripSummary.of(book.inYear(selYear))
        setPeriod(v, selYear.toString(), daysLine(ctx, sum))
        setCards(v, sum)
        setStat(v, R.id.stat_extra, sum.days.toString(), "", R.string.trips_days_driven)
        val values = book.monthlyMeters(selYear).map { dist(it) }.toFloatArray()
        val names = DateFormatSymbols.getInstance().shortMonths
        setChart(v, R.string.trips_chart_monthly, values, Array(12) { names[it] }, -1)
    }

    private fun renderAll(v: View, book: TripBook) {
        val ctx = v.context
        val sum = TripSummary.of(book.all)
        val first = book.all.first()
        val since = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
            .format(date(first.year, first.month, first.dayOfMonth).time)
        setPeriod(
            v, ctx.getString(R.string.trips_all_time),
            ctx.getString(R.string.trips_since, since) + " · " +
                ctx.resources.getQuantityString(R.plurals.trips_days, sum.days, sum.days),
        )
        setCards(v, sum)
        setStat(v, R.id.stat_extra, sum.days.toString(), "", R.string.trips_days_driven)
        val perYear = book.yearlyMeters()
        setChart(
            v, R.string.trips_chart_yearly,
            perYear.map { dist(it.second) }.toFloatArray(),
            Array(perYear.size) { perYear[it].first.toString() },
            -1,
        )
    }

    private fun dailyChart(v: View, book: TripBook, selected: Int) {
        val n = date(selYear, selMonth, 1).getActualMaximum(Calendar.DAY_OF_MONTH)
        val values = book.dailyMeters(selYear, selMonth, n).map { dist(it) }.toFloatArray()
        // Label day 1, every 5th day and the selected day: readable at 28–31 bars.
        val labels = Array<String?>(n) { i ->
            val d = i + 1
            if (d == 1 || d % 5 == 0 || i == selected) d.toString() else null
        }
        setChart(v, R.string.trips_chart_daily, values, labels, selected)
    }

    private fun onBarTap(i: Int) {
        when {
            mode == MODE_MONTH -> selDay = i + 1
            mode == MODE_YEAR -> {
                mode = MODE_MONTH
                selMonth = i + 1
                selDay = 0
                modeView?.select(mode, animate = true)
            }
            else -> {
                val years = TripStore.snapshot().years().sorted()
                selYear = years.getOrNull(i) ?: return
                mode = MODE_YEAR
                modeView?.select(mode, animate = true)
            }
        }
        render()
    }

    // ------------------------------------------------------------------ views

    private fun fillChips(row: HorizontalScrollView, items: List<Pair<String, Int>>, selected: Int, onPick: (Int) -> Unit) {
        val box = row.findViewById<LinearLayout>(R.id.chip_container)
        box.removeAllViews()
        val ctx = row.context
        val d = ctx.resources.displayMetrics.density
        var selectedChip: View? = null
        for ((label, value) in items) {
            val chip = TextView(ctx).apply {
                text = label
                gravity = Gravity.CENTER
                minWidth = (56 * d).toInt()
                setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Fonts.semiBold(ctx)
                isSelected = value == selected
                setTextColor(Palette.color(if (isSelected) R.color.text_primary else R.color.text_secondary))
                ThemeInflater.setBackground(this, R.drawable.bg_chip)
                isSoundEffectsEnabled = false
                setOnClickListener { if (!isSelected) onPick(value) }
            }
            box.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (40 * d).toInt()).apply {
                marginEnd = (8 * d).toInt()
            })
            if (chip.isSelected) selectedChip = chip
        }
        // Bring the selected chip into view (e.g. the latest day of a long month).
        selectedChip?.let { c -> row.post { row.smoothScrollTo((c.left - (24 * d).toInt()).coerceAtLeast(0), 0) } }
    }

    private fun setPeriod(v: View, title: String, sub: String) {
        v.findViewById<TextView>(R.id.trips_period).text = title
        v.findViewById<TextView>(R.id.trips_period_sub).apply {
            text = sub
            visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun setCards(v: View, sum: TripSummary) {
        val ctx = v.context
        setStat(v, R.id.stat_distance, distValue(sum.meters), distUnit(ctx), R.string.trips_distance)
        setStat(v, R.id.stat_avg, speedValue(sum.avgKmh), speedUnit(ctx), R.string.trips_avg_speed)
        val (value, unit) = duration(sum.movingMs)
        setStat(v, R.id.stat_time, value, unit, R.string.trips_drive_time)
    }

    private fun setStat(v: View, id: Int, value: String, unit: String, label: Int) {
        val card = v.findViewById<View>(id)
        card.findViewById<TextView>(R.id.stat_value).text = value
        card.findViewById<TextView>(R.id.stat_unit).text = unit
        card.findViewById<TextView>(R.id.stat_label).setText(label)
    }

    private fun statLabel(v: View, id: Int, label: Int) =
        v.findViewById<View>(id).findViewById<TextView>(R.id.stat_label).setText(label)

    private fun setChart(v: View, label: Int, values: FloatArray, labels: Array<String?>, selected: Int) {
        v.findViewById<TextView>(R.id.trips_chart_label).setText(label)
        val unit = distUnit(v.context)
        chart?.setData(values, labels, selected) { "${fmtDist(it)} $unit" }
    }

    // ------------------------------------------------------------------ format

    private fun daysLine(ctx: android.content.Context, sum: TripSummary): String {
        val days = ctx.resources.getQuantityString(R.plurals.trips_days, sum.days, sum.days)
        if (sum.days == 0) return days
        val perDay = "${fmtDist(dist(sum.meters) / sum.days)} ${distUnit(ctx)}"
        return days + " · " + ctx.getString(R.string.trips_avg_per_day, perDay)
    }

    /** Meters → km or miles. */
    private fun dist(meters: Double): Float = (meters / 1000.0 * if (useMph) KM_TO_MI else 1.0).toFloat()

    private fun distValue(meters: Double) = fmtDist(dist(meters))

    private fun fmtDist(x: Float): String =
        if (x < 100f) String.format(Locale.getDefault(), "%.1f", x) else String.format(Locale.getDefault(), "%,.0f", x)

    private fun distUnit(ctx: android.content.Context) = if (useMph) "mi" else "km"

    private fun speedValue(kmh: Float) = Math.round(kmh * if (useMph) KM_TO_MI.toFloat() else 1f).toString()

    private fun speedUnit(ctx: android.content.Context) = if (useMph) "mph" else "km/h"

    /** "2 h 05" / "45 min" — value and unit for a card. */
    private fun duration(ms: Long): Pair<String, String> {
        val totalMin = ms / 60_000
        return if (totalMin < 60) totalMin.toString() to "min"
        else "${totalMin / 60}:${(totalMin % 60).toString().padStart(2, '0')}" to "h"
    }

    private fun date(y: Int, m: Int, d: Int): Calendar =
        Calendar.getInstance().apply { clear(); set(y, m - 1, d) }

    private fun key(y: Int, m: Int, d: Int) = y * 10_000 + m * 100 + d

    private companion object {
        const val MODE_MONTH = 0
        const val MODE_YEAR = 1
        const val MODE_ALL = 2
        const val KM_TO_MI = 0.621371

        // Remembered while the app runs.
        var mode = MODE_MONTH
        var selYear = 0
        var selMonth = 0
        var selDay = 0
    }
}
