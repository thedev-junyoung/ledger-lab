package io.github.thedevjunyoung.ledgerlab.ledger.application

// 잔액 변경 포트. 잠금 실험에서 구현을 바꿔 끼울 지점이라 원장 기록·조회(LedgerRecords)와 나눈다.
// 잔액 차감은 "차감 시도 → 성공 | 잔액 부족" 연산 하나로 두어 조건부 UPDATE와 row lock 어느 쪽으로도 구현할 수 있게 한다(설계 02 8.4절).
interface BalanceStore {
    // 음수를 허용하지 않으면 잔액이 금액 이상일 때만 차감한다. 잔액 부족이면 아무것도 쓰지 않는다.
    fun debit(
        accountId: Long,
        amount: Long,
        allowNegative: Boolean,
    ): DebitResult

    fun credit(
        accountId: Long,
        amount: Long,
    )
}

enum class DebitResult { DEBITED, INSUFFICIENT }
