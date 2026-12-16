package com.trueedu.tong.repository.remote

import com.trueedu.tong.di.KisRetrofitQualifier
import com.trueedu.tong.di.KiwoomRetrofitQualifier
import com.trueedu.tong.di.LsRetrofitQualifier
import com.trueedu.tong.di.TossRetrofitQualifier
import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.CandleData
import com.trueedu.tong.model.CandlePeriod
import com.trueedu.tong.model.dto.candle.LsCandleInBlock
import com.trueedu.tong.model.dto.candle.LsCandleRequest
import com.trueedu.tong.model.dto.candle.LsMinuteCandleInBlock
import com.trueedu.tong.model.dto.candle.LsMinuteCandleRequest
import com.trueedu.tong.repository.local.CredentialStorage
import com.trueedu.tong.repository.remote.auth.TokenManager
import com.trueedu.tong.repository.remote.kb.KbMarketRepository
import com.trueedu.tong.repository.remote.meritz.MeritzMarketRepository
import com.trueedu.tong.repository.remote.kis.KisCandleService
import com.trueedu.tong.repository.remote.kiwoom.KiwoomCandleService
import com.trueedu.tong.repository.remote.ls.LsCandleService
import com.trueedu.tong.repository.remote.toss.TossCandleService
import com.trueedu.tong.utils.logD
import com.trueedu.tong.utils.logE
import retrofit2.Response
import retrofit2.Retrofit
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 캔들(봉) 차트 데이터 조회 레포지토리.
 *
 * 증권사 별 차트 API 응답을 공통 [CandleData] 모델로 변환한다.
 * 계좌 우선순위 선택(키움→LS→KIS)은 ViewModel 에서 담당한다.
 */
@Singleton
class CandleRepository @Inject constructor(
    @KiwoomRetrofitQualifier private val kiwoomRetrofit: Retrofit,
    @KisRetrofitQualifier private val kisRetrofit: Retrofit,
    @LsRetrofitQualifier private val lsRetrofit: Retrofit,
    @TossRetrofitQualifier private val tossRetrofit: Retrofit,
    private val credentialStorage: CredentialStorage,
    private val tokenManager: TokenManager,
    private val kbMarketRepository: KbMarketRepository,
    private val meritzMarketRepository: MeritzMarketRepository,
) {
    private val kiwoomService by lazy { kiwoomRetrofit.create(KiwoomCandleService::class.java) }
    private val kisService by lazy { kisRetrofit.create(KisCandleService::class.java) }
    private val lsService by lazy { lsRetrofit.create(LsCandleService::class.java) }
    private val tossService by lazy { tossRetrofit.create(TossCandleService::class.java) }

    /** 키움증권 캔들 조회 (기간별 TR/응답 배열키 분기) */
    suspend fun fetchKiwoom(account: BrokerAccount, code: String, period: CandlePeriod = CandlePeriod.DAY, minuteInterval: Int = 1): Result<List<CandleData>> = runCatching {
        val token = tokenManager.getValidToken(account).getOrThrow()
        val shortCode = code.removePrefix("A")
        val today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val apiId = when (period) {
            CandlePeriod.MINUTE -> "ka10080"
            CandlePeriod.DAY    -> "ka10081"
            CandlePeriod.WEEK   -> "ka10082"
            CandlePeriod.MONTH  -> "ka10083"
        }
        logD("CandleRepo.fetchKiwoom: code=$shortCode, period=$period, apiId=$apiId")

        val headers = mapOf(
            "authorization" to "Bearer $token",
            "api-id" to apiId,
            "content-type" to "application/json;charset=UTF-8",
            "cont-yn" to "N",
            "next-key" to "",
        )

        val result: List<CandleData> = when (period) {
            CandlePeriod.MINUTE -> {
                val body = mapOf("stk_cd" to shortCode, "tic_scope" to minuteInterval.toString(), "upd_stkpc_tp" to "1")
                val resp = kiwoomService.getMinuteCandles(headers, body)
                logD("CandleRepo.fetchKiwoom MINUTE: httpCode=${resp.code()}")
                val data = resp.body() ?: error("키움 분봉 응답 없음: ${resp.code()}")
                logD("CandleRepo.fetchKiwoom MINUTE: count=${data.candles.size}")
                data.candles.map {
                    CandleData(datetime = it.datetime, open = priceOf(it.open), high = priceOf(it.high),
                        low = priceOf(it.low), close = priceOf(it.close), volume = long(it.volume) ?: 0L)
                }
            }
            CandlePeriod.DAY -> {
                val body = mapOf("stk_cd" to shortCode, "base_dt" to today, "upd_stkpc_tp" to "1")
                val resp = kiwoomService.getDayCandles(headers, body)
                logD("CandleRepo.fetchKiwoom DAY: httpCode=${resp.code()}")
                val data = resp.body() ?: error("키움 일봉 응답 없음: ${resp.code()}")
                logD("CandleRepo.fetchKiwoom DAY: count=${data.candles.size}")
                data.candles.map {
                    CandleData(datetime = it.date, open = priceOf(it.open), high = priceOf(it.high),
                        low = priceOf(it.low), close = priceOf(it.close), volume = long(it.volume) ?: 0L)
                }
            }
            CandlePeriod.WEEK -> {
                val body = mapOf("stk_cd" to shortCode, "base_dt" to today, "upd_stkpc_tp" to "1")
                val resp = kiwoomService.getWeekCandles(headers, body)
                logD("CandleRepo.fetchKiwoom WEEK: httpCode=${resp.code()}")
                val data = resp.body() ?: error("키움 주봉 응답 없음: ${resp.code()}")
                logD("CandleRepo.fetchKiwoom WEEK: count=${data.candles.size}")
                data.candles.map {
                    CandleData(datetime = it.date, open = priceOf(it.open), high = priceOf(it.high),
                        low = priceOf(it.low), close = priceOf(it.close), volume = long(it.volume) ?: 0L)
                }
            }
            CandlePeriod.MONTH -> {
                val body = mapOf("stk_cd" to shortCode, "base_dt" to today, "upd_stkpc_tp" to "1")
                val resp = kiwoomService.getMonthCandles(headers, body)
                logD("CandleRepo.fetchKiwoom MONTH: httpCode=${resp.code()}")
                val data = resp.body() ?: error("키움 월봉 응답 없음: ${resp.code()}")
                logD("CandleRepo.fetchKiwoom MONTH: count=${data.candles.size}")
                data.candles.map {
                    CandleData(datetime = it.date, open = priceOf(it.open), high = priceOf(it.high),
                        low = priceOf(it.low), close = priceOf(it.close), volume = long(it.volume) ?: 0L)
                }
            }
        }
        logD("CandleRepo.fetchKiwoom: parsed ${result.size} candles")
        result
    }.also { r -> r.onFailure { logE("CandleRepo.fetchKiwoom error: ${it.message}") } }

    /** LS증권 캔들 조회 (t8410=일/주/월봉, t8412=분봉) */
    suspend fun fetchLs(account: BrokerAccount, code: String, period: CandlePeriod = CandlePeriod.DAY, minuteInterval: Int = 1): Result<List<CandleData>> = runCatching {
        val token = tokenManager.getValidToken(account).getOrThrow()
        val shortCode = code.removePrefix("A")
        // t8410: gubun 2=일, 3=주, 4=월 / 분봉은 t8412
        val isMinute = period == CandlePeriod.MINUTE
        val trCd = if (isMinute) "t8412" else "t8410"
        val gubun = when (period) {
            CandlePeriod.DAY   -> "2"
            CandlePeriod.WEEK  -> "3"
            CandlePeriod.MONTH -> "4"
            else -> "2"
        }
        logD("CandleRepo.fetchLs: code=$shortCode, period=$period, trCd=$trCd, interval=$minuteInterval")
        val headers = mapOf(
            "authorization" to "Bearer $token",
            "tr_cd" to trCd,
            "tr_cont" to "N",
            "tr_cont_key" to "",
            "content-type" to "application/json; charset=utf-8",
        )

        val candles = if (isMinute) {
            val req = LsMinuteCandleRequest(inBlock = LsMinuteCandleInBlock(code = shortCode, interval = minuteInterval.toString()))
            val resp = lsService.getMinuteCandles(headers, req)
            logD("CandleRepo.fetchLs MINUTE: httpCode=${resp.code()}")
            val data = resp.body() ?: error("LS 분봉 응답 없음: ${resp.code()}")
            logD("CandleRepo.fetchLs MINUTE: count=${data.candles.size}")
            data.candles
        } else {
            val req = LsCandleRequest(inBlock = LsCandleInBlock(code = shortCode, period = gubun))
            val resp = lsService.getDailyCandles(headers, req)
            logD("CandleRepo.fetchLs: httpCode=${resp.code()}")
            val data = resp.body() ?: error("LS 캔들 응답 없음: ${resp.code()}")
            logD("CandleRepo.fetchLs: count=${data.candles.size}")
            data.candles
        }

        val result = candles.map {
            CandleData(
                datetime = it.date,
                open = priceOf(it.open),
                high = priceOf(it.high),
                low = priceOf(it.low),
                close = priceOf(it.close),
                volume = long(it.volume) ?: 0L,
            )
        }
        logD("CandleRepo.fetchLs: parsed ${result.size} candles")
        result
    }.also { r -> r.onFailure { logE("CandleRepo.fetchLs error: ${it.message}") } }

    /** KIS 캔들 조회 (기간별 FID_PERIOD_DIV_CODE 분기) */
    suspend fun fetchKis(account: BrokerAccount, code: String, period: CandlePeriod = CandlePeriod.DAY): Result<List<CandleData>> = runCatching {
        val token = tokenManager.getValidToken(account).getOrThrow()
        val shortCode = code.removePrefix("A")
        // D=일봉, W=주봉, M=월봉 / 분봉은 당일만 지원 (inquire-time-itemchartprice)
        val periodCode = when (period) {
            CandlePeriod.DAY   -> "D"
            CandlePeriod.WEEK  -> "W"
            CandlePeriod.MONTH -> "M"
            CandlePeriod.MINUTE -> "D"  // KIS 분봉은 당일만 → 일봉으로 폴백
        }
        logD("CandleRepo.fetchKis: code=$shortCode, period=$period, periodCode=$periodCode")
        val headers = mapOf(
            "authorization" to "Bearer $token",
            "appkey" to credentialStorage.getAppKey(account.id),
            "appsecret" to credentialStorage.getAppSecret(account.id),
            "tr_id" to "FHKST03010100",
            "custtype" to "P",
        )
        val today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val startDate = LocalDate.now().minusYears(1).format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val queries = mapOf(
            "FID_COND_MRKT_DIV_CODE" to "J",
            "FID_INPUT_ISCD" to shortCode,
            "FID_INPUT_DATE_1" to startDate,
            "FID_INPUT_DATE_2" to today,
            "FID_PERIOD_DIV_CODE" to periodCode,
            "FID_ORG_ADJ_PRC" to "0",
        )
        val resp = kisService.getDailyCandles(headers, queries)
        logD("CandleRepo.fetchKis: httpCode=${resp.code()}, bodyNull=${resp.body() == null}")
        val data = resp.body() ?: error("KIS 캔들 응답 없음: ${resp.code()}")
        logD("CandleRepo.fetchKis: rtCd=${data.rtCd}, msg=${data.msg}, candleCount=${data.candles.size}")
        if (data.rtCd != "0") error("KIS 캔들 오류: ${data.msg}")

        val result = data.candles.map {
            CandleData(
                datetime = it.date,
                open = priceOf(it.open),
                high = priceOf(it.high),
                low = priceOf(it.low),
                close = priceOf(it.close),
                volume = long(it.volume) ?: 0L,
            )
        }
        logD("CandleRepo.fetchKis: parsed ${result.size} candles")
        result
    }.also { r -> r.onFailure { logE("CandleRepo.fetchKis error: ${it.message}") } }

    /** 토스증권 캔들 조회 (/api/v1/candles, candleType: DAY/MINUTE) */
    suspend fun fetchToss(account: BrokerAccount, code: String, period: CandlePeriod = CandlePeriod.DAY, minuteInterval: Int = 1): Result<List<CandleData>> = runCatching {
        val shortCode = code.removePrefix("A")
        val candleType = if (period == CandlePeriod.MINUTE) "MINUTE" else "DAY"
        logD("CandleRepo.fetchToss: code=$shortCode, period=$period, candleType=$candleType")
        val params = buildMap {
            put("symbol", shortCode)
            put("candleType", candleType)
            if (period == CandlePeriod.MINUTE) put("interval", minuteInterval.toString())
        }

        val resp = tossRetry(account) { token ->
            tossService.getCandles(mapOf("Authorization" to "Bearer $token"), params)
        }
        logD("CandleRepo.fetchToss: httpCode=${resp.code()}")
        val data = resp.body() ?: error("토스 캔들 응답 없음: ${resp.code()}")
        logD("CandleRepo.fetchToss: count=${data.data.size}")

        val result = data.data.map {
            CandleData(
                datetime = it.timestamp,
                open = priceOf(it.open),
                high = priceOf(it.high),
                low = priceOf(it.low),
                close = priceOf(it.close),
                volume = long(it.volume) ?: 0L,
            )
        }
        logD("CandleRepo.fetchToss: parsed ${result.size} candles")
        result
    }.also { r -> r.onFailure { logE("CandleRepo.fetchToss error: ${it.message}") } }

    /** KB증권 통합차트 IVS11560 */
    suspend fun fetchKb(account: BrokerAccount, code: String, period: CandlePeriod = CandlePeriod.DAY, minuteInterval: Int = 1): Result<List<CandleData>> =
        kbMarketRepository.getCandles(account, code.removePrefix("A"), period, minuteInterval)

    suspend fun fetchMeritz(account: BrokerAccount, code: String, period: CandlePeriod = CandlePeriod.DAY, minuteInterval: Int = 1): Result<List<CandleData>> =
        meritzMarketRepository.getCandles(account, code.removePrefix("A"), period, minuteInterval)

    /** 토스 토큰 오류(HTTP 401) 시 강제 갱신 후 1회 재시도 */
    private suspend fun <T> tossRetry(
        account: BrokerAccount,
        block: suspend (token: String) -> Response<T>,
    ): Response<T> {
        val token = tokenManager.getValidToken(account).getOrThrow()
        val resp = block(token)
        if (resp.code() != 401) return resp
        tokenManager.invalidateToken(account.id)
        val newToken = tokenManager.refreshToken(account).getOrThrow()
        return block(newToken)
    }

    // --- 파싱 헬퍼 ---

    /** 부호/콤마 제거 후 Double. "+1,200" -> 1200.0, "" -> null */
    private fun num(s: String?): Double? =
        s?.trim()?.replace(",", "")?.replace("+", "")?.takeIf { it.isNotBlank() }?.toDoubleOrNull()

    /** 가격 필드: 부호는 등락방향 표시일 뿐이므로 절대값 사용 */
    private fun priceOf(s: String?): Double = num(s)?.let { abs(it) } ?: 0.0

    private fun long(s: String?): Long? =
        s?.trim()?.replace(",", "")?.replace("+", "")?.takeIf { it.isNotBlank() }
            ?.toDoubleOrNull()?.let { abs(it).toLong() }
}
