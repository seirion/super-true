package com.trueedu.tong.repository.remote.meritz

import com.trueedu.tong.model.CandlePeriod
import com.trueedu.tong.model.dto.order.ScheduleOrderRequest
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
import java.time.LocalDate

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
    fun `시세는 전일대비부호로 등락 방향을 정한다`() {
        val q = fields("""{"shrn_iscd":"005930","kor_isnm":"삼성전자 ","stck_prpr":71000,"prdy_vrss":1000,
            "prdy_vrss_sign":"5","prdy_ctrt":"1.43","oprc":70000,"hprc":72000,"lprc":69000,"acml_vol":"1,234",
            "avls":4000000,"per":"18.27","pbr":"1.87","fnaf_eps":"6564","fnaf_bps":"63997","fcam":"100",
            "cpfn":7780,"lstn_stcn":5846278608,"stac_month":"12","52_week_hgpr":90000,"52_week_lwpr":0,
            "mxpr":92000,"llam":50000,"frgn_ehrt":"46.71","whol_fncg_rmnd_rate":"0.40"}""")
        val info = MeritzMarketRepository.makeStockInfo("005930", q)
        assertEquals("삼성전자", info.name)
        assertEquals(71000.0, info.currentPrice, 0.0)
        assertEquals(-1000.0, info.delta, 0.0)
        assertEquals(-1.43, info.rate, 1e-9)
        assertEquals(1234L, info.volume)
        assertEquals(4000000.0, info.marketCap!!, 0.0)
        assertEquals(7780.0, info.capital!!, 0.0)
        assertEquals(90000.0, info.week52High!!, 0.0)
        // 값이 0 이면 비운다
        assertNull(info.week52Low)
        assertNull(info.roe)
    }

    @Test
    fun `주월봉은 일봉을 묶어 만든다`() {
        val days = rows("""[
            {"date":"20261106","oprc":110,"hprc":130,"lprc":90,"stck_clpr":120,"acml_vol":10},
            {"date":"20261105","oprc":100,"hprc":115,"lprc":95,"stck_clpr":105,"acml_vol":20},
            {"date":"20261030","oprc":80,"hprc":90,"lprc":70,"stck_clpr":85,"acml_vol":30}
        ]""")
        val daily = MeritzMarketRepository.makeDayCandles(days, CandlePeriod.DAY)
        assertEquals(listOf("20261106", "20261105", "20261030"), daily.map { it.datetime })

        val weekly = MeritzMarketRepository.makeDayCandles(days, CandlePeriod.WEEK)
        assertEquals(2, weekly.size)
        assertEquals("20261105", weekly[0].datetime)
        assertEquals(100.0, weekly[0].open, 0.0)
        assertEquals(120.0, weekly[0].close, 0.0)
        assertEquals(130.0, weekly[0].high, 0.0)
        assertEquals(90.0, weekly[0].low, 0.0)
        assertEquals(30L, weekly[0].volume)

        val monthly = MeritzMarketRepository.makeDayCandles(days, CandlePeriod.MONTH)
        assertEquals(listOf("20261105", "20261030"), monthly.map { it.datetime })
    }

    @Test
    fun `분봉은 시각이 되올라가면 하루를 당긴다`() {
        val minutes = rows("""[
            {"cntg_hour":"093000","oprc":100,"hprc":110,"lprc":95,"stck_prpr":105,"cntg_vol":7},
            {"cntg_hour":"092900","oprc":99,"hprc":101,"lprc":98,"stck_prpr":100,"cntg_vol":3},
            {"cntg_hour":"153000","oprc":90,"hprc":92,"lprc":89,"stck_prpr":91,"cntg_vol":5}
        ]""")
        val candles = MeritzMarketRepository.makeMinuteCandles(minutes, LocalDate.of(2026, 11, 6))
        assertEquals(
            listOf("20261106093000", "20261106092900", "20261105153000"),
            candles.map { it.datetime },
        )
        assertEquals(7L, candles[0].volume)
        assertEquals(105.0, candles[0].close, 0.0)
    }

    @Test
    fun `예약주문 목록은 취소된 예약을 빼고 전량 체결을 처리로 본다`() {
        val rows = rows("""[
            {"oder_rsev_mst_date":"20261106","oder_rsev_mst_no":10,"iscd":"A005930","iscd_name":"삼성전자",
             "deal_cls_code":"2","odqt":5,"oder_unpr":70000,"acml_cntg_qty":0,"cncl_cls_code":"01",
             "oder_sta_date":"20261107","oder_fin_date":"20261107"},
            {"oder_rsev_mst_date":"20261106","oder_rsev_mst_no":11,"iscd":"A000660","iscd_name":"SK하이닉스",
             "deal_cls_code":"1","odqt":2,"oder_unpr":500000,"acml_cntg_qty":2,"cncl_cls_code":"01",
             "oder_sta_date":"20261107","oder_fin_date":"20261107"},
            {"oder_rsev_mst_date":"20261106","oder_rsev_mst_no":12,"iscd":"A005930","odqt":1,"cncl_cls_code":"02"}
        ]""")
        val items = MeritzScheduleOrderRepository.toItems(rows)
        assertEquals(listOf("20261106:10", "20261106:11"), items.map { it.seq })
        assertEquals("005930", items[0].code)
        assertTrue(items[0].isBuy)
        assertEquals(70000L, items[0].price)
        assertFalse(items[0].disabled)
        assertFalse(items[1].isBuy)
        // 전량 체결된 예약은 손댈 수 없다
        assertTrue(items[1].disabled)
    }

    @Test
    fun `예약 등록은 매수 매도 유형을 나누고 취소는 등록일자와 번호를 함께 보낸다`() {
        val buy = MeritzScheduleOrderRepository.placeBody(
            ScheduleOrderRequest(code = "A005930", isBuy = true, price = 70000, quantity = 3)
        )
        assertEquals("005930", buy["iscd"]!!.jsonPrimitive.content)
        assertEquals("02", buy["adod_type_code"]!!.jsonPrimitive.content)
        assertEquals("01", buy["oder_cls_code"]!!.jsonPrimitive.content)
        assertEquals("1", buy["oder_rsev_cls_code"]!!.jsonPrimitive.content)
        val sell = MeritzScheduleOrderRepository.placeBody(
            ScheduleOrderRequest(code = "005930", isBuy = false, price = 70000, quantity = 3)
        )
        assertEquals("01", sell["adod_type_code"]!!.jsonPrimitive.content)

        val cancel = MeritzScheduleOrderRepository.cancelBody("20261106:10", "A005930")
        assertEquals("005930", cancel["iscd"]!!.jsonPrimitive.content)
        assertEquals("20261106", cancel["oder_rsev_mst_date"]!!.jsonPrimitive.content)
        assertEquals("10", cancel["oder_rsev_mst_no"]!!.jsonPrimitive.content)
    }

    @Test
    fun `예약 접수 응답은 경고가 있으면 오류로 본다`() {
        val seq = MeritzScheduleOrderRepository.accepted(
            fields("""{"data":{"warn_cls_code":"0","msg_cntt":"","oder_rsev_mst_date":"20261106","oder_rsev_mst_no":10}}""")
        )
        assertEquals("20261106:10", seq)
        try {
            MeritzScheduleOrderRepository.accepted(
                fields("""{"data":{"warn_cls_code":"2","msg_cntt":"투자위험 종목"}}""")
            )
            fail("경고는 오류여야 한다")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("투자위험 종목"))
        }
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
