package com.shiro.reband

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

// ─── 1. STARBUCKS CARD (BUILT-IN STARBUCKS TILE) ───────────────────────────────

object StarbucksCardPreferences {
    private const val PREFS_NAME = "starbucks_card_prefs"
    private const val KEY_CARD_NUMBER = "card_number"
    private const val KEY_LAST_SYNCED = "last_synced_ms"

    fun loadCardNumber(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CARD_NUMBER, "") ?: ""

    fun saveCardNumber(context: Context, number: String) {
        val clean = number.filter { it.isDigit() }.take(16)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CARD_NUMBER, clean)
            .apply()
    }

    fun markSynced(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_SYNCED, System.currentTimeMillis())
            .apply()
    }
}

// ─── 2. LOYALTY CARDS (SEPARATE CUSTOM BAND TILE, UP TO 8 CARDS) ───────────────

data class LoyaltyCardEntry(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val barcodeValue: String,
    val barcodeType: BandTileInstaller.BarcodeType = BandTileInstaller.BarcodeType.Code39
)

object LoyaltyCardsPreferences {
    const val MAX_CARDS = 8
    private const val PREFS_NAME = "loyalty_cards_prefs"
    private const val KEY_CARDS_JSON = "cards_json"

    fun load(context: Context): List<LoyaltyCardEntry> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CARDS_JSON, null) ?: return emptyList()
        return runCatching { decodeJson(raw) }.getOrDefault(emptyList())
    }

    fun save(context: Context, cards: List<LoyaltyCardEntry>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CARDS_JSON, encodeJson(cards.take(MAX_CARDS)))
            .apply()
    }

    internal fun encodeJson(cards: List<LoyaltyCardEntry>): String {
        val arr = JSONArray()
        for (c in cards) {
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("barcodeValue", c.barcodeValue)
                put("barcodeType", c.barcodeType.name)
            })
        }
        return arr.toString()
    }

    internal fun decodeJson(raw: String): List<LoyaltyCardEntry> {
        val arr = JSONArray(raw)
        val out = mutableListOf<LoyaltyCardEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val typeName = o.optString("barcodeType", BandTileInstaller.BarcodeType.Code39.name)
            val type = runCatching { BandTileInstaller.BarcodeType.valueOf(typeName) }
                .getOrDefault(BandTileInstaller.BarcodeType.Code39)
            out.add(
                LoyaltyCardEntry(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    name = o.optString("name", "Card"),
                    barcodeValue = o.optString("barcodeValue", ""),
                    barcodeType = type
                )
            )
        }
        return out
    }
}

// ─── 3. FINANCE / STOCKS TILE (BYO API KEY) ────────────────────────────────────

enum class FinanceProvider(val id: String, val label: String, val keyHint: String) {
    FINNHUB("finnhub", "Finnhub", "Free key at finnhub.io (60 calls/min)"),
    ALPHA_VANTAGE("alphavantage", "Alpha Vantage", "Free key at alphavantage.co"),
    TWELVE_DATA("twelvedata", "Twelve Data", "Free key at twelvedata.com"),
    CUSTOM_URL("custom", "Custom URL", "Use {SYMBOL} and optional {API_KEY} placeholders");

    companion object {
        fun fromId(id: String?): FinanceProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: FINNHUB
    }
}

data class FinanceTileConfig(
    val provider: FinanceProvider = FinanceProvider.FINNHUB,
    val apiKey: String = "",
    val symbolsCsv: String = "AAPL, MSFT, SPY, NVDA",
    val customUrl: String = "",
    val lastSummary: String = ""
) {
    fun parsedSymbols(): List<String> = symbolsCsv
        .split(",", " ", "\n", ";")
        .map { it.trim().uppercase(Locale.US) }
        .filter { it.isNotBlank() }
        .distinct()
        .take(7) // Band Finance tile holds 1 Last-Updated page + up to 7 stock pages
}

data class StockQuote(
    val symbol: String,
    val price: Double,
    val change: Double,
    val changePercent: Double
) {
    val isUp: Boolean get() = change >= 0.0
    val formattedPrice: String get() = String.format(Locale.US, "%.2f", price)
    val formattedChangePercent: String
        get() = String.format(Locale.US, "%+.2f%%", changePercent)
    val formattedChangeValue: String
        get() = String.format(Locale.US, "%+.2f", change)
}

object FinanceTilePreferences {
    private const val PREFS_NAME = "finance_tile_prefs"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_SYMBOLS = "symbols_csv"
    private const val KEY_CUSTOM_URL = "custom_url"
    private const val KEY_LAST_SUMMARY = "last_summary"

    fun load(context: Context): FinanceTileConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return FinanceTileConfig(
            provider = FinanceProvider.fromId(prefs.getString(KEY_PROVIDER, FinanceProvider.FINNHUB.id)),
            apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
            symbolsCsv = prefs.getString(KEY_SYMBOLS, "AAPL, MSFT, SPY, NVDA") ?: "AAPL, MSFT, SPY, NVDA",
            customUrl = prefs.getString(KEY_CUSTOM_URL, "") ?: "",
            lastSummary = prefs.getString(KEY_LAST_SUMMARY, "") ?: ""
        )
    }

    fun save(context: Context, config: FinanceTileConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_PROVIDER, config.provider.id)
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_SYMBOLS, config.symbolsCsv.trim())
            .putString(KEY_CUSTOM_URL, config.customUrl.trim())
            .putString(KEY_LAST_SUMMARY, config.lastSummary)
            .apply()
    }
}

object FinanceQuoteFetcher {
    private const val TAG = "FinanceQuoteFetcher"

    fun buildQuoteUrl(config: FinanceTileConfig, symbol: String): String {
        val symEnc = URLEncoder.encode(symbol, "UTF-8")
        val keyEnc = URLEncoder.encode(config.apiKey.trim(), "UTF-8")
        return when (config.provider) {
            FinanceProvider.FINNHUB ->
                "https://finnhub.io/api/v1/quote?symbol=$symEnc&token=$keyEnc"
            FinanceProvider.ALPHA_VANTAGE ->
                "https://www.alphavantage.co/query?function=GLOBAL_QUOTE&symbol=$symEnc&apikey=$keyEnc"
            FinanceProvider.TWELVE_DATA ->
                "https://api.twelvedata.com/quote?symbol=$symEnc&apikey=$keyEnc"
            FinanceProvider.CUSTOM_URL ->
                config.customUrl.trim()
                    .replace("{SYMBOL}", symEnc, ignoreCase = true)
                    .replace("{API_KEY}", keyEnc, ignoreCase = true)
        }
    }

    fun fetchQuotes(config: FinanceTileConfig): List<StockQuote> {
        val symbols = config.parsedSymbols()
        if (symbols.isEmpty()) throw IllegalArgumentException("Enter at least one ticker symbol.")
        if (config.provider != FinanceProvider.CUSTOM_URL && config.apiKey.isBlank()) {
            throw IllegalArgumentException("Enter your ${config.provider.label} API key first.")
        }
        if (config.provider == FinanceProvider.CUSTOM_URL && config.customUrl.isBlank()) {
            throw IllegalArgumentException("Enter a Custom JSON URL first.")
        }

        val quotes = mutableListOf<StockQuote>()
        for (symbol in symbols) {
            val urlStr = buildQuoteUrl(config, symbol)
            val body = httpGet(urlStr)
            val quote = parseQuoteJson(config.provider, symbol, body)
            if (quote != null) {
                quotes.add(quote)
            } else {
                Log.w(TAG, "No valid quote returned for $symbol from ${config.provider.id}")
            }
        }
        if (quotes.isEmpty()) {
            throw IllegalStateException("No valid quotes returned. Check your API key, rate limit, and ticker symbols.")
        }
        return quotes
    }

    internal fun parseQuoteJson(provider: FinanceProvider, symbol: String, jsonText: String): StockQuote? {
        val root = JSONObject(jsonText)
        return when (provider) {
            FinanceProvider.FINNHUB -> {
                val price = root.optDouble("c", Double.NaN)
                if (price.isNaN() || price <= 0.0) return null
                val change = root.optDouble("d", 0.0).takeIf { !it.isNaN() } ?: 0.0
                val pct = root.optDouble("dp", 0.0).takeIf { !it.isNaN() } ?: 0.0
                StockQuote(symbol, price, change, pct)
            }
            FinanceProvider.ALPHA_VANTAGE -> {
                val gq = root.optJSONObject("Global Quote") ?: return null
                val price = gq.optString("05. price", "").toDoubleOrNull() ?: return null
                if (price <= 0.0) return null
                val change = gq.optString("09. change", "0").toDoubleOrNull() ?: 0.0
                val pct = gq.optString("10. change percent", "0").replace("%", "").trim().toDoubleOrNull() ?: 0.0
                StockQuote(symbol, price, change, pct)
            }
            FinanceProvider.TWELVE_DATA -> {
                val price = root.optString("close", root.optString("price", "")).toDoubleOrNull() ?: return null
                if (price <= 0.0) return null
                val change = root.optString("change", "0").toDoubleOrNull() ?: 0.0
                val pct = root.optString("percent_change", "0").toDoubleOrNull() ?: 0.0
                StockQuote(symbol, price, change, pct)
            }
            FinanceProvider.CUSTOM_URL -> {
                val price = root.optDouble("price", root.optDouble("c", root.optDouble("close", Double.NaN)))
                if (price.isNaN() || price <= 0.0) return null
                val change = root.optDouble("change", root.optDouble("d", 0.0)).takeIf { !it.isNaN() } ?: 0.0
                val pct = root.optDouble("changePercent", root.optDouble("dp", root.optDouble("percent_change", 0.0)))
                    .takeIf { !it.isNaN() } ?: 0.0
                StockQuote(symbol, price, change, pct)
            }
        }
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code from stock provider")
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
