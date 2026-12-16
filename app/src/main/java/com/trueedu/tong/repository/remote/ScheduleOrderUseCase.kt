package com.trueedu.tong.repository.remote

import com.trueedu.tong.model.BrokerAccount
import com.trueedu.tong.model.BrokerType
import com.trueedu.tong.model.dto.order.ScheduleOrderItem
import com.trueedu.tong.model.dto.order.ScheduleOrderRequest
import com.trueedu.tong.repository.remote.kis.KisScheduleOrderRepository
import com.trueedu.tong.repository.remote.meritz.MeritzScheduleOrderRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 예약주문 진입점.
 *
 * 예약주문 API 가 있는 KIS·메리츠만 지원한다. 메리츠는 정정 API 가 없어 취소 후 재등록해야 한다.
 */
@Singleton
class ScheduleOrderUseCase @Inject constructor(
    private val kisRepo: KisScheduleOrderRepository,
    private val meritzRepo: MeritzScheduleOrderRepository,
) {
    fun isSupported(brokerType: BrokerType) =
        brokerType == BrokerType.KIS || brokerType == BrokerType.MERITZ

    /** 등록한 예약을 정정할 수 있는지. 메리츠는 정정 API 가 없다 */
    fun supportsModify(brokerType: BrokerType) = brokerType == BrokerType.KIS

    /** 예약이 몇 번 나가는지 안내 문구. 증권사마다 예약 방식이 다르다 */
    fun scheduleNotice(brokerType: BrokerType): String = when (brokerType) {
        BrokerType.MERITZ -> "지정가로 예약되며, 다음 영업일 장 시작 시 한 번 주문됩니다."
        else -> "지정가로 예약되며, 예약은 30일 뒤 영업일까지 매일 장 시작 시 주문됩니다."
    }

    suspend fun getList(account: BrokerAccount): Result<List<ScheduleOrderItem>> =
        when (account.brokerType) {
            BrokerType.KIS -> kisRepo.getScheduleOrders(account)
            BrokerType.MERITZ -> meritzRepo.getScheduleOrders(account)
            else -> unsupported(account)
        }

    suspend fun place(account: BrokerAccount, request: ScheduleOrderRequest): Result<String> =
        when (account.brokerType) {
            BrokerType.KIS -> kisRepo.placeScheduleOrder(account, request)
            BrokerType.MERITZ -> meritzRepo.placeScheduleOrder(account, request)
            else -> unsupported(account)
        }

    suspend fun cancel(account: BrokerAccount, item: ScheduleOrderItem): Result<Unit> =
        when (account.brokerType) {
            BrokerType.KIS -> kisRepo.cancelScheduleOrder(account, item.seq)
            BrokerType.MERITZ -> meritzRepo.cancelScheduleOrder(account, item.seq, item.code)
            else -> unsupported(account)
        }

    suspend fun modify(
        account: BrokerAccount,
        item: ScheduleOrderItem,
        request: ScheduleOrderRequest,
    ): Result<Unit> = when (account.brokerType) {
        BrokerType.KIS -> kisRepo.modifyScheduleOrder(account, item.seq, request)
        BrokerType.MERITZ -> Result.failure(
            UnsupportedOperationException("메리츠증권은 예약주문 정정을 지원하지 않습니다. 취소 후 다시 등록해 주세요")
        )
        else -> unsupported(account)
    }

    private fun <T> unsupported(account: BrokerAccount): Result<T> = Result.failure(
        UnsupportedOperationException("${account.brokerType.displayName}은 예약주문을 지원하지 않습니다")
    )
}
