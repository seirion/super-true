package com.trueedu.tong.repository.remote.kiwoom

import com.trueedu.tong.di.KiwoomRetrofitQualifier
import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.dto.kiwoom.KiwoomFilledOrder
import com.trueedu.tong.model.dto.kiwoom.KiwoomRealizedPnlItem
import com.trueedu.tong.model.dto.kiwoom.KiwoomUnfilledOrder
import com.trueedu.tong.model.dto.order.OrderResult
import com.trueedu.tong.model.dto.order.RealizedPnlItem
import com.trueedu.tong.model.dto.order.RealizedPnlSummary
import com.trueedu.tong.model.dto.order.calcRealizedReturnRate
import com.trueedu.tong.repository.local.CredentialStorage
import com.trueedu.tong.repository.remote.auth.TokenManager
import retrofit2.Retrofit
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KiwoomOrderStatusRepository @Inject constructor(
    @KiwoomRetrofitQualifier private val retrofit: Retrofit,
    private val credentialStorage: CredentialStorage,
    private val tokenManager: TokenManager,
) {
    private val service by lazy { retrofit.create(KiwoomOrderStatusService::class.java) }

    private fun authHeaders(account: BrokerAccount, apiId: String, token: String) = mapOf(
        "authorization" to "Bearer $token",
        "api-id" to apiId,
        "cont-yn" to "N",
        "next-key" to "",
    )

    suspend fun getUnfilled(account: BrokerAccount): Result<List<KiwoomUnfilledOrder>> = runCatching {
        val body = mapOf(
            "all_stk_tp" to "0",  // 0:전체 1:종목
            "trde_tp" to "0",     // 0:전체 1:매도 2:매수
            "stex_tp" to "0",     // 0:통합 1:KRX 2:NXT
        )
        val b = tokenManager.withTokenRetry(account, { it.returnCode }) { token ->
            val resp = service.getUnfilled(authHeaders(account, "ka10075", token), body)
            resp.body() ?: error("미체결 응답 없음")
        }
        if (b.returnCode != 0) error("미체결 조회 오류: ${b.returnMsg}")
        b.orders
    }

    suspend fun getFilled(account: BrokerAccount): Result<List<KiwoomFilledOrder>> = runCatching {
        val body = mapOf(
            "qry_tp" to "0",      // 0:전체 1:종목
            "sell_tp" to "0",     // 0:전체 1:매도 2:매수
            "stex_tp" to "0",     // 0:통합 1:KRX 2:NXT
        )
        val b = tokenManager.withTokenRetry(account, { it.returnCode }) { token ->
            val resp = service.getFilled(authHeaders(account, "ka10076", token), body)
            resp.body() ?: error("체결 응답 없음")
        }
        if (b.returnCode != 0) error("체결 조회 오류: ${b.returnMsg}")
        b.orders
    }

    suspend fun getRealizedPnl(account: BrokerAccount, startDate: String, endDate: String): Result<RealizedPnlSummary> = runCatching {
        val fmt = DateTimeFormatter.ofPattern("yyyyMMdd")
        val start = LocalDate.parse(startDate, fmt)
        val end = LocalDate.parse(endDate, fmt)

        // ka10073은 종료일 기준 3개월까지만 조회 가능 → 3개월 단위로 분할 호출
        val chunks = mutableListOf<Pair<LocalDate, LocalDate>>()
        var chunkEnd = end
        while (!chunkEnd.isBefore(start)) {
            val chunkStart = maxOf(start, chunkEnd.minusMonths(3).plusDays(1))
            chunks.add(0, Pair(chunkStart, chunkEnd))
            chunkEnd = chunkStart.minusDays(1)
        }

        val allItems = mutableListOf<RealizedPnlItem>()
        for ((s, e) in chunks) {
            val body = mapOf(
                "acnt_no" to account.accountNum,
                "strt_dt" to s.format(fmt),
                "end_dt" to e.format(fmt),
                "stk_cd" to "",
            )
            val b = runCatching {
                tokenManager.withTokenRetry(account, { it.returnCode }) { token ->
                    val resp = service.getRealizedPnl(authHeaders(account, "ka10073", token), body)
                    resp.body() ?: error("실현손익 응답 없음")
                }
            }.getOrNull() ?: continue
            if (b.returnCode != 0) continue  // 해당 구간 오류 시 스킵

            b.items.mapTo(allItems) { it.toRealizedPnlItem() }
        }

        RealizedPnlSummary(
            totalPnlBeforeCost = allItems.sumOf { it.pnlBeforeCost },
            totalPnlAfterCost = allItems.sumOf { it.pnlAfterCost },
            totalFee = allItems.sumOf { it.fee },
            totalTax = allItems.sumOf { it.tax },
            items = allItems,
        )
    }

    suspend fun cancel(account: BrokerAccount, ordNo: String, code: String, stexTp: String = "KRX"): Result<OrderResult> = runCatching {
        val body = mapOf(
            "dmst_stex_tp" to stexTp,        // 원주문과 동일한 거래소
            "orig_ord_no" to ordNo,
            "stk_cd" to code.removePrefix("A"),
            "cncl_qty" to "0",               // 0=전량 취소
        )
        val b = tokenManager.withTokenRetry(account, { it.returnCode }) { token ->
            val resp = service.modifyOrCancel(authHeaders(account, "kt10003", token), body)
            resp.body() ?: error("취소 응답 없음")
        }
        if (b.returnCode != 0) error("취소 오류: ${b.returnMsg}")
        OrderResult(success = true, ordNo = b.ordNo, message = b.returnMsg)
    }

    suspend fun modify(account: BrokerAccount, ordNo: String, code: String, newPrice: Long, qty: Long, stexTp: String = "KRX"): Result<OrderResult> = runCatching {
        val body = mapOf(
            "dmst_stex_tp" to stexTp,        // 원주문과 동일한 거래소
            "orig_ord_no" to ordNo,
            "stk_cd" to code.removePrefix("A"),
            "mdfy_qty" to qty.toString(),    // 정정수량
            "mdfy_uv" to newPrice.toString(), // 정정단가
            "mdfy_cond_uv" to "",
        )
        val b = tokenManager.withTokenRetry(account, { it.returnCode }) { token ->
            val resp = service.modifyOrCancel(authHeaders(account, "kt10002", token), body)
            resp.body() ?: error("정정 응답 없음")
        }
        if (b.returnCode != 0) error("정정 오류: ${b.returnMsg}")
        OrderResult(success = true, ordNo = b.ordNo, message = b.returnMsg)
    }
}

internal fun KiwoomRealizedPnlItem.toRealizedPnlItem(): RealizedPnlItem {
    val feeVal = fee.parseKiwoomLong()
    val taxVal = tax.parseKiwoomLong()
    val pnlBefore = pnlBeforeCost.parseKiwoomLong()
    val pnlAfter = pnlBefore - feeVal - taxVal
    val sellQtyVal = sellQty.parseKiwoomLong()
    val sellPriceVal = sellPrice.parseKiwoomLong()
    val totalSellAmount = sellQtyVal * sellPriceVal
    val parsedBuyPrice = buyPrice.parseKiwoomLong()
    val totalBuyAmount = when {
        parsedBuyPrice > 0L && sellQtyVal > 0L -> parsedBuyPrice * sellQtyVal
        totalSellAmount > 0L -> (totalSellAmount - pnlBefore).coerceAtLeast(0L)
        else -> 0L
    }
    val resolvedBuyPrice = when {
        parsedBuyPrice > 0L -> parsedBuyPrice
        totalBuyAmount > 0L && sellQtyVal > 0L -> totalBuyAmount / sellQtyVal
        else -> 0L
    }
    val apiRate = returnRate.parseKiwoomDouble()
    val resolvedReturnRate = calcRealizedReturnRate(pnlAfter, totalBuyAmount) ?: apiRate

    return RealizedPnlItem(
        code = code.removePrefix("A"),
        name = name,
        tradeDate = tradeDate.trim(),
        sellQty = sellQtyVal,
        sellPrice = sellPriceVal,
        buyPrice = resolvedBuyPrice,
        fee = feeVal,
        tax = taxVal,
        pnlBeforeCost = pnlBefore,
        pnlAfterCost = pnlAfter,
        totalSellAmount = totalSellAmount,
        totalBuyAmount = totalBuyAmount,
        returnRate = resolvedReturnRate,
    )
}

private fun String.parseKiwoomLong(): Long =
    trim().replace(",", "").replace("+", "").toDoubleOrNull()?.toLong() ?: 0L

private fun String.parseKiwoomDouble(): Double? =
    trim().replace(",", "").replace("+", "").takeIf { it.isNotEmpty() }?.toDoubleOrNull()
