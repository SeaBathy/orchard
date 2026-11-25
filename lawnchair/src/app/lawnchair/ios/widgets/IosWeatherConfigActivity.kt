package app.lawnchair.ios.widgets

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.isIosDark
import app.lawnchair.ios.weather.CitySearchResult
import app.lawnchair.ios.weather.OpenMeteo
import app.lawnchair.ios.weather.TemperatureUnit
import app.lawnchair.ios.weather.WeatherLocator
import app.lawnchair.ios.weather.WeatherPlace
import app.lawnchair.ios.weather.WeatherStore
import app.lawnchair.ios.weather.WeatherWidgetSettings
import app.lawnchair.ui.theme.LawnchairTheme
import com.android.launcher3.R
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Location screen of the Weather widgets: an Orchard card over the dimmed home screen with
 * "Use Current Location" (ACCESS_COARSE_LOCATION only, requested here and nowhere else), a city
 * search (Open-Meteo geocoding) and the °C / °F choice.
 *
 * It's the widgets' configure activity (optional, so hosts add the widget without it) and is also
 * opened by tapping a widget without a location or forecast. Choosing a location saves the
 * widget's settings, makes them the default for widgets added later, refreshes the widgets and
 * returns RESULT_OK; backing out returns RESULT_CANCELED.
 */
class IosWeatherConfigActivity : ComponentActivity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private val store by lazy { WeatherStore(this) }

    private val unit = mutableStateOf(TemperatureUnit.CELSIUS)
    private val locating = mutableStateOf(false)
    private val problem = mutableStateOf<LocationProblem?>(null)
    private var permissionRequestedAt = 0L

    private val requestPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            locateAndSelect()
        } else {
            // A denial that comes back instantly means no prompt was shown ("Don't ask again").
            val deniedWithoutPrompt = permissionRequestedAt != 0L &&
                SystemClock.elapsedRealtime() - permissionRequestedAt < AUTO_DENIAL_THRESHOLD_MS &&
                !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
            problem.value = if (deniedWithoutPrompt) LocationProblem.PERMISSION_BLOCKED else LocationProblem.PERMISSION_DENIED
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Until a location is chosen, leaving cancels (a host that requires the configuration
        // then removes the widget again).
        setResult(RESULT_CANCELED, resultData())
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val saved = store.settings(appWidgetId)
        unit.value = savedInstanceState?.getString(STATE_UNIT)?.let { TemperatureUnit.fromCode(it) }
            ?: saved?.unit
            ?: TemperatureUnit.localeDefault()

        enableEdgeToEdge()
        setContent {
            LawnchairTheme {
                WeatherConfigScreen(
                    selected = saved?.place,
                    unit = unit.value,
                    locating = locating.value,
                    problem = problem.value,
                    onUnitChange = { unit.value = it },
                    onUseCurrentLocation = ::useCurrentLocation,
                    onCitySelected = { city -> select(WeatherPlace.city(city.name, city.latitude, city.longitude)) },
                    onProblemAction = ::resolveProblem,
                    onDone = { saved?.let { select(it.place) } },
                    onCancel = ::finish,
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_UNIT, unit.value.code)
    }

    private fun useCurrentLocation() {
        problem.value = null
        if (WeatherLocator.hasPermission(this)) {
            locateAndSelect()
        } else {
            permissionRequestedAt = SystemClock.elapsedRealtime()
            requestPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    private fun locateAndSelect() {
        if (locating.value) return
        if (!WeatherLocator.isLocationEnabled(this)) {
            problem.value = LocationProblem.LOCATION_OFF
            return
        }
        locating.value = true
        lifecycleScope.launch {
            val location = WeatherLocator.locate(this@IosWeatherConfigActivity)
            locating.value = false
            if (location == null) {
                problem.value = LocationProblem.UNAVAILABLE
            } else {
                select(WeatherPlace.currentLocation(location.latitude, location.longitude))
            }
        }
    }

    private fun resolveProblem(problem: LocationProblem) {
        val intent = when (problem) {
            LocationProblem.PERMISSION_BLOCKED ->
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            LocationProblem.LOCATION_OFF -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            else -> return
        }
        try {
            startActivity(intent)
            this.problem.value = null
        } catch (e: ActivityNotFoundException) {
            // Nowhere to send the user; the message stays.
        }
    }

    private fun select(place: WeatherPlace) {
        if (isFinishing) return
        store.saveSettings(appWidgetId, WeatherWidgetSettings(place, unit.value), remember = true)
        IosWeatherWidgetProvider.requestUpdate(this)
        setResult(RESULT_OK, resultData())
        finish()
    }

    private fun resultData() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    internal enum class LocationProblem(@StringRes val message: Int, val hasSettingsAction: Boolean) {
        PERMISSION_DENIED(R.string.ios_weather_config_permission_denied, false),
        PERMISSION_BLOCKED(R.string.ios_weather_config_permission_blocked, true),
        LOCATION_OFF(R.string.ios_weather_config_location_off, true),
        UNAVAILABLE(R.string.ios_weather_config_location_unavailable, false),
    }

    companion object {
        private const val STATE_UNIT = "unit"
        private const val AUTO_DENIAL_THRESHOLD_MS = 400L
        private const val REQUEST_CONFIGURE = 0x105CEA71
        private const val URI_SCHEME = "orchard-weather"
        private const val URI_AUTHORITY = "widget"

        /** Opens the location screen of a widget (its tap action while it has no forecast). */
        internal fun pendingIntent(context: Context, appWidgetId: Int): PendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_CONFIGURE,
            Intent(context, IosWeatherConfigActivity::class.java)
                // One PendingIntent per widget: extras alone don't make intents distinct.
                .setData(Uri.Builder().scheme(URI_SCHEME).authority(URI_AUTHORITY).appendPath(appWidgetId.toString()).build())
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

private const val MIN_QUERY_LENGTH = 2
private const val SEARCH_DEBOUNCE_MS = 350L

/** reference system colours of a grouped sheet (light / dark). */
private class ConfigColors(dark: Boolean) {
    val scrim = Color.Black.copy(alpha = 0.4f)
    val sheet = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val row = if (dark) Color(0xFF2C2C2E) else Color(0xFFFFFFFF)
    val label = if (dark) Color(0xFFFFFFFF) else Color(0xFF000000)
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val separator = if (dark) Color(0xFF38383A) else Color(0xFFC6C6C8)
    val fill = if (dark) Color(0x3D767680) else Color(0x1F767680)
    val accent = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val segment = if (dark) Color(0xFF636366) else Color(0xFFFFFFFF)
    val disabled = if (dark) Color(0x4DEBEBF5) else Color(0x4D3C3C43)
}

@Composable
private fun WeatherConfigScreen(
    selected: WeatherPlace?,
    unit: TemperatureUnit,
    locating: Boolean,
    problem: IosWeatherConfigActivity.LocationProblem?,
    onUnitChange: (TemperatureUnit) -> Unit,
    onUseCurrentLocation: () -> Unit,
    onCitySelected: (CitySearchResult) -> Unit,
    onProblemAction: (IosWeatherConfigActivity.LocationProblem) -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit,
) {
    val dark = isIosDark
    val colors = remember(dark) { ConfigColors(dark) }

    var query by rememberSaveable { mutableStateOf("") }
    // null until something was searched for.
    var results by remember { mutableStateOf<List<CitySearchResult>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var searchFailed by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        val text = query.trim()
        if (text.length < MIN_QUERY_LENGTH) {
            results = null
            searching = false
            searchFailed = false
            return@LaunchedEffect
        }
        delay(SEARCH_DEBOUNCE_MS)
        searching = true
        val language = Locale.getDefault().language
        val found = withContext(Dispatchers.IO) {
            try {
                OpenMeteo.searchCities(text, language)
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null
            }
        }
        searching = false
        searchFailed = found == null
        if (found != null) results = found
    }

    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(durationMillis = 220)) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = appear.value }
            .background(colors.scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel,
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(16.dp),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    val scale = 0.94f + 0.06f * appear.value
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(22.dp))
                .background(colors.sheet)
                // Taps on the card must not reach the scrim behind it (which cancels).
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            ConfigHeader(colors = colors, doneEnabled = selected != null, onCancel = onCancel, onDone = onDone)
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 20.dp),
            ) {
                SectionHeader(stringResource(R.string.ios_weather_config_location_header), colors)
                Group(colors) {
                    ConfigRow(onClick = if (locating) null else onUseCurrentLocation) {
                        Icon(
                            painter = painterResource(R.drawable.ios_weather_ic_location),
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.ios_weather_config_use_current_location),
                            style = IosTextStyles.Body,
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (locating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = colors.secondary,
                                strokeWidth = 2.dp,
                            )
                        } else if (selected?.isCurrentLocation == true) {
                            CheckMark(colors)
                        }
                    }
                    if (selected != null && !selected.isCurrentLocation) {
                        Separator(colors, inset = 45.dp)
                        ConfigRow(onClick = onDone) {
                            Spacer(modifier = Modifier.width(29.dp))
                            Text(
                                text = selected.name,
                                style = IosTextStyles.Body,
                                color = colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            CheckMark(colors)
                        }
                    }
                }
                if (problem != null) {
                    Footnote(stringResource(problem.message), colors)
                    if (problem.hasSettingsAction) {
                        Text(
                            text = stringResource(R.string.ios_weather_config_open_settings),
                            style = IosTextStyles.Footnote.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.accent,
                            modifier = Modifier
                                .padding(start = 24.dp, top = 2.dp)
                                .clickable(role = Role.Button) { onProblemAction(problem) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                } else {
                    Footnote(stringResource(R.string.ios_weather_config_privacy), colors)
                }

                Spacer(modifier = Modifier.height(18.dp))
                SearchField(query = query, onQueryChange = { query = it }, colors = colors)
                val cities = results
                when {
                    !cities.isNullOrEmpty() -> {
                        Spacer(modifier = Modifier.height(10.dp))
                        Group(colors) {
                            cities.forEachIndexed { index, city ->
                                if (index > 0) Separator(colors, inset = 16.dp)
                                CityRow(city, colors) { onCitySelected(city) }
                            }
                        }
                    }
                    searching -> Footnote(stringResource(R.string.ios_weather_config_searching), colors)
                    searchFailed -> Footnote(stringResource(R.string.ios_weather_config_search_failed), colors)
                    cities != null -> Footnote(stringResource(R.string.ios_weather_config_no_results), colors)
                }

                SectionHeader(stringResource(R.string.ios_weather_config_units_header), colors)
                UnitPicker(unit = unit, onUnitChange = onUnitChange, colors = colors)

                Spacer(modifier = Modifier.height(22.dp))
                Text(
                    text = stringResource(R.string.ios_weather_config_attribution),
                    style = IosTextStyles.Footnote,
                    color = colors.secondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp),
                )
            }
        }
    }
}

/** "Cancel", the title and "Done", like the top of a reference sheet. */
@Composable
private fun ConfigHeader(colors: ConfigColors, doneEnabled: Boolean, onCancel: () -> Unit, onDone: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(horizontal = 8.dp),
    ) {
        HeaderButton(
            text = stringResource(R.string.ios_weather_config_cancel),
            color = colors.accent,
            fontWeight = FontWeight.Normal,
            enabled = true,
            onClick = onCancel,
            modifier = Modifier.align(Alignment.CenterStart),
        )
        Text(
            text = stringResource(R.string.ios_weather_config_title),
            style = IosTextStyles.NavTitle,
            color = colors.label,
            maxLines = 1,
            modifier = Modifier.align(Alignment.Center),
        )
        HeaderButton(
            text = stringResource(R.string.ios_weather_config_done),
            color = if (doneEnabled) colors.accent else colors.disabled,
            fontWeight = FontWeight.SemiBold,
            enabled = doneEnabled,
            onClick = onDone,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun HeaderButton(
    text: String,
    color: Color,
    fontWeight: FontWeight,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Text(
        text = text,
        style = IosTextStyles.Body.copy(fontWeight = fontWeight),
        color = color,
        maxLines = 1,
        modifier = modifier
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .alpha(if (pressed) 0.35f else 1f)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    )
}

@Composable
private fun SectionHeader(text: String, colors: ConfigColors) {
    Text(
        text = text.uppercase(Locale.getDefault()),
        style = IosTextStyles.Footnote,
        color = colors.secondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 18.dp, bottom = 7.dp),
    )
}

@Composable
private fun Footnote(text: String, colors: ConfigColors) {
    Text(
        text = text,
        style = IosTextStyles.Footnote,
        color = colors.secondary,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 7.dp),
    )
}

/** A rounded white (dark: grey) group of rows. */
@Composable
private fun Group(colors: ConfigColors, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.row),
        content = content,
    )
}

@Composable
private fun ConfigRow(onClick: (() -> Unit)?, content: @Composable RowScope.() -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        content = content,
    )
}

@Composable
private fun CityRow(city: CitySearchResult, colors: ConfigColors, onClick: () -> Unit) {
    ConfigRow(onClick = onClick) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = city.name,
                style = IosTextStyles.Body,
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (city.detail.isNotEmpty()) {
                Text(
                    text = city.detail,
                    style = IosTextStyles.Subtitle,
                    color = colors.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Separator(colors: ConfigColors, inset: Dp) {
    Box(
        modifier = Modifier
            .padding(start = inset)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(colors.separator),
    )
}

@Composable
private fun CheckMark(colors: ConfigColors) {
    Icon(
        imageVector = Icons.Rounded.Check,
        contentDescription = null,
        tint = colors.accent,
        modifier = Modifier.size(20.dp),
    )
}

/** Orchard search field: grey rounded box, magnifier, clear button while there's text. */
@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, colors: ConfigColors) {
    val keyboardController = LocalSoftwareKeyboardController.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.fill)
            .padding(start = 8.dp, end = 4.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.secondary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.ios_weather_config_search_hint),
                    style = IosTextStyles.Body,
                    color = colors.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = IosTextStyles.Body.copy(color = colors.label),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Cancel,
                contentDescription = stringResource(R.string.ios_weather_config_search_clear),
                tint = colors.secondary,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable { onQueryChange("") }
                    .padding(6.dp),
            )
        }
    }
}

/** °C / °F as a reference segmented control. */
@Composable
private fun UnitPicker(unit: TemperatureUnit, onUnitChange: (TemperatureUnit) -> Unit, colors: ConfigColors) {
    Row(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(colors.fill)
            .padding(2.dp),
    ) {
        for (option in TemperatureUnit.entries) {
            val isSelected = option == unit
            val label = stringResource(
                if (option == TemperatureUnit.CELSIUS) R.string.ios_weather_config_celsius else R.string.ios_weather_config_fahrenheit,
            )
            val segmentShape = RoundedCornerShape(7.dp)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (isSelected) {
                            Modifier
                                .shadow(elevation = 1.dp, shape = segmentShape)
                                .background(colors.segment, segmentShape)
                        } else {
                            Modifier
                        },
                    )
                    .selectable(
                        selected = isSelected,
                        interactionSource = remember(option) { MutableInteractionSource() },
                        indication = null,
                        role = Role.RadioButton,
                        onClick = { onUnitChange(option) },
                    ),
            ) {
                Text(text = label, style = IosTextStyles.Segment, color = colors.label)
            }
        }
    }
}
