package io.github.thedevjunyoung.ledgerlab.ledger.application

import io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView
import io.github.thedevjunyoung.ledgerlab.ledger.MoveCommand
import io.github.thedevjunyoung.ledgerlab.ledger.policy.AccountRef

// 계좌 조회, 원장 기록 추가, 지갑·잔액·내역 조회 포트. 잔액 변경은 BalanceStore가 맡는다.
interface LedgerRecords {
    fun findAccount(accountId: Long): AccountRef?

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
