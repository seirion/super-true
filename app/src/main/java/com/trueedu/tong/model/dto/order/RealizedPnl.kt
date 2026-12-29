package com.trueedu.tong.model.dto.order

data class RealizedPnlItem(
    val code: String,
    val name: String,
    val tradeDate: String = "",                         // 매도 일자 (yyyyMMdd)
    val sellQty: Long,
    val sellPrice: Long,
    val buyPrice: Long = 0L,                            // 매입단가 (합산 시 평균 매입단가)
    val fee: Long,
    val tax: Long,
    val pnlBeforeCost: Long,                            // 비용전 실현손익
    val pnlAfterCost: Long,                             // 비용후 실현손익
    val totalSellAmount: Long = sellQty * sellPrice,    // 총 매도금액 (합산 시 명시적으로 지정)
    val totalBuyAmount: Long = sellQty * buyPrice,      // 총 매입금액 (합산 시 명시적으로 지정)
    val returnRate: Double? = calcRealizedReturnRate(pnlAfterCost, totalBuyAmount), // 수익률 (%)
)

fun calcRealizedReturnRate(pnl: Long, buyAmount: Long): Double? =
    if (buyAmount > 0L) pnl.toDouble() / buyAmount * 100.0 else null

fun groupRealizedPnlByStock(items: List<RealizedPnlItem>): List<RealizedPnlItem> =
    items.groupBy { it.code }.map { (_, group) ->
        val sellQty = group.sumOf { it.sellQty }
        val totalSellAmount = group.sumOf { it.totalSellAmount }
        val totalBuyAmount = group.sumOf { it.totalBuyAmount }
        val pnlBefore = group.sumOf { it.pnlBeforeCost }
        val pnlAfter = group.sumOf { it.pnlAfterCost }
        val distinctDates = group.map { it.tradeDate }.filter { it.isNotBlank() }.distinct()
        RealizedPnlItem(
            code = group.first().code,
            name = group.first().name,
            tradeDate = if (distinctDates.size == 1) distinctDates.first() else "",
            sellQty = sellQty,
            sellPrice = if (sellQty > 0L) totalSellAmount / sellQty else 0L,
            buyPrice = if (sellQty > 0L) totalBuyAmount / sellQty else 0L,
            fee = group.sumOf { it.fee },
            tax = group.sumOf { it.tax },
            pnlBeforeCost = pnlBefore,
            pnlAfterCost = pnlAfter,
            totalSellAmount = totalSellAmount,
            totalBuyAmount = totalBuyAmount,
            returnRate = calcRealizedReturnRate(pnlAfter, totalBuyAmount),
        )
    }.sortedByDescending { it.pnlBeforeCost }

data class RealizedPnlSummary(
    val totalPnlBeforeCost: Long,
    val totalPnlAfterCost: Long,
    val totalFee: Long,
    val totalTax: Long,
    val items: List<RealizedPnlItem>,
)

enum class PnlDateRange {
    TODAY, THIS_MONTH, THIS_YEAR, CUSTOM
}
