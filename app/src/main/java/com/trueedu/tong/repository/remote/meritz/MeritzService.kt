package com.trueedu.tong.repository.remote.meritz

import kotlinx.serialization.json.JsonObject
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.FieldMap
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.HeaderMap
import retrofit2.http.POST
import retrofit2.http.QueryMap
import retrofit2.http.Url

interface MeritzAuthService {
    @FormUrlEncoded
    @POST("oauth2/token")
    suspend fun getToken(@FieldMap fields: Map<String, String>): Response<JsonObject>
}

/** 조회는 GET 쿼리, 주문은 POST JSON. 오류도 본문으로 읽어야 해서 [JsonObject] 응답으로 받는다. */
interface MeritzApiService {
    @GET
    suspend fun get(
        @Url path: String,
        @HeaderMap headers: Map<String, String>,
        @QueryMap query: Map<String, String>,
    ): Response<JsonObject>

    @POST
    suspend fun post(
        @Url path: String,
        @HeaderMap headers: Map<String, String>,
        @Body body: JsonObject,
    ): Response<JsonObject>
}
