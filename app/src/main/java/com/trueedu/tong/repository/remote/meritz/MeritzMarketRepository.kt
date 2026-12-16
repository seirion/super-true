package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.CandleData
import com.trueedu.tong.model.CandlePeriod
import com.trueedu.tong.model.StockInfo
import com.trueedu.tong.model.dto.meritz.MeritzFields
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 메리츠증권 국내 시세(현재가·일봉·분봉) 조회.
 *
 * 주/월봉 API 가 없어 일봉을 묶어 만든다.
 */
@Singleton
class MeritzMarketRepository @Inject constructor(
    private val client: MeritzApiClient,
) {
    /** 현재가 조회 market/v1/prices */
    suspend fun getStockInfo(account: BrokerAccount, code: String): Result<StockInfo> = runCatching {
        val body = client.get(
            account,
            "market/v1/prices",
            mapOf("mrkt_div_code" to MARKET_UNIFIED, "iscd" to code),
        ).getOrThrow()
        makeStockInfo(code, body.obj("data"))
    }

    /** 시세추이 조회. 분봉은 candles/minutes, 그 밖은 candles/days 를 쓴다 */
    suspend fun getCandles(
        account: BrokerAccount,
        code: String,
        period: CandlePeriod,
        minuteInterval: Int,
    ): Result<List<CandleData>> = runCatching {
        if (period == CandlePeriod.MINUTE) {
            val rows = client.getPaged(
                account,
                "market/v1/candles/minutes",
                mapOf(
                    "mrkt_div_code" to MARKET_UNIFIED,
                    "iscd" to code,
                    // 봉 간격은 초 단위로 넣는다
                    "hour_cls_code" to (minuteInterval * 60).toString(),
                ),
                maxPages = MINUTE_PAGES,
            ).getOrThrow()
            makeMinuteCandles(rows, LocalDate.now())
        } else {
            val to = LocalDate.now()
            // 기간 조회는 from 과 to 를 함께 넣어야 하고 최대 1년이다. 넣지 않으면 40건만 온다
            val rows = client.getPaged(
                account,
                "market/v1/candles/days",
                mapOf(
                    "mrkt_div_code" to MARKET_UNIFIED,
                    "iscd" to code,
                    "from" to to.minusYears(1).format(YMD),
                    "to" to to.format(YMD),
                ),
            ).getOrThrow()
            makeDayCandles(rows, period)
        }
    }

    companion object {
        /** KRX + NXT 통합 시세 */
        private const val MARKET_UNIFIED = "TJ"
        private const val MINUTE_PAGES = 3
        private val YMD: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

        internal fun makeStockInfo(code: String, q: MeritzFields): StockInfo {
            // 전일대비부호: 1 상한, 2 상승, 3 보합, 4 하한, 5 하락
            val sign = if (q.str("prdy_vrss_sign") in setOf("4", "5")) -1.0 else 1.0
            return StockInfo(
                code = q.str("shrn_iscd").ifBlank { code },
                name = q.str("kor_isnm"),
                currentPrice = q.num("stck_prpr") ?: 0.0,
                delta = abs(q.num("prdy_vrss") ?: 0.0) * sign,
                rate = abs(q.num("prdy_ctrt") ?: 0.0) * sign,
                open = q.num("oprc") ?: 0.0,
                high = q.num("hprc") ?: 0.0,
                low = q.num("lprc") ?: 0.0,
                volume = q.long("acml_vol") ?: 0L,
                // 시가총액·자본금 모두 억원 단위로 내려온다
                marketCap = q.num("avls"),
                per = q.num("per"),
                pbr = q.num("pbr"),
                eps = q.num("fnaf_eps"),
                bps = q.num("fnaf_bps"),
                roe = null,
                ev = null,
                salesAmount = null,
                operatingProfit = null,
                netProfit = null,
                parValue = q.num("fcam"),
                capital = q.num("cpfn"),
                listedShares = q.long("lstn_stcn"),
                settlementMonth = q.str("stac_month").ifBlank { null },
                week52High = positiveOrNull(q.num("52_week_hgpr")),
                week52Low = positiveOrNull(q.num("52_week_lwpr")),
                upperLimit = positiveOrNull(q.num("mxpr")),
                lowerLimit = positiveOrNull(q.num("llam")),
                foreignExhaustionRate = q.num("frgn_ehrt"),
                creditRate = q.num("whol_fncg_rmnd_rate"),
            )
        }

        /** 일봉 행 → 최신 → 과거 순. 주/월봉은 일봉을 묶어 만든다 */
        internal fun makeDayCandles(rows: List<MeritzFields>, period: CandlePeriod): List<CandleData> {
            val days = rows.map { r ->
                CandleData(
                    datetime = r.str("date"),
                    open = r.num("oprc") ?: 0.0,
                    high = r.num("hprc") ?: 0.0,
                    low = r.num("lprc") ?: 0.0,
                    close = r.num("stck_clpr") ?: 0.0,
                    volume = r.long("acml_vol") ?: 0L,
                )
            }
                .filter { it.datetime.length == 8 }
                .sortedByDescending { it.datetime }

            if (period == CandlePeriod.DAY) return days
            return days.reversed()
                .groupBy { groupKey(it.datetime, period) }
                .map { (_, group) -> merge(group) }
                .sortedByDescending { it.datetime }
        }

        /**
         * 분봉 행 → 최신 → 과거 순.
         * 응답에 날짜가 없고 시각(HHMMSS)만 와서, [today] 부터 거꾸로 읽다가 시각이 되올라가면 하루씩 당긴다.
         */
        internal fun makeMinuteCandles(rows: List<MeritzFields>, today: LocalDate): List<CandleData> {
            var date = today
            var prevTime: String? = null
            return rows.mapNotNull { r ->
                val time = r.str("cntg_hour").padEnd(6, '0').take(6)
                if (time.isBlank() || time.toLongOrNull() == null) return@mapNotNull null
                prevTime?.let { if (time > it) date = date.minusDays(1) }
                prevTime = time
                CandleData(
                    datetime = date.format(YMD) + time,
                    open = r.num("oprc") ?: 0.0,
                    high = r.num("hprc") ?: 0.0,
                    low = r.num("lprc") ?: 0.0,
                    close = r.num("stck_prpr") ?: 0.0,
                    volume = r.long("cntg_vol") ?: 0L,
                )
            }
        }

        private fun groupKey(date: String, period: CandlePeriod): String {
            if (period == CandlePeriod.MONTH) return date.take(6)
            val d = LocalDate.parse(date, YMD)
            val week = WeekFields.ISO
            return "%d-%02d".format(d.get(week.weekBasedYear()), d.get(week.weekOfWeekBasedYear()))
        }

        /** 한 묶음(주·월)의 봉: 시가는 첫날, 종가는 마지막 날. [group] 은 과거 → 최신 순 */
        private fun merge(group: List<CandleData>): CandleData = CandleData(
            datetime = group.first().datetime,
            open = group.first().open,
            high = group.maxOf { it.high },
            low = group.filter { it.low > 0.0 }.minOfOrNull { it.low } ?: 0.0,
            close = group.last().close,
            volume = group.sumOf { it.volume },
        )

        private fun positiveOrNull(v: Double?): Double? = v?.takeIf { it > 0.0 }
    }
}
