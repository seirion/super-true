package com.trueedu.tong.model.dto.meritz

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import retrofit2.Response

/**
 * 메리츠 응답 본문(JSON 객체) 접근 도우미.
 *
 * 값은 문자열이거나 숫자이고 문자열에는 오른쪽 공백이 붙어 있어, 공백과 콤마를 걷어낸 뒤 읽는다.
 * 오류는 HTTP 500 에 같은 모양의 본문으로 오므로 [of] 가 성공·실패 응답을 같은 방식으로 읽는다.
 */
class MeritzFields(private val obj: JsonObject) {
    fun str(key: String): String {
        val v = obj[key] as? JsonPrimitive ?: return ""
        // 국내 시세 응답의 rsp_cd 에는 널 문자가 섞여 오므로 함께 걷어낸다
        return if (v is JsonNull) "" else v.content.replace("\u0000", "").trim()
    }

    fun has(key: String): Boolean = obj[key] != null && obj[key] !is JsonNull

    fun num(key: String): Double? = str(key).replace(",", "").toDoubleOrNull()

    fun long(key: String): Long? = num(key)?.toLong()

    /** 연속조회 키처럼 오른쪽 공백까지 그대로 돌려줘야 하는 값 */
    fun raw(key: String): String {
        val v = obj[key] as? JsonPrimitive ?: return ""
        return if (v is JsonNull) "" else v.content
    }

    fun obj(key: String): MeritzFields =
        MeritzFields((obj[key] as? JsonObject) ?: JsonObject(emptyMap()))

    fun rows(key: String): List<MeritzFields> =
        (obj[key] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::MeritzFields) } ?: emptyList()

    /** rsp_msg 와 rsp_sub_msg 를 함께 쓴다. 실제 조치 정보는 rsp_sub_msg 에 담긴다. */
    fun message(): String =
        listOf(str("rsp_msg"), str("rsp_sub_msg")).filter { it.isNotEmpty() }.joinToString(" — ")

    /** 토큰 발급 실패 본문: 일반 오류(rsp_cd/rsp_msg)이거나 OAuth 오류(error/error_description) */
    fun tokenErrorMessage(): String {
        val code = str("rsp_cd").ifEmpty { str("error") }
        val msg = message().ifEmpty { str("error_description") }
        return listOf(code, msg).filter { it.isNotEmpty() }.joinToString(" ")
    }

    companion object {
        /** 성공이든 실패든 본문을 읽는다. 본문이 없거나 JSON 객체가 아니면 빈 값. */
        fun of(resp: Response<JsonObject>): MeritzFields {
            resp.body()?.let { return MeritzFields(it) }
            val text = runCatching { resp.errorBody()?.string() }.getOrNull().orEmpty()
            val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            return MeritzFields(parsed ?: JsonObject(emptyMap()))
        }
    }
}
