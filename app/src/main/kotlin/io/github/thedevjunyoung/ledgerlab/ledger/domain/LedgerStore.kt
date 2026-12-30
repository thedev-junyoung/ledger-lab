package io.github.thedevjunyoung.ledgerlab.ledger.domain

import io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView
import io.github.thedevjunyoung.ledgerlab.ledger.MoveCommand

// 저장 포트. 잔액 차감은 "차감 시도 → 성공 | 잔액 부족" 연산 하나로 두어 조건부 UPDATE와 row lock 어느 쪽으로도 구현할 수 있게 한다(설계 02 8.4절).
interface LedgerStore {
    fun findAccount(accountId: Long): AccountRef?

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

    // 원장 거래 1개와 기록 2개(보내는 쪽 −, 받는 쪽 +)를 추가하고 거래 ID를 돌려준다.
    fun record(command: MoveCommand): Long

    fun findUserWallet(userId: Long): Long?

    fun balanceOf(accountId: Long): Long?

    fun history(
        accountId: Long,
        beforeEntryId: Long?,
        limit: Int,
    ): List<LedgerEntryView>
}

enum class DebitResult { DEBITED, INSUFFICIENT }
