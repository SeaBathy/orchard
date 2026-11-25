package app.lawnchair.ios.spotlight

import java.util.Locale
import kotlin.math.abs

/**
 * Offline unit conversions for Spotlight's Top Hit: "10 km in miles", "5 ft to cm",
 * "100 f to c", "2 kg in lb", "1 cup to ml", "3 hours in minutes", "1/2 cup to ml",
 * "10 km/h to mph". Without a target unit, metric and US units convert to each other
 * ("10 km" → miles, "100°F" → °C) when the unit isn't a lone letter.
 *
 * Length, mass, volume (US cups, pints, quarts, gallons; imperial gallons), temperature, time,
 * speed, area and data sizes (decimal: 1 GB = 1000 MB). No currencies (they need live rates).
 */
internal object SpotlightConversions {

    // Declared before the unit tables: object properties initialize in order, and the alias
    // table below normalizes with these.
    private val AMOUNT = Regex("^([-+]?(?:\\d[\\d,.]*|\\.\\d+)(?:\\s*/\\s*\\d+(?:[.,]\\d+)?)?)\\s*(.+)$")
    private val WORD_SEPARATOR = Regex("^(.+?)\\s+(?:in|to|into|as|in to)\\s+(.+)$")
    private val SYMBOL_SEPARATOR = Regex("^(.+?)\\s*(?:=|->|→|>)\\s*(.+)$")
    private val LEADING_WORDS = Regex("^(?:convert|conversion)\\s+")
    private val DEGREE_WORD = Regex("^(?:degrees?|deg)\\s+")
    private val WHITESPACE = Regex("\\s+")
    private const val QUOTE_CHARS = "°º'\"′″"

    private enum class Category { LENGTH, MASS, VOLUME, TEMPERATURE, TIME, SPEED, AREA, DATA }

    /**
     * [factor] converts one of this unit to the category's base unit (m, kg, L, s, m/s, m², byte);
     * temperatures convert through kelvin instead. [defaultTarget] is the [id] of the unit shown
     * when the query names no target.
     */
    private class Measure(
        val id: String,
        val category: Category,
        val factor: Double,
        val singular: String,
        val plural: String,
        val defaultTarget: String?,
        val aliases: List<String>,
    ) {
        /** "1 mile", "6.21 miles", "37.78°C". */
        fun format(number: String, value: Double): String {
            val label = if (abs(abs(value) - 1.0) < 1e-9) singular else plural
            return if (label.startsWith("°")) "$number$label" else "$number $label"
        }
    }

    private val MEASURES: List<Measure> = buildList {
        fun measure(
            id: String,
            category: Category,
            factor: Double,
            singular: String,
            plural: String,
            defaultTarget: String?,
            vararg aliases: String,
        ) {
            add(Measure(id, category, factor, singular, plural, defaultTarget, aliases.toList()))
        }

        val length = Category.LENGTH
        measure("mm", length, 0.001, "millimeter", "millimeters", "in", "mm", "millimetre", "millimetres")
        measure("cm", length, 0.01, "centimeter", "centimeters", "in", "cm", "centimetre", "centimetres")
        measure("m", length, 1.0, "meter", "meters", "ft", "m", "metre", "metres")
        measure("km", length, 1000.0, "kilometer", "kilometers", "mi", "km", "kms", "kilometre", "kilometres")
        measure("in", length, 0.0254, "inch", "inches", "cm", "in", "\"", "″")
        measure("ft", length, 0.3048, "foot", "feet", "m", "ft", "'", "′")
        measure("yd", length, 0.9144, "yard", "yards", "m", "yd", "yds")
        measure("mi", length, 1609.344, "mile", "miles", "km", "mi")
        measure("nmi", length, 1852.0, "nautical mile", "nautical miles", "km", "nmi")

        val mass = Category.MASS
        measure("mg", mass, 1e-6, "milligram", "milligrams", null, "mg", "milligramme", "milligrammes")
        measure("g", mass, 0.001, "gram", "grams", "oz", "g", "gramme", "grammes", "gm", "gms")
        measure("kg", mass, 1.0, "kilogram", "kilograms", "lb", "kg", "kgs", "kilo", "kilos", "kilogramme", "kilogrammes")
        measure("t", mass, 1000.0, "metric ton", "metric tons", "ton", "t", "tonne", "tonnes", "metric tonne", "metric tonnes")
        measure("oz", mass, 0.028349523125, "ounce", "ounces", "g", "oz")
        measure("lb", mass, 0.45359237, "pound", "pounds", "kg", "lb", "lbs")
        // No "st" alias: "1st" is an ordinal far more often than a weight.
        measure("st", mass, 6.35029318, "stone", "stone", "kg", "stones")
        measure("ton", mass, 907.18474, "ton", "tons", "t", "short ton", "short tons", "us ton", "us tons")

        val volume = Category.VOLUME
        measure("ml", volume, 0.001, "milliliter", "milliliters", "floz", "ml", "millilitre", "millilitres", "cc")
        measure("cl", volume, 0.01, "centiliter", "centiliters", "floz", "cl", "centilitre", "centilitres")
        measure("dl", volume, 0.1, "deciliter", "deciliters", "cup", "dl", "decilitre", "decilitres")
        measure("l", volume, 1.0, "liter", "liters", "gal", "l", "ltr", "litre", "litres")
        measure("m3", volume, 1000.0, "cubic meter", "cubic meters", null, "m3", "m³", "cubic metre", "cubic metres")
        measure("tsp", volume, 0.00492892159375, "teaspoon", "teaspoons", "ml", "tsp", "tsps")
        measure("tbsp", volume, 0.01478676478125, "tablespoon", "tablespoons", "ml", "tbsp", "tbsps", "tbs", "tbl")
        measure("floz", volume, 0.0295735295625, "fluid ounce", "fluid ounces", "ml", "fl oz", "floz", "fl. oz")
        measure("cup", volume, 0.2365882365, "cup", "cups", "ml", "cup")
        measure("pt", volume, 0.473176473, "pint", "pints", "l", "pt", "pts")
        measure("qt", volume, 0.946352946, "quart", "quarts", "l", "qt", "qts")
        measure("gal", volume, 3.785411784, "gallon", "gallons", "l", "gal", "gals", "us gallon", "us gallons")
        measure("impgal", volume, 4.54609, "imperial gallon", "imperial gallons", "l", "imp gal", "uk gallon", "uk gallons")

        val temperature = Category.TEMPERATURE
        measure("c", temperature, 1.0, "°C", "°C", "f", "c", "celsius", "centigrade", "degc")
        measure("f", temperature, 1.0, "°F", "°F", "c", "f", "fahrenheit", "degf")
        measure("k", temperature, 1.0, "K", "K", "c", "k", "kelvin", "kelvins")

        val time = Category.TIME
        measure("ms", time, 0.001, "millisecond", "milliseconds", null, "ms", "msec", "msecs")
        measure("s", time, 1.0, "second", "seconds", null, "s", "sec", "secs")
        measure("min", time, 60.0, "minute", "minutes", null, "min", "mins")
        measure("h", time, 3600.0, "hour", "hours", null, "h", "hr", "hrs")
        measure("d", time, 86_400.0, "day", "days", null, "d")
        measure("wk", time, 604_800.0, "week", "weeks", null, "wk", "wks")
        measure("mo", time, 2_629_746.0, "month", "months", null, "mo", "mos")
        measure("yr", time, 31_556_952.0, "year", "years", null, "yr", "yrs", "y")

        val speed = Category.SPEED
        measure("mps", speed, 1.0, "m/s", "m/s", "kmh", "m/s", "mps", "meter per second", "meters per second")
        measure(
            "kmh", speed, 1.0 / 3.6, "km/h", "km/h", "mph",
            "km/h", "kmh", "kph", "kmph", "km per hour", "kilometer per hour", "kilometers per hour",
            "kilometre per hour", "kilometres per hour",
        )
        measure("mph", speed, 0.44704, "mph", "mph", "kmh", "mph", "mi/h", "mile per hour", "miles per hour")
        measure("kn", speed, 1852.0 / 3600.0, "knot", "knots", "kmh", "kn", "kt", "kts")
        measure("fps", speed, 0.3048, "ft/s", "ft/s", "mps", "ft/s", "fps", "foot per second", "feet per second")

        val area = Category.AREA
        measure("m2", area, 1.0, "square meter", "square meters", "ft2", "m2", "m²", "sq m", "sqm", "square metre", "square metres")
        measure("km2", area, 1e6, "square kilometer", "square kilometers", "mi2", "km2", "km²", "sq km", "square kilometre", "square kilometres")
        measure("cm2", area, 1e-4, "square centimeter", "square centimeters", "in2", "cm2", "cm²", "sq cm", "square centimetre", "square centimetres")
        measure("in2", area, 0.00064516, "square inch", "square inches", "cm2", "in2", "in²", "sq in")
        measure("ft2", area, 0.09290304, "square foot", "square feet", "m2", "ft2", "ft²", "sq ft", "sqft")
        measure("yd2", area, 0.83612736, "square yard", "square yards", "m2", "yd2", "yd²", "sq yd")
        measure("mi2", area, 2_589_988.110336, "square mile", "square miles", "km2", "mi2", "mi²", "sq mi")
        measure("acre", area, 4046.8564224, "acre", "acres", "ha", "ac")
        measure("ha", area, 10_000.0, "hectare", "hectares", "acre", "ha")

        val data = Category.DATA
        measure("byte", data, 1.0, "byte", "bytes", null, "b")
        measure("kb", data, 1e3, "kilobyte", "kilobytes", null, "kb")
        measure("mb", data, 1e6, "megabyte", "megabytes", null, "mb")
        measure("gb", data, 1e9, "gigabyte", "gigabytes", null, "gb")
        measure("tb", data, 1e12, "terabyte", "terabytes", null, "tb")
    }

    private val BY_ID: Map<String, Measure> = MEASURES.associateBy { it.id }

    /** Every spelling (normalized, see [normalizeUnit]) to its unit; the first unit claiming one wins. */
    private val BY_ALIAS: Map<String, Measure> = HashMap<String, Measure>().apply {
        MEASURES.forEach { measure ->
            (measure.aliases + measure.singular + measure.plural).forEach { alias ->
                val key = normalizeUnit(alias).key
                if (key.isNotEmpty()) putIfAbsent(key, measure)
            }
        }
    }

    private class UnitText(val key: String, val explicit: Boolean)

    fun answer(query: String, locale: Locale = Locale.getDefault()): SpotlightAnswer? {
        val text = query.trim()
            .lowercase(Locale.ROOT)
            .replace(LEADING_WORDS, "")
            .replace('−', '-')
        if (text.length < 2 || text.none { it.isDigit() } || text.none { it.isLetter() || it in QUOTE_CHARS }) return null
        val amountMatch = AMOUNT.find(text) ?: return null
        val amountText = amountMatch.groupValues[1].trim().trimEnd('.', ',')
        val amount = SpotlightCalculator.evaluate(amountText, locale, requireOperation = false) ?: return null
        val rest = amountMatch.groupValues[2].trim()
        val split = WORD_SEPARATOR.find(rest) ?: SYMBOL_SEPARATOR.find(rest)
        val fromText = normalizeUnit(split?.groupValues?.get(1) ?: rest)
        val from = lookup(fromText.key) ?: return null
        val to = if (split != null) {
            lookup(normalizeUnit(split.groupValues[2]).key) ?: return null
        } else {
            // "10 km": only for unambiguous spellings ("100°f", not "100 f").
            if (fromText.key.length < 2 && !fromText.explicit) return null
            val target = from.defaultTarget ?: return null
            BY_ID[target] ?: return null
        }
        if (from === to || from.category != to.category) return null
        val result = convert(amount, from, to) ?: return null
        val resultText = to.format(
            SpotlightCalculator.formatNumber(
                result,
                SpotlightCalculator.conversionFractionDigits(result),
                grouping = true,
                locale = locale,
            ),
            result,
        )
        return SpotlightAnswer(
            kind = SpotlightAnswer.Kind.CONVERSION,
            expression = from.format(SpotlightCalculator.formatNumber(amount, 6, grouping = true, locale = locale), amount),
            result = resultText,
            copyText = resultText,
        )
    }

    private fun lookup(key: String): Measure? {
        if (key.isEmpty()) return null
        BY_ALIAS[key]?.let { return it }
        // Loose plurals: "cms", "mls", "inchs".
        if (key.length > 2 && key.endsWith("s")) BY_ALIAS[key.dropLast(1)]?.let { return it }
        return null
    }

    private fun convert(amount: Double, from: Measure, to: Measure): Double? {
        val result = if (from.category == Category.TEMPERATURE) {
            fromKelvin(toKelvin(amount, from.id), to.id)
        } else {
            amount * from.factor / to.factor
        }
        return result.takeIf { !it.isNaN() && !it.isInfinite() }
    }

    private fun toKelvin(value: Double, id: String): Double = when (id) {
        "c" -> value + 273.15
        "f" -> (value - 32.0) * 5.0 / 9.0 + 273.15
        else -> value
    }

    private fun fromKelvin(kelvin: Double, id: String): Double = when (id) {
        "c" -> kelvin - 273.15
        "f" -> (kelvin - 273.15) * 9.0 / 5.0 + 32.0
        else -> kelvin
    }

    /**
     * Lowercase, without degree signs, a leading "degrees", dots ("fl. oz") and extra spaces.
     * [UnitText.explicit] is set when a degree sign or word made the unit unambiguous.
     */
    private fun normalizeUnit(raw: String): UnitText {
        val lower = raw.trim().lowercase(Locale.ROOT)
        val hasDegree = lower.contains('°') || lower.contains('º')
        var text = lower.replace('°', ' ').replace('º', ' ').trim()
        val hasDegreeWord = DEGREE_WORD.containsMatchIn(text)
        text = text.replace(DEGREE_WORD, "")
            .replace(".", "")
            .replace(WHITESPACE, " ")
            .trim()
        return UnitText(text, explicit = hasDegree || hasDegreeWord)
    }
}
