package io.github.thedevjunyoung.ledgerlab.ledger.persistence

import io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView
import io.github.thedevjunyoung.ledgerlab.ledger.MoveCommand
import io.github.thedevjunyoung.ledgerlab.ledger.domain.AccountRef
import io.github.thedevjunyoung.ledgerlab.ledger.domain.DebitResult
import io.github.thedevjunyoung.ledgerlab.ledger.domain.LedgerStore
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Repository

// 저장 포트의 첫 구현. 차감은 조건부 UPDATE로 한다. row lock 구현은 1부 동시 처리 실험에서 같은 포트로 더한다.
@Repository
class JpaLedgerStore(
    private val accounts: AccountRepository,
    private val transactions: LedgerTransactionRepository,
    private val entries: LedgerEntryRepository,
) : LedgerStore {
    override fun findAccount(accountId: Long): AccountRef? = accounts.findRole(accountId)?.let { AccountRef(accountId, it) }

    // 계좌 존재는 서비스가 먼저 확인했고 앱 계정은 계좌를 지울 수 없으므로, 0행은 잔액 부족이다.
    override fun debit(
        accountId: Long,
        amount: Long,
        allowNegative: Boolean,
    ): DebitResult =
        if (accounts.debitIfSufficient(accountId, amount, allowNegative) == 1) DebitResult.DEBITED else DebitResult.INSUFFICIENT

    override fun credit(
        accountId: Long,
        amount: Long,
    ) {
        check(accounts.credit(accountId, amount) == 1) { "입금할 계좌가 없다: $accountId" }
    }

    override fun record(command: MoveCommand): Long {
        val tx =
            transactions.save(
                LedgerTransactionEntity(command.type, command.sourceType, command.sourceId, command.scopeKey),
            )
        val txId = checkNotNull(tx.id)
        entries.saveAll(
            listOf(
                LedgerEntryEntity(txId, command.type, command.scopeKey, command.fromAccountId, -command.amount),
                LedgerEntryEntity(txId, command.type, command.scopeKey, command.toAccountId, command.amount),
            ),
        )
        return txId
    }

    override fun findUserWallet(userId: Long): Long? = accounts.findWalletId(userId)

    override fun balanceOf(accountId: Long): Long? = accounts.findBalance(accountId)

    override fun history(
        accountId: Long,
        beforeEntryId: Long?,
        limit: Int,
    ): List<LedgerEntryView> =
        if (beforeEntryId == null) {
            entries.findLatest(accountId, Limit.of(limit))
        } else {
            entries.findBefore(accountId, beforeEntryId, Limit.of(limit))
        }
}
