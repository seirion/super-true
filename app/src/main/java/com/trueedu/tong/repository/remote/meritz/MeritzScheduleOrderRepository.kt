package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.dto.meritz.MeritzFields
import com.trueedu.tong.model.dto.order.ScheduleOrderItem
import com.trueedu.tong.model.dto.order.ScheduleOrderRequest
import com.trueedu.tong.utils.yyyyMMdd
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 메리츠증권 국내주식 예약주문.
 *
 * 조회 trading/v1/reserved-orders, 등록 reserved-orders/buy·sell, 취소 reserved-orders/cancel.
 * 정정 API 는 없어 취소 후 다시 등록해야 한다.
 *
 * 예약 방식은 일반예약("1") 고정이라 익영업일 한 번만 주문이 나간다.
 */
@Singleton
class MeritzScheduleOrderRepository @Inject constructor(
    private val client: MeritzApiClient,
) {
    /** 오늘부터 [monthsAhead] 개월 뒤까지 등록된 예약. 취소된 예약은 뺀다 */
    suspend fun getScheduleOrders(
        account: BrokerAccount,
        monthsAhead: Long = 1,
    ): Result<List<ScheduleOrderItem>> = runCatching {
        val today = LocalDate.now()
        val rows = client.getPaged(
            account,
            "trading/v1/reserved-orders",
            mapOf(
                "oder_sta_date" to today.yyyyMMdd(),
                "oder_fin_date" to today.plusMonths(monthsAhead).yyyyMMdd(),
                "iqry_cls_code" to "2", // 전체(취소된 예약 포함) — 체결된 예약도 함께 받으려고 전체로 조회한다
                "deal_cls_code" to "0",
            ),
        ).getOrThrow()
        toItems(rows)
    }

    suspend fun placeScheduleOrder(account: BrokerAccount, request: ScheduleOrderRequest): Result<String> =
        runCatching {
            val path = if (request.isBuy) "trading/v1/reserved-orders/buy" else "trading/v1/reserved-orders/sell"
            val body = client.post(account, path, placeBody(request)).getOrThrow()
            accepted(body)
        }

    suspend fun cancelScheduleOrder(account: BrokerAccount, seq: String, code: String): Result<Unit> =
        runCatching {
            val body = client.post(account, "trading/v1/reserved-orders/cancel", cancelBody(seq, code)).getOrThrow()
            accepted(body)
            Unit
        }

    companion object {
        /** 예약 번호는 취소에 등록일자와 번호가 모두 필요해 둘을 묶어 쓴다 */
        private const val SEQ_SEPARATOR = ":"

        internal fun placeBody(request: ScheduleOrderRequest): JsonObject = JsonObject(
            mapOf(
                "iscd" to JsonPrimitive(request.code.removePrefix("A")),
                // 예약주문유형: 현금 매수 "02", 현금 매도 "01"
                "adod_type_code" to JsonPrimitive(if (request.isBuy) "02" else "01"),
                "odqt" to JsonPrimitive(request.quantity.toString()),
                "oder_unpr" to JsonPrimitive(request.price.toString()),
                "oder_cls_code" to JsonPrimitive("01"),
                "oder_rsev_cls_code" to JsonPrimitive("1"),
                "warn_cnfr_yn" to JsonPrimitive("N"),
            )
        )

        internal fun cancelBody(seq: String, code: String): JsonObject {
            val (date, no) = splitSeq(seq)
            return JsonObject(
                mapOf(
                    "iscd" to JsonPrimitive(code.removePrefix("A")),
                    "oder_rsev_mst_date" to JsonPrimitive(date),
                    "oder_rsev_mst_no" to JsonPrimitive(no),
                    "warn_cnfr_yn" to JsonPrimitive("N"),
                )
            )
        }

        internal fun splitSeq(seq: String): Pair<String, String> {
            val i = seq.indexOf(SEQ_SEPARATOR)
            return if (i < 0) seq to "" else seq.take(i) to seq.drop(i + 1)
        }

        /** 접수 응답 판정. 응답코드가 접수여도 경고(warn_cls_code 가 "0" 이 아님)면 접수되지 않은 것이다 */
        internal fun accepted(body: MeritzFields): String {
            val data = body.obj("data")
            val warn = data.str("warn_cls_code")
            if (warn.isNotEmpty() && warn != "0") {
                val msg = data.str("msg_cntt")
                error("예약주문이 접수되지 않았습니다" + if (msg.isEmpty()) "(경고 $warn)." else ": $msg")
            }
            return data.str("oder_rsev_mst_date") + SEQ_SEPARATOR + data.str("oder_rsev_mst_no")
        }

        internal fun toItems(rows: List<MeritzFields>): List<ScheduleOrderItem> = rows.mapNotNull { r ->
            // 취소된 예약(cncl_cls_code "02")은 목록에서 뺀다
            if (r.str("cncl_cls_code") == "02") return@mapNotNull null
            val quantity = r.long("odqt") ?: 0L
            val filled = r.long("acml_cntg_qty") ?: 0L
            ScheduleOrderItem(
                seq = r.str("oder_rsev_mst_date") + SEQ_SEPARATOR + r.str("oder_rsev_mst_no"),
                code = r.str("iscd").removePrefix("A"),
                name = r.str("iscd_name"),
                isBuy = r.str("deal_cls_code") == "2",
                price = r.long("oder_unpr") ?: 0L,
                quantity = quantity,
                filledQuantity = filled,
                orderDate = r.str("oder_sta_date"),
                endDate = r.str("oder_fin_date"),
                // 전량 체결된 예약은 더 손댈 수 없어 KIS 와 같은 '처리' 로 표시한다
                processResult = if (quantity > 0 && filled >= quantity) "처리" else "",
                rejectReason = "",
            )
        }
    }
}
