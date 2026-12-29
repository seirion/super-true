package com.trueedu.tong.model.dto.order

import com.trueedu.tong.model.dto.kis.KisRealizedPnlItem
import com.trueedu.tong.model.dto.kiwoom.KiwoomRealizedPnlItem
import com.trueedu.tong.repository.remote.kis.toRealizedPnlItem
import com.trueedu.tong.repository.remote.kiwoom.toRealizedPnlItem
import com.trueedu.tong.ui.views.menu.formatPnlDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RealizedPnlTest {

    @Test
    fun `KIS 실현손익 매핑 시 매도일자·매입단가·매입금액·수익률을 계산한다`() {
        val dto = KisRealizedPnlItem(
            tradeDate = "20260615",
            code = "005930",
            name = "삼성전자",
            sellQty = "10",
            sellPrice = "75000",
            sellAmt = "750000",
            buyAmt = "5000000", // 당일 별도 매수금액이 달라도 매도분 매입원가에 영향 주지 않아야 함
            fee = "150",
            tax = "1350",
            pnlBeforeCost = "50000",
        )

        val item = dto.toRealizedPnlItem()

        assertEquals("20260615", item.tradeDate)
        assertEquals(750_000L, item.totalSellAmount)
        assertEquals(75_000L, item.sellPrice)
        assertEquals(700_000L, item.totalBuyAmount)
        assertEquals(70_000L, item.buyPrice)
        assertEquals(48_500L, item.pnlAfterCost)
        assertEquals(48_500.0 / 700_000.0 * 100.0, item.returnRate!!, 1e-6)
    }

    @Test
    fun `KIS 손실 거래도 매입금액과 음수 수익률을 정확히 계산한다`() {
        val dto = KisRealizedPnlItem(
            tradeDate = "20260616",
            code = "000660",
            name = "SK하이닉스",
            sellQty = "5",
            sellAmt = "900000",
            fee = "200",
            tax = "1800",
            pnlBeforeCost = "-100000",
        )

        val item = dto.toRealizedPnlItem()

        assertEquals(1_000_000L, item.totalBuyAmount)
        assertEquals(200_000L, item.buyPrice)
        assertEquals(-102_000L, item.pnlAfterCost)
        assertEquals(-10.2, item.returnRate!!, 1e-6)
    }

    @Test
    fun `키움 실현손익 매핑 시 일자·매입단가·매입금액·수익률을 파싱한다`() {
        val dto = KiwoomRealizedPnlItem(
            tradeDate = "20260615",
            code = "A005930",
            name = "삼성전자",
            sellQty = "10",
            buyPrice = "70,000",
            sellPrice = "75,000",
            fee = "150",
            tax = "1350",
            pnlBeforeCost = "50,000",
            returnRate = "+6.93",
        )

        val item = dto.toRealizedPnlItem()

        assertEquals("005930", item.code)
        assertEquals("20260615", item.tradeDate)
        assertEquals(70_000L, item.buyPrice)
        assertEquals(700_000L, item.totalBuyAmount)
        assertEquals(75_000L, item.sellPrice)
        assertEquals(750_000L, item.totalSellAmount)
        assertEquals(48_500.0 / 700_000.0 * 100.0, item.returnRate!!, 1e-6)
    }

    @Test
    fun `종목별 합산 시 평균 매입·매도단가와 가중 수익률을 계산하고 서로 다른 날짜는 숨긴다`() {
        val items = listOf(
            RealizedPnlItem(
                code = "005930",
                name = "삼성전자",
                tradeDate = "20260610",
                sellQty = 10,
                sellPrice = 70_000,
                buyPrice = 60_000,
                fee = 100,
                tax = 900,
                pnlBeforeCost = 100_000,
                pnlAfterCost = 99_000,
            ),
            RealizedPnlItem(
                code = "005930",
                name = "삼성전자",
                tradeDate = "20260615",
                sellQty = 10,
                sellPrice = 80_000,
                buyPrice = 70_000,
                fee = 100,
                tax = 900,
                pnlBeforeCost = 100_000,
                pnlAfterCost = 99_000,
            ),
        )

        val grouped = groupRealizedPnlByStock(items)
        assertEquals(1, grouped.size)
        val g = grouped.first()
        assertEquals("", g.tradeDate)
        assertEquals(20L, g.sellQty)
        assertEquals(65_000L, g.buyPrice)
        assertEquals(1_300_000L, g.totalBuyAmount)
        assertEquals(75_000L, g.sellPrice)
        assertEquals(1_500_000L, g.totalSellAmount)
        assertEquals(198_000.0 / 1_300_000.0 * 100.0, g.returnRate!!, 1e-6)
    }

    @Test
    fun `같은 날짜의 매도 건만 합산하면 매도일자를 유지한다`() {
        val items = listOf(
            RealizedPnlItem(
                code = "005930",
                name = "삼성전자",
                tradeDate = "20260615",
                sellQty = 5,
                sellPrice = 70_000,
                buyPrice = 65_000,
                fee = 50,
                tax = 450,
                pnlBeforeCost = 25_000,
                pnlAfterCost = 24_500,
            ),
            RealizedPnlItem(
                code = "005930",
                name = "삼성전자",
                tradeDate = "20260615",
                sellQty = 5,
                sellPrice = 72_000,
                buyPrice = 65_000,
                fee = 50,
                tax = 450,
                pnlBeforeCost = 35_000,
                pnlAfterCost = 34_500,
            ),
        )

        val grouped = groupRealizedPnlByStock(items)
        assertEquals("20260615", grouped.first().tradeDate)
    }

    @Test
    fun `매입금액이 없으면 수익률은 null이다`() {
        val lsLike = RealizedPnlItem(
            code = "005930",
            name = "삼성전자",
            sellQty = 0L,
            sellPrice = 0L,
            fee = 100L,
            tax = 900L,
            pnlBeforeCost = 10_000L,
            pnlAfterCost = 9_000L,
        )
        assertNull(lsLike.returnRate)
        assertNull(groupRealizedPnlByStock(listOf(lsLike)).first().returnRate)
    }

    @Test
    fun `매도일자 포맷을 yyyyMMdd 와 구분자 포함 문자열 모두 지원한다`() {
        assertEquals("2026.06.15", formatPnlDate("20260615"))
        assertEquals("2026.06.15", formatPnlDate("2026-06-15"))
        assertEquals("", formatPnlDate(""))
    }
}
