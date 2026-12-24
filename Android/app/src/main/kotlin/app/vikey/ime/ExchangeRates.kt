package app.vikey.ime

import android.content.Context
import androidx.core.content.edit
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** The two rows in Frankfurter's download quote foreign currency per đồng, so conversion divides. */
data class ExchangeRates(val date: LocalDate, val usd: BigDecimal, val eur: BigDecimal) {
    fun current(today: LocalDate) = date in today.minusDays(7)..today

    companion object {
        const val DOWNLOAD = "https://api.frankfurter.dev/v2/rates.csv?base=VND&quotes=USD,EUR"
        private const val IMPORTED = "ImportedRates"
        private var bundled: ExchangeRates? = null
        private val decimal = Regex("0\\.[0-9]{1,15}")

        fun parse(csv: String): ExchangeRates? {
            val lines = csv.trim().lines()
            if (lines.size != 3 || lines.first() != "date,base,quote,rate") return null
            val rows = lines.drop(1).map { it.split(',') }
            if (rows.any { it.size != 4 || it[1] != "VND" || it[0] != rows.first()[0] }) return null
            val date = try { LocalDate.parse(rows.first()[0]) } catch (_: DateTimeParseException) { return null }
            fun rate(code: String): BigDecimal? {
                val value = rows.singleOrNull { it[2] == code }?.last() ?: return null
                if (!decimal.matches(value)) return null
                return value.toBigDecimal().takeIf { it.signum() > 0 }
            }
            return ExchangeRates(date, rate("USD") ?: return null, rate("EUR") ?: return null)
        }

        @Synchronized fun latest(ctx: Context): ExchangeRates? {
            // Only the imported file can change between keyboard openings.
            if (bundled == null) bundled = ctx.assets.open("rates.csv").bufferedReader().use { parse(it.readText()) }
            val imported = Settings.prefs(ctx).getString(IMPORTED, null)?.let(::parse)
            val today = LocalDate.now()
            return listOfNotNull(imported, bundled).filter { it.date <= today }.maxByOrNull { it.date }
        }

        fun import(ctx: Context, csv: String): Boolean {
            val rates = parse(csv) ?: return false
            if (!rates.current(LocalDate.now()) || latest(ctx)?.date?.isAfter(rates.date) == true) return false
            Settings.prefs(ctx).edit { putString(IMPORTED, csv.trim()) }
            return true
        }
    }
}
