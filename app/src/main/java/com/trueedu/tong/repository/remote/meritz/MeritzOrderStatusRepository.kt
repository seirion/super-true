package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.dto.meritz.MeritzFields
import com.trueedu.tong.model.dto.order.FilledOrderItem
import com.trueedu.tong.model.dto.order.UnfilledOrderItem
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

@Singleton
class MeritzOrderStatusRepository @Inject constructor(
    private val client: MeritzApiClient,
) {
    /** trading/v1/orders/history 당일 주문내역 (cntg_cls_code 0:전체 1:체결 2:미체결) */
    private suspend fun fetchOrders(account: BrokerAccount, cntgClsCode: String): List<MeritzFields> =
        client.getPaged(
            account,
            "trading/v1/orders/history",
            mapOf(
                "oder_date" to LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE),
                "deal_cls_code" to "0",
                "cntg_cls_code" to cntgClsCode,
                "sort_stnd_code" to "1",
            ),
        ).getOrThrow()

    suspend fun getUnfilled(account: BrokerAccount): Result<List<UnfilledOrderItem>> = runCatching {
        toUnfilled(fetchOrders(account, "2"))
    }

    suspend fun getFilled(account: BrokerAccount): Result<List<FilledOrderItem>> = runCatching {
        toFilled(fetchOrders(account, "1"))
    }

    companion object {
        /**
         * 취소 요청 행(rctf_cncl_cls_code 3)은 건너뛴다: 취소된 수량은 원주문 행(cncl_qty)에 나타난다.
         * 거부된 주문(oder_pros_stat_cls_code 3)은 잔량이 남아 있어도 미체결이 아니다.
         */
        private fun MeritzFields.isActiveOrderRow() = str("rctf_cncl_cls_code") != "3"

        internal fun toUnfilled(rows: List<MeritzFields>): List<UnfilledOrderItem> =
            rows.filter { it.isActiveOrderRow() && it.str("oder_pros_stat_cls_code") != "3" }
                .filter { (it.long("ncnt_qty") ?: 0L) > 0L }
                .map { o ->
                    UnfilledOrderItem(
                        ordNo = (o.long("oder_no") ?: 0L).toString(),
                        code = o.str("iscd").removePrefix("A"),
                        name = o.str("kor_issu_abwr_name"),
                        isBuy = o.str("deal_cls_code") == "2",
                        ordPrice = o.long("oder_unpr") ?: 0L,
                        ordQty = o.long("odqt") ?: 0L,
                        filledQty = o.long("total_cntg_qty") ?: 0L,
                        remainQty = o.long("ncnt_qty") ?: 0L,
                        ordTime = o.str("oder_pros_sta_time").take(6),
                        // 주문내역 응답에 거래소가 없어 SOR 로 보낸다(메리츠가 고름)
                        stexTp = "SOR",
                    )
                }

        internal fun toFilled(rows: List<MeritzFields>): List<FilledOrderItem> =
            rows.filter { it.isActiveOrderRow() }
                .filter { (it.long("total_cntg_qty") ?: 0L) > 0L }
                .map { o ->
                    FilledOrderItem(
                        code = o.str("iscd").removePrefix("A"),
                        name = o.str("kor_issu_abwr_name"),
                        isBuy = o.str("deal_cls_code") == "2",
                        filledPrice = (o.num("cntg_unpr") ?: 0.0).roundToLong(),
                        filledQty = o.long("total_cntg_qty") ?: 0L,
                        filledTime = o.str("oder_pros_sta_time").take(6),
                    )
                }
    }
}
