package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.account.AccountSummary
import com.trueedu.tong.model.account.HoldingStock
import com.trueedu.tong.model.dto.meritz.MeritzFields
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MeritzAccountRepository @Inject constructor(
    private val client: MeritzApiClient,
) {
    /** 계좌 평가(요약) accounts/v1/me/valuation + 종목별 평가 accounts/v1/me/holdings */
    suspend fun getAccountSummary(account: BrokerAccount): Result<AccountSummary> = runCatching {
        val valuation = client.get(account, "accounts/v1/me/valuation").getOrThrow().obj("data")
        val rows = client.getPaged(account, "accounts/v1/me/holdings", mapOf("nthn_rmnd_incu_yn" to "N")).getOrThrow()
        makeSummary(account.id, valuation, rows)
    }

    companion object {
        internal fun makeSummary(accountId: Long, v: MeritzFields, rows: List<MeritzFields>): AccountSummary {
            // 같은 종목이 잔고 유형(일반·신용)별로 여러 행으로 오면 합친다.
            class Acc(var name: String = "", var qty: Long = 0, var purchase: Long = 0, var eval: Long = 0,
                      var pnl: Long = 0, var price: Long = 0, var prev: Long = 0)

            val byCode = linkedMapOf<String, Acc>()
            for (r in rows) {
                val iscd = r.str("iscd")
                // 국내 주식(pros_trgt_cls_code 1)은 코드가 "A" + 6자리, 해외 종목은 건너뛴다
                if (r.str("pros_trgt_cls_code") != "1" || !iscd.startsWith("A")) continue
                val qty = r.long("rmnd_qty") ?: 0L
                if (qty <= 0) continue
                val a = byCode.getOrPut(iscd.removePrefix("A")) { Acc() }
                a.name = r.str("isnm")
                a.qty += qty
                a.purchase += r.long("byng_amt") ?: 0L
                a.eval += r.long("vltn_amt") ?: 0L
                a.pnl += r.long("vltn_prls_amt") ?: 0L
                a.price = r.long("psnt_prc") ?: 0L
                a.prev = r.long("prdy_last_prc") ?: 0L
            }

            val holdings = byCode.map { (code, a) ->
                HoldingStock(
                    code = code,
                    name = a.name,
                    quantity = a.qty.toDouble(),
                    avgPrice = if (a.qty > 0) a.purchase.toDouble() / a.qty else 0.0,
                    currentPrice = a.price.takeIf { it > 0 }?.toDouble(),
                    evaluationAmount = a.eval.toDouble(),
                    profitAmount = a.pnl.toDouble(),
                    profitRate = if (a.purchase > 0) a.pnl.toDouble() / a.purchase * 100 else 0.0,
                    prevClose = a.prev.takeIf { it > 0 }?.toDouble(),
                )
            }

            val stockEval = v.num("mksc_vltn_amt") ?: 0.0
            val purchase = v.num("byng_amt") ?: 0.0
            val profit = stockEval - purchase
            return AccountSummary(
                accountId = accountId,
                totalAsset = v.num("aset_vltn_amt") ?: 0.0,
                // 메리츠가 주는 예수금은 D+2 예정 금액 하나뿐이라 D+1·D+2 칸은 비운다
                deposit = v.num("d2_aft_tfam") ?: 0.0,
                depositD1 = null,
                depositD2 = null,
                totalProfitAmount = profit,
                totalProfitRate = if (purchase > 0) profit / purchase * 100 else 0.0,
                holdings = holdings,
            )
        }
    }
}
