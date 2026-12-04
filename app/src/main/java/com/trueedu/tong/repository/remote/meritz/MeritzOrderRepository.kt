package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.dto.meritz.MeritzFields
import com.trueedu.tong.model.dto.order.OrderRequest
import com.trueedu.tong.model.dto.order.OrderResult
import com.trueedu.tong.model.dto.order.UnfilledOrderItem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MeritzOrderRepository @Inject constructor(
    private val client: MeritzApiClient,
) {
    /** trading/v1/orders/buy · sell */
    suspend fun placeOrder(account: BrokerAccount, request: OrderRequest): Result<OrderResult> = runCatching {
        val body = orderBody(
            code = request.code,
            qty = request.quantity.toLong(),
            price = request.price,
            market = request.isMarket,
            originalOrderNo = 0L,
            whole = false,
            exchange = MeritzExchange.toCode(request.exchangeId),
        )
        val path = if (request.isBuy) "trading/v1/orders/buy" else "trading/v1/orders/sell"
        acceptedOrder(client.post(account, path, body).getOrThrow())
    }

    /** trading/v1/orders/cancel — 남은 수량 전부 취소 */
    suspend fun cancel(account: BrokerAccount, order: UnfilledOrderItem): Result<OrderResult> = runCatching {
        val body = orderBody(
            code = order.code,
            qty = order.remainQty,
            price = order.ordPrice,
            market = false,
            originalOrderNo = order.ordNo.toLongOrNull() ?: 0L,
            whole = true,
            exchange = MeritzExchange.toCode(order.stexTp),
        )
        acceptedOrder(client.post(account, "trading/v1/orders/cancel", body).getOrThrow())
    }

    /** trading/v1/orders/modify — 남은 수량 전부를 새 가격으로 정정 */
    suspend fun modify(account: BrokerAccount, order: UnfilledOrderItem, newPrice: Long): Result<OrderResult> = runCatching {
        require(newPrice > 0) { "정정할 단가를 입력해 주세요." }
        require(order.remainQty > 0) { "정정할 수량이 없습니다." }
        val body = orderBody(
            code = order.code,
            qty = order.remainQty,
            price = newPrice,
            market = false,
            originalOrderNo = order.ordNo.toLongOrNull() ?: 0L,
            whole = true,
            exchange = MeritzExchange.toCode(order.stexTp),
        )
        acceptedOrder(client.post(account, "trading/v1/orders/modify", body).getOrThrow())
    }

    companion object {
        /** 주문 본문. 종목코드는 시세와 달리 "A" + 6자리이고, 신규 주문에는 원주문이 없다(0). */
        internal fun orderBody(
            code: String,
            qty: Long,
            price: Long,
            market: Boolean,
            originalOrderNo: Long,
            whole: Boolean,
            exchange: String,
        ): JsonObject = JsonObject(
            mapOf(
                "iscd" to JsonPrimitive("A" + code.removePrefix("A")),
                "oder_unpr" to JsonPrimitive(if (market) 0L else price),
                "odqt" to JsonPrimitive(qty),
                "oder_cls_code" to JsonPrimitive(if (market) "05" else "01"),
                "oder_cond_cls_code" to JsonPrimitive("0"),
                "orgl_oder_no" to JsonPrimitive(originalOrderNo),
                "whol_rctf_cncl_yn" to JsonPrimitive(if (whole) "Y" else "N"),
                "warn_cnfr_yn" to JsonPrimitive("N"),
                "exch_kind_code" to JsonPrimitive(exchange),
            )
        )

        /** 주문 응답 판정. 응답 코드가 접수여도 경고(warn_cls_code 가 "0" 이 아님)면 주문이 접수되지 않은 것이다. */
        internal fun acceptedOrder(body: MeritzFields): OrderResult {
            val data = body.obj("data")
            val warn = data.str("warn_cls_code")
            if (warn.isNotEmpty() && warn != "0") {
                val msg = data.str("warn_msg")
                error("주문이 접수되지 않았습니다" + if (msg.isEmpty()) "(경고 $warn)." else ": $msg")
            }
            return OrderResult(success = true, ordNo = data.str("oder_no"), message = body.message())
        }
    }
}

/** 앱의 거래소 구분(KRX/NXT/SOR)과 메리츠 exch_kind_code(01/02/03) 변환. SOR 은 메리츠가 거래소를 고른다. */
object MeritzExchange {
    fun toCode(exchangeId: String): String = when (exchangeId) {
        "KRX" -> "01"
        "NXT" -> "02"
        else -> "03"
    }
}
