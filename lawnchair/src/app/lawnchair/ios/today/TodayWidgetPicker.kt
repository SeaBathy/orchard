package app.lawnchair.ios.today

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.android.launcher3.R
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import kotlin.math.roundToInt

/**
 * The Today View's widget gallery: a sheet listing every home screen widget installed (the
 * Orchard widgets first), like the reference design' "Add Widget" sheet. Picking one hands it to [onPick].
 */
@SuppressLint("ViewConstructor")
internal class TodayWidgetPicker(
    context: Context,
    private val onPick: (AppWidgetProviderInfo) -> Unit,
    onDismiss: () -> Unit,
) : LinearLayout(context) {

    class Item(
        val info: AppWidgetProviderInfo,
        val label: String,
        val appLabel: String,
        val subtitle: String,
    )

    private val density = resources.displayMetrics.density
    private val adapter = PickerAdapter()
    private val list = RecyclerView(context)
    private val status = TextView(context)
    private val iconCache = HashMap<Pair<ComponentName, UserHandle>, Drawable>()

    init {
        orientation = VERTICAL
        val radius = SHEET_RADIUS_DP * density
        background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            setColor(TodayStyle.SHEET_COLOR)
        }
        clipToOutline = true
        // Touches on the sheet must not reach the scrim behind it.
        isClickable = true

        val header = FrameLayout(context)
        header.addView(
            TextView(context).apply {
                setText(R.string.ios_today_add_widget)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = TodayStyle.semiBold(context)
            },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        header.addView(
            TextView(context).apply {
                setText(R.string.ios_today_cancel)
                setTextColor(TodayStyle.TINT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = TodayStyle.regular(context)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), 0, dp(16f), 0)
                background = TodayStyle.boundedRipple(TodayStyle.RIPPLE_LIGHT)
                setOnClickListener { onDismiss() }
            },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL,
            ),
        )
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(56f)))
        addView(
            View(context).apply { setBackgroundColor(TodayStyle.MENU_SEPARATOR) },
            LayoutParams(LayoutParams.MATCH_PARENT, maxOf(1, (0.5f * density).roundToInt())),
        )

        val body = FrameLayout(context)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.clipToPadding = false
        list.isVerticalScrollBarEnabled = false
        body.addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        status.apply {
            setTextColor(TodayStyle.SECONDARY_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = TodayStyle.regular(context)
            gravity = Gravity.CENTER
            visibility = GONE
        }
        body.addView(
            status,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun setItems(items: List<Item>) {
        adapter.items = items
        adapter.notifyDataSetChanged()
        if (items.isEmpty()) {
            status.setText(R.string.ios_today_no_widgets)
            status.visibility = VISIBLE
        } else {
            status.visibility = GONE
        }
    }

    /** Keeps the last rows above the navigation bar. */
    fun setBottomInset(bottom: Int) {
        list.setPadding(0, 0, 0, bottom + dp(16f))
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()

    private inner class PickerAdapter : RecyclerView.Adapter<RowHolder>() {
        var items: List<Item> = emptyList()

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder =
            RowHolder(LinearLayout(parent.context))

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            holder.bind(items[position])
        }
    }

    private inner class RowHolder(private val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        private val icon = ImageView(context)
        private val label = TextView(context)
        private val subtitle = TextView(context)
        private var item: Item? = null

        init {
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, dp(ROW_HEIGHT_DP))
            row.setPaddingRelative(dp(16f), 0, dp(16f), 0)
            row.background = TodayStyle.boundedRipple(TodayStyle.RIPPLE_LIGHT)
            row.setOnClickListener { item?.let { onPick(it.info) } }

            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            row.addView(icon, LinearLayout.LayoutParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP)))

            val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            label.apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = TodayStyle.regular(context)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            subtitle.apply {
                setTextColor(TodayStyle.SECONDARY_TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = TodayStyle.regular(context)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            texts.addView(
                label,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            texts.addView(
                subtitle,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            row.addView(
                texts,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14f) },
            )
        }

        fun bind(item: Item) {
            this.item = item
            label.text = item.label
            subtitle.text = item.subtitle
            row.contentDescription = item.label
            val key = item.info.provider to item.info.profile
            val cached = iconCache[key]
            icon.setImageDrawable(cached)
            if (cached != null) return
            val densityDpi = resources.displayMetrics.densityDpi
            UI_HELPER_EXECUTOR.execute {
                // Orchard's own widgets: their picture (a small clock, a battery ring...), not the
                // same Orchard icon on every row.
                val own = item.info.provider.packageName == context.packageName
                val drawable = (if (own) runCatching { item.info.loadPreviewImage(context, densityDpi) }.getOrNull() else null)
                    ?: runCatching { item.info.loadIcon(context, densityDpi) }.getOrNull()
                MAIN_EXECUTOR.execute {
                    if (drawable != null) iconCache[key] = drawable
                    if (this.item === item) icon.setImageDrawable(drawable)
                }
            }
        }
    }

    companion object {
        private const val SHEET_RADIUS_DP = 14f
        private const val ROW_HEIGHT_DP = 64f
        private const val ICON_SIZE_DP = 40f

        /** All home screen widgets of the user's profiles. Runs on a background thread. */
        fun loadItems(context: Context, manager: AppWidgetManager): List<Item> {
            val pm = context.packageManager
            val launcherApps = context.getSystemService(LauncherApps::class.java)
            val profiles = runCatching { context.getSystemService(UserManager::class.java)?.userProfiles }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: listOf(Process.myUserHandle())
            val ownPackage = context.packageName
            val appLabels = HashMap<String, String>()
            val result = ArrayList<Item>()
            for (profile in profiles) {
                val providers = runCatching { manager.getInstalledProvidersForProfile(profile) }.getOrNull() ?: continue
                for (info in providers) {
                    if (info.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN == 0) continue
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER != 0
                    ) {
                        continue
                    }
                    val pkg = info.provider.packageName
                    val appLabel = appLabels.getOrPut(pkg) {
                        runCatching {
                            launcherApps?.getApplicationInfo(pkg, 0, profile)?.loadLabel(pm)?.toString()
                        }.getOrNull() ?: pkg
                    }
                    val label = runCatching { info.loadLabel(pm) }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: info.provider.shortClassName
                    val sizeLabel = context.getString(
                        when (todaySizeOf(context, info)) {
                            TodaySize.SMALL -> R.string.ios_today_size_small
                            TodaySize.MEDIUM -> R.string.ios_today_size_medium
                            TodaySize.LARGE -> R.string.ios_today_size_large
                            TodaySize.BANNER -> R.string.ios_today_size_wide
                        },
                    )
                    result += Item(
                        info = info,
                        label = label,
                        appLabel = appLabel,
                        // "Batteries / Small", not "Batteries / Orchard · Small", for Orchard's own.
                        subtitle = if (pkg == context.packageName) {
                            sizeLabel
                        } else {
                            context.getString(R.string.ios_today_widget_subtitle, appLabel, sizeLabel)
                        },
                    )
                }
            }
            result.sortWith(
                compareBy<Item>(
                    { it.info.provider.packageName != ownPackage },
                    { it.appLabel.lowercase() },
                    { it.label.lowercase() },
                ),
            )
            return result
        }
    }
}
