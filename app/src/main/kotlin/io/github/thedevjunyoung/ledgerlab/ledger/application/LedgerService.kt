package io.github.thedevjunyoung.ledgerlab.ledger.application

import io.github.thedevjunyoung.ledgerlab.ledger.Ledger
import io.github.thedevjunyoung.ledgerlab.ledger.LedgerContractViolation
import io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView
import io.github.thedevjunyoung.ledgerlab.ledger.MoveCommand
import io.github.thedevjunyoung.ledgerlab.ledger.MoveResult
import io.github.thedevjunyoung.ledgerlab.ledger.domain.DebitResult
import io.github.thedevjunyoung.ledgerlab.ledger.domain.LedgerStore
import io.github.thedevjunyoung.ledgerlab.ledger.domain.MovePolicy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

// 기본 전파(REQUIRED)로 호출한 쪽 트랜잭션에 참여한다.
@Service
class LedgerService(
    private val store: LedgerStore,
) : Ledger {
    // 보내는 쪽 차감이 성공하기 전에는 아무것도 쓰지 않는다(설계 02 4.3절). 그 앞의 단계는 읽기만 한다.
    @Transactional
    override fun move(command: MoveCommand): MoveResult {
        MovePolicy.validateInput(command)
        val from = store.findAccount(command.fromAccountId) ?: throw LedgerContractViolation("없는 계좌: ${command.fromAccountId}")
        val to = store.findAccount(command.toAccountId) ?: throw LedgerContractViolation("없는 계좌: ${command.toAccountId}")
        MovePolicy.validateRoles(command, from, to)

        if (store.debit(from.id, command.amount, MovePolicy.allowsNegative(from.role)) == DebitResult.INSUFFICIENT) {
            return MoveResult.InsufficientBalance
        }
        store.credit(to.id, command.amount)
        return MoveResult.Moved(store.record(command))
    }

    @Transactional(readOnly = true)
    override fun findUserWallet(userId: Long): Long? = store.findUserWallet(userId)

    @Transactional(readOnly = true)
    override fun balanceOf(accountId: Long): Long? = store.balanceOf(accountId)

    @Transactional(readOnly = true)
    override fun history(
        accountId: Long,
        beforeEntryId: Long?,
        limit: Int,
    ): List<LedgerEntryView> {
        if (limit !in 1..MAX_PAGE) throw LedgerContractViolation("limit은 1..$MAX_PAGE 이어야 한다: $limit")
        return store.history(accountId, beforeEntryId, limit)
    }

    companion object {
        const val MAX_PAGE = 100
    }
}
