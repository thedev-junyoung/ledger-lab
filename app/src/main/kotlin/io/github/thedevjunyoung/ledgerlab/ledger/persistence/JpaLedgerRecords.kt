package io.github.thedevjunyoung.ledgerlab.ledger.persistence

import io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView
import io.github.thedevjunyoung.ledgerlab.ledger.MoveCommand
import io.github.thedevjunyoung.ledgerlab.ledger.application.LedgerRecords
import io.github.thedevjunyoung.ledgerlab.ledger.policy.AccountRef
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Repository

@Repository
class JpaLedgerRecords(
    private val accounts: AccountRepository,
    private val transactions: LedgerTransactionRepository,
    private val entries: LedgerEntryRepository,
) : LedgerRecords {
    override fun findAccount(accountId: Long): AccountRef? = accounts.findRole(accountId)?.let { AccountRef(accountId, it) }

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
