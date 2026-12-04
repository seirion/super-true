package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.model.dto.meritz.MeritzFields
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MeritzMappingTest {
    private fun fields(s: String) = MeritzFields(Json.parseToJsonElement(s) as JsonObject)
    private fun rows(s: String) = fields("""{"data":$s}""").rows("data")

    @Test
    fun `공백과 콤마를 걷어내 숫자로 읽는다`() {
        val f = fields("""{"a":"  1,234 ","b":12,"c":"x","k":"KEY  "}""")
        assertEquals(1234L, f.long("a"))
        assertEquals(12L, f.long("b"))
        assertNull(f.num("c"))
        assertEquals("KEY  ", f.raw("k"))
        assertEquals("KEY", f.str("k"))
    }

    @Test
    fun `메시지는 rsp_msg 와 rsp_sub_msg 를 함께 쓴다`() {
        assertEquals("오류 — 조치", fields("""{"rsp_msg":"오류 ","rsp_sub_msg":" 조치"}""").message())
        assertEquals("invalid_client 인증 실패", fields("""{"error":"invalid_client","error_description":"인증 실패"}""").tokenErrorMessage())
    }

    @Test
    fun `잔고는 국내 종목만 같은 종목끼리 합쳐 만든다`() {
        val v = fields("""{"mksc_vltn_amt":"1,100","aset_vltn_amt":"1500","byng_amt":1000,"d2_aft_tfam":400}""")
        val holdings = rows("""[
            {"iscd":"A005930 ","pros_trgt_cls_code":"1","isnm":"삼성전자","rmnd_qty":"6","byng_amt":600,"vltn_amt":660,"vltn_prls_amt":60,"psnt_prc":110,"prdy_last_prc":100},
            {"iscd":"A005930","pros_trgt_cls_code":"1","isnm":"삼성전자","rmnd_qty":4,"byng_amt":400,"vltn_amt":440,"vltn_prls_amt":40,"psnt_prc":110,"prdy_last_prc":100},
            {"iscd":"AAPL","pros_trgt_cls_code":"2","isnm":"애플","rmnd_qty":1,"byng_amt":1,"vltn_amt":1,"vltn_prls_amt":0,"psnt_prc":1,"prdy_last_prc":1},
            {"iscd":"A000660","pros_trgt_cls_code":"1","isnm":"SK하이닉스","rmnd_qty":0}
        ]""")
        val s = MeritzAccountRepository.makeSummary(7L, v, holdings)
        assertEquals(1, s.holdings.size)
        val h = s.holdings[0]
        assertEquals("005930", h.code)
        assertEquals(10.0, h.quantity, 0.0)
        assertEquals(100.0, h.avgPrice, 0.0)
        assertEquals(1100.0, h.evaluationAmount, 0.0)
        assertEquals(10.0, h.profitRate, 1e-9)
        assertEquals(100.0, h.prevClose!!, 0.0)
        assertEquals(1500.0, s.totalAsset, 0.0)
        assertEquals(400.0, s.deposit, 0.0)
        assertEquals(100.0, s.totalProfitAmount, 0.0)
        assertEquals(10.0, s.totalProfitRate, 1e-9)
    }

    @Test
    fun `주문 본문은 A 접두 종목코드와 거래소 코드를 쓴다`() {
        val body = MeritzOrderRepository.orderBody("005930", 3, 70000, false, 0L, false, MeritzExchange.toCode("KRX"))
        assertEquals("A005930", body["iscd"]!!.jsonPrimitive.content)
        assertEquals("70000", body["oder_unpr"]!!.jsonPrimitive.content)
        assertEquals("01", body["oder_cls_code"]!!.jsonPrimitive.content)
        assertEquals("01", body["exch_kind_code"]!!.jsonPrimitive.content)
        val market = MeritzOrderRepository.orderBody("A005930", 3, 70000, true, 0L, false, MeritzExchange.toCode("SOR"))
        assertEquals("A005930", market["iscd"]!!.jsonPrimitive.content)
        assertEquals("0", market["oder_unpr"]!!.jsonPrimitive.content)
        assertEquals("05", market["oder_cls_code"]!!.jsonPrimitive.content)
        assertEquals("03", market["exch_kind_code"]!!.jsonPrimitive.content)
        assertEquals("02", MeritzExchange.toCode("NXT"))
    }

    @Test
    fun `응답 경고가 있으면 접수로 보지 않는다`() {
        val ok = MeritzOrderRepository.acceptedOrder(fields("""{"rsp_msg":"접수","data":{"oder_no":" 123 ","warn_cls_code":"0"}}"""))
        assertEquals("123", ok.ordNo)
        try {
            MeritzOrderRepository.acceptedOrder(fields("""{"data":{"oder_no":"1","warn_cls_code":"2","warn_msg":"상한가 초과"}}"""))
            fail("경고는 오류여야 한다")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("상한가 초과"))
        }
    }

    @Test
    fun `주문내역은 취소 요청 행과 거부 주문을 미체결에서 뺀다`() {
        val orders = rows("""[
            {"oder_no":11,"iscd":"A005930","kor_issu_abwr_name":"삼성전자","deal_cls_code":"2","odqt":10,"oder_unpr":70000,"total_cntg_qty":3,"cntg_unpr":69999.6,"ncnt_qty":7,"oder_pros_sta_time":"0910301234","oder_pros_stat_cls_code":"1","rctf_cncl_cls_code":"1"},
            {"oder_no":12,"iscd":"A005930","deal_cls_code":"1","odqt":5,"oder_unpr":71000,"total_cntg_qty":0,"ncnt_qty":5,"oder_pros_stat_cls_code":"3","rctf_cncl_cls_code":"1"},
            {"oder_no":13,"iscd":"A005930","deal_cls_code":"2","odqt":5,"oder_unpr":70000,"total_cntg_qty":0,"ncnt_qty":5,"oder_pros_stat_cls_code":"1","rctf_cncl_cls_code":"3"}
        ]""")
        val unfilled = MeritzOrderStatusRepository.toUnfilled(orders)
        assertEquals(listOf("11"), unfilled.map { it.ordNo })
        assertTrue(unfilled[0].isBuy)
        assertEquals(7L, unfilled[0].remainQty)
        assertEquals("091030", unfilled[0].ordTime)
        assertEquals("SOR", unfilled[0].stexTp)

        val filled = MeritzOrderStatusRepository.toFilled(orders)
        assertEquals(1, filled.size)
        assertEquals(70000L, filled[0].filledPrice)
        assertEquals(3L, filled[0].filledQty)
        assertFalse(filled[0].isBuy.not())
    }

    @Test
    fun `초당 한도를 넘기면 창이 비도록 기다린다`() = runTest {
        var t = 0L
        val sleeps = mutableListOf<Long>()
        val limiter = MeritzApiClient.RateLimiter(
            perSecond = 2,
            now = { t },
            sleep = { ms -> sleeps += ms; t += ms * 1_000_000 },
        )
        limiter.acquire(); limiter.acquire()
        assertTrue(sleeps.isEmpty())
        limiter.acquire()
        assertEquals(1, sleeps.size)
        assertTrue(sleeps[0] in 1000..1002)
    }
}
