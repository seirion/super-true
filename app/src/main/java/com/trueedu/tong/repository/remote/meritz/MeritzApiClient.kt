package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.di.MeritzRetrofitQualifier
import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.dto.meritz.MeritzFields
import com.trueedu.tong.repository.remote.auth.TokenManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import retrofit2.Response
import retrofit2.Retrofit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 메리츠증권 Open API 공통 호출부 (https://openapi.imeritz.com:9443).
 *
 * 앱키에 계좌가 묶여 있어 요청에 계좌번호·비밀번호를 넣지 않는다(넣으면 오히려 실패한다).
 * 오류는 HTTP 500 으로 오므로 상태코드가 아니라 본문의 rsp_cd 로 성공 여부를 가른다.
 *
 * 호출 한도(공지): REST 는 앱키 하나당 초당 10건이며 모든 API 를 합산한다. 넘기면 EGW00200 으로 거절된다.
 */
@Singleton
class MeritzApiClient @Inject constructor(
    @MeritzRetrofitQualifier retrofit: Retrofit,
    private val tokenManager: TokenManager,
) {
    private val service by lazy { retrofit.create(MeritzApiService::class.java) }
    // 한도는 앱키(계좌) 단위라 계좌마다 따로 센다
    private val limiters = java.util.concurrent.ConcurrentHashMap<Long, RateLimiter>()

    suspend fun get(account: BrokerAccount, path: String, query: Map<String, String> = emptyMap()): Result<MeritzFields> =
        call(account) { token -> service.get(path, headers(token), query) }

    suspend fun post(account: BrokerAccount, path: String, body: JsonObject): Result<MeritzFields> =
        call(account) { token -> service.post(path, headers(token), body) }

    /** 연속조회(tr_cont "1" + tr_cont_key)를 끝까지 따라가며 data 배열을 이어 붙인다. 같은 키가 다시 오면 멈춘다. */
    suspend fun getPaged(
        account: BrokerAccount,
        path: String,
        query: Map<String, String>,
        maxPages: Int = MAX_PAGES,
    ): Result<List<MeritzFields>> =
        runCatching {
            val rows = mutableListOf<MeritzFields>()
            val seen = mutableSetOf<String>()
            var next = emptyMap<String, String>()
            repeat(maxPages) {
                val body = get(account, path, query + next).getOrThrow()
                rows += body.rows("data")
                val key = body.raw("tr_cont_key")
                if (!hasNextPage(body) || key.isBlank() || !seen.add(key)) return@runCatching rows
                next = mapOf("tr_cont" to "1", "tr_cont_key" to key)
            }
            rows
        }

    /** 다음 페이지 신호는 계열마다 다르다. 시세는 본문 tr_cont, 계좌는 응답코드 5762 로 알린다 */
    private fun hasNextPage(body: MeritzFields): Boolean =
        body.str("tr_cont") == "1" || body.str("rsp_cd") == PAGE_CONTINUE_CODE

    private fun headers(token: String) = mapOf(
        "authorization" to "Bearer $token",
        // 서버는 값을 대조하지 않지만 헤더가 없으면 거절한다
        "mac_address" to "000000000000",
    )

    /**
     * 토큰이 무효하면 버리고 새로 받아 한 번, 초당 한도를 넘으면 잠깐 쉬고 두 번까지 다시 시도한다.
     */
    private suspend fun call(
        account: BrokerAccount,
        send: suspend (token: String) -> Response<JsonObject>,
    ): Result<MeritzFields> = runCatching {
        var tokenRetried = false
        var rateRetries = 0
        var result: MeritzFields? = null
        while (result == null) {
            val token = tokenManager.getValidToken(account).getOrThrow()
            limiters.getOrPut(account.id) { RateLimiter(MAX_REQUESTS_PER_SECOND) }.acquire()
            val resp = send(token)
            val body = MeritzFields.of(resp)
            val code = body.str("rsp_cd")
            if (code in TOKEN_DEAD_CODES && !tokenRetried) {
                tokenRetried = true
                tokenManager.invalidateToken(account.id)
                continue
            }
            if (code in RATE_LIMIT_CODES && rateRetries < 2) {
                rateRetries++
                delay(RETRY_DELAY_MS)
                continue
            }
            // 국내 시세 계열은 rsp_cd 가 손상돼 오므로 data 가 있으면 정상으로 본다
            if (code !in OK_CODES && !body.has("data")) {
                val msg = body.message()
                error(if (msg.isEmpty()) "메리츠 요청 실패: HTTP ${resp.code()}" else "메리츠 오류: $msg")
            }
            result = body
        }
        result
    }

    /** 앱키당 1초 안에 보낸 요청 수를 세어 한도를 넘기지 않게 기다린다. */
    internal class RateLimiter(
        private val perSecond: Int,
        private val now: () -> Long = { System.nanoTime() },
        private val sleep: suspend (Long) -> Unit = { delay(it) },
    ) {
        private val mutex = Mutex()
        private val stamps = ArrayDeque<Long>()

        suspend fun acquire() = mutex.withLock {
            while (true) {
                val t = now()
                while (stamps.isNotEmpty() && t - stamps.first() >= WINDOW_NANOS) stamps.removeFirst()
                if (stamps.size < perSecond) {
                    stamps.addLast(t)
                    return@withLock
                }
                val waitNanos = WINDOW_NANOS - (t - stamps.first()) + 1_000_000
                sleep((waitNanos / 1_000_000).coerceAtLeast(1))
            }
        }
    }

    companion object {
        const val MAX_REQUESTS_PER_SECOND = 10
        private const val WINDOW_NANOS = 1_000_000_000L
        private const val MAX_PAGES = 10
        private const val RETRY_DELAY_MS = 250L

        /** 성공으로 보는 응답 코드. 0001 주문 접수, 5762 다음 페이지 있음, 5766 조회 완료, 5820·5822 자료 없음. */
        const val PAGE_CONTINUE_CODE = "5762"
        val OK_CODES = setOf("0000", "0001", "5620", "5762", "5766", "5820", "5822")
        val TOKEN_DEAD_CODES = setOf("EGW00121", "EGW00123")
        val RATE_LIMIT_CODES = setOf("EGW00200", "EGW00201")
    }
}
