package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BandCardsAndFinanceTest {

    @Test
    fun testConvertPdf417LayoutBlobToCode39PatchesElementType() {
        // Simulated fragment containing elementType=3202 (0x0C82 LE) followed by elementId=11 (0x000B LE)
        val fakeBlob = byteArrayOf(0x01, 0x02, 0x82.toByte(), 0x0C, 0x0B, 0x00, 0xFF.toByte())
        val converted = BandTileInstaller.convertPdf417LayoutBlobToCode39(fakeBlob)
        assertEquals(0x81.toByte(), converted[2])
        assertEquals(0x0C.toByte(), converted[3])
        assertEquals(0x0B.toByte(), converted[4])
    }

    @Test
    fun testLoyaltyCardAndFinancePagePacketsBuildCleanly() {
        val loyaltyPkt = BandTileInstaller.buildLoyaltyCardPagePacket(
            cardName = "Local Gym",
            barcodeValue = "GYM-12345",
            barcodeType = BandTileInstaller.BarcodeType.Code39,
            pageId = UUID.randomUUID()
        )
        assertTrue(loyaltyPkt.size > 40)

        val stockPkt = BandTileInstaller.buildFinanceStockPagePacket(
            symbol = "AAPL",
            priceText = "225.40",
            changePercentText = "+1.25%",
            changeValueText = "+2.78",
            isUp = true,
            pageId = UUID.randomUUID()
        )
        assertTrue(stockPkt.size > 40)
    }

    @Test
    fun testFinanceConfigParsesSymbolsAndUrls() {
        val cfg = FinanceTileConfig(
            provider = FinanceProvider.FINNHUB,
            apiKey = "demo_key",
            symbolsCsv = "aapl, msft, spy, aapl, nvda, tsla, amzn, goog, meta"
        )
        val symbols = cfg.parsedSymbols()
        assertEquals(7, symbols.size) // capped at 7 pages
        assertEquals(listOf("AAPL", "MSFT", "SPY", "NVDA", "TSLA", "AMZN", "GOOG"), symbols)
        assertEquals(
            "https://finnhub.io/api/v1/quote?symbol=AAPL&token=demo_key",
            FinanceQuoteFetcher.buildQuoteUrl(cfg, "AAPL")
        )

        val customCfg = FinanceTileConfig(
            provider = FinanceProvider.CUSTOM_URL,
            apiKey = "secret",
            customUrl = "https://stocks.local/api/{SYMBOL}?key={API_KEY}"
        )
        assertEquals(
            "https://stocks.local/api/MSFT?key=secret",
            FinanceQuoteFetcher.buildQuoteUrl(customCfg, "MSFT")
        )
    }

    @Test
    fun testStockQuoteFormatting() {
        val up = StockQuote("AAPL", 225.4, 2.78, 1.25)
        assertTrue(up.isUp)
        assertEquals("225.40", up.formattedPrice)
        assertEquals("+1.25%", up.formattedChangePercent)
        assertEquals("+2.78", up.formattedChangeValue)

        val down = StockQuote("TSLA", 180.0, -3.5, -1.91)
        assertFalse(down.isUp)
        assertEquals("-1.91%", down.formattedChangePercent)
        assertEquals("-3.50", down.formattedChangeValue)
    }
}
