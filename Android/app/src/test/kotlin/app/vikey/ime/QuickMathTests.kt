package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class QuickMathTests {
    private val csv = "date,base,quote,rate\r\n2026-12-24,VND,EUR,0.000035924\r\n2026-12-24,VND,USD,0.00004\r\n"
    private val rates = ExchangeRates.parse(csv)!!
    private val date = LocalDate.of(2026, 12, 24)

    @Test fun replaceJustTheExpressionOrAppendAfterEquals() {
        assertEquals(MathAnswer("1+1", "2"), QuickMath.find("Tổng: 1+1"))
        assertEquals("1+1", QuickMath.find("Tổng: 1+1")!!.replace)
        assertEquals("", QuickMath.find("Tổng: 1+1=")!!.replace)
        assertEquals("14", QuickMath.find("2+3*4")?.text)
        assertEquals("20", QuickMath.find("Tổng (2 + 3) × 4")?.text)
        assertEquals("2.4", QuickMath.find("12/5=")?.text)
        assertEquals("-2", QuickMath.find("10-12=")?.text)
        assertEquals("0.3", QuickMath.find("0.1+0.2")?.text)
        assertEquals("0,3", QuickMath.find("0,1+0,2")?.text)
        assertEquals("1235,5", QuickMath.find("1.234,50+1")?.text)
        assertEquals("1235.5", QuickMath.find("1,234.50+1")?.text)
    }

    @Test fun shorthandAndPercentagesKeepDong() {
        for (s in listOf("1tr5", "1,5tr", "1.5TR", "1500k", "1tr+500k", "1,500,000₫"))
            assertEquals(s, "1.500.000đ", QuickMath.find(s)?.text)
        for (s in listOf("1.234,50k", "1,234.50K")) assertEquals(s, "1.234.500đ", QuickMath.find(s)?.text)
        assertEquals("1.050.000đ", QuickMath.find("Cả nhóm 350k*3")?.text)
        assertEquals("35.000đ", QuickMath.find("350k*10%")?.text)
        assertEquals("315.000đ", QuickMath.find("350k-10%")?.text)
        assertEquals("385.000đ", QuickMath.find("350k + 10%")?.text)
        assertEquals("116.667đ", QuickMath.find("350k/3")?.text)
    }

    @Test fun quietOnDatesLinksCodesAndAmbiguousOrIncompleteNumbers() {
        for (s in listOf("+84 901 234 567", "090-123-4567", "0912+34", "12/5", "24/12/2026", "2026-12-24", "12/2026", "2026/12", "10-12", "v1.2.3", "ID123+4",
            "https://shop.vn/1+1", "a@b.com/1$", "123456", "1 eủo", "1 ẻu", "1,234+1", "1.234k", "1.2.3+4", "1.234.50k", "1tr55",
            "1+", "1+1 ", "1+1=2", "2/0=", "5/(1-1)", "(2+3", "1**2", "2k*3k", "2+".repeat(50) + "1"))
            assertNull(s, QuickMath.find(s, rates, date))
    }

    @Test fun foreignRatesAreInvertedRoundedAndDatedOnlyInTheBar() {
        for (s in listOf("1$", "$1", "1 usd", "1 USD"))
            assertEquals(MathAnswer(s, "≈ 25.000đ", "USD   24/12"), QuickMath.find("Giá $s", rates, date))
        for (s in listOf("1€", "€1", "1 euro", "1 EUR"))
            assertEquals(MathAnswer(s, "≈ 27.837đ", "EUR   24/12"), QuickMath.find("Vé xe buýt chỉ $s", rates, date))
        assertEquals("≈ 37.500đ", QuickMath.find("1,5$", rates, date.plusDays(7))?.text)
        assertEquals("≈ 25.000đ", QuickMath.find("For 2 tickets 1 usd", rates, date)?.text)
        assertEquals("", QuickMath.find("1 euro=", rates, date)?.replace)
        assertNull(QuickMath.find("12 + 1 usd", rates, date))
        assertNull(QuickMath.find("1$", rates, date.plusDays(8)))
        assertNull(QuickMath.find("1$", rates, date.minusDays(1)))
        assertNull(QuickMath.find("1$"))
        assertEquals("2", QuickMath.find("1+1", rates, date.plusDays(8))?.text)
    }

    @Test fun rejectIncompleteMismatchedOrInvalidQuotes() {
        for (bad in listOf(csv.replace("EUR", "USD"), csv.replace("VND", "USD"), csv.replaceFirst("24", "23"),
            csv.replace("-12-", "-13-"), csv.replace("0.00004", "0.0"), csv.replace("0.00004", "1e-1000000"), csv + "extra", ""))
            assertNull(bad, ExchangeRates.parse(bad))
    }
}
