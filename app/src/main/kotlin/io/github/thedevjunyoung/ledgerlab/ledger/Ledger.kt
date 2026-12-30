package io.github.thedevjunyoung.ledgerlab.ledger

import java.time.OffsetDateTime

// ledger 모듈의 공개 기능. 다른 모듈은 이 패키지의 타입만 쓴다(설계 02 4·5절).
interface Ledger {
    // 두 계좌 사이에서 돈을 옮긴다. 호출한 쪽 트랜잭션에 참여한다.
    // 잔액 부족은 결과값이고 그때 쓰기는 0건이다. 계약 위반 입력, UNIQUE 위반(같은 출처 재사용, 같은 범위 키·지갑의 웰컴머니 입금), 시스템 오류는 예외이며 호출한 쪽이 되돌려야 한다.
    // 잔액이 부족하면 출처 재사용 검사 전에 결과를 돌려준다(차감 전에는 쓰지 않으므로 쓰기 0건).
    fun move(command: MoveCommand): MoveResult

    // 사용자의 지갑 계좌 ID. 지갑이 없으면 null
    fun findUserWallet(userId: Long): Long?

    // 계좌의 잔액. 계좌가 없으면 null
    fun balanceOf(accountId: Long): Long?

    // 계좌의 원장 기록을 최신순으로 limit건(1..100) 돌려준다. 다음 페이지는 마지막 기록의 entryId를 beforeEntryId로 넘긴다. 계좌가 없으면 빈 목록
    // 조회의 계약 위반 입력(limit 범위 밖)도 이동과 같이 예외이며 참여한 트랜잭션을 되돌린다.
    fun history(
        accountId: Long,
        beforeEntryId: Long? = null,
        limit: Int = 20,
    ): List<LedgerEntryView>
}

// 출처 ID는 호출한 모듈의 업무 ID(송금 ID, 지급 ID)다. scopeKey는 웰컴머니에만 넣는 업무 범위 키(이벤트 ID)다.
data class MoveCommand(
    val fromAccountId: Long,
    val toAccountId: Long,
    val amount: Long,
    val type: TransactionType,
    val sourceType: SourceType,
    val sourceId: Long,
    val scopeKey: Long? = null,
)

sealed interface MoveResult {
    data class Moved(
        val transactionId: Long,
    ) : MoveResult

    data object InsufficientBalance : MoveResult
}

enum class TransactionType { TRANSFER, WELCOME_MONEY }

enum class SourceType { TRANSFER, REWARD_PAYOUT }

data class LedgerEntryView(
    val entryId: Long,
    val transactionId: Long,
    val type: TransactionType,
    // 부호 있는 금액. 입금 +, 출금 −
    val amount: Long,
    val createdAt: OffsetDateTime,
)

// 호출한 쪽 결함으로 생긴 계약 위반 입력. RuntimeException이라 참여한 트랜잭션을 되돌림 전용으로 만든다.
class LedgerContractViolation(
    message: String,
) : IllegalArgumentException(message)
