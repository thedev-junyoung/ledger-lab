package io.github.thedevjunyoung.ledgerlab.ledger.persistence

import io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView
import io.github.thedevjunyoung.ledgerlab.ledger.policy.AccountRole
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface AccountRepository : JpaRepository<AccountEntity, Long> {
    @Query("select a.role from AccountEntity a where a.id = :id")
    fun findRole(id: Long): AccountRole?

    @Query("select a.id from AccountEntity a where a.ownerUserId = :userId and a.role = USER_WALLET")
    fun findWalletId(userId: Long): Long?

    @Query("select a.balance from AccountEntity a where a.id = :id")
    fun findBalance(id: Long): Long?

    // 조건부 차감. 확인과 차감이 한 문장이라 동시 요청 사이에 읽고-쓰기 틈이 없다. 영향 행 0은 잔액 부족이다.
    @Modifying
    @Query(
        "UPDATE ledger.account SET balance = balance - :amount WHERE id = :id AND (balance >= :amount OR :allowNegative)",
        nativeQuery = true,
    )
    fun debitIfSufficient(
        id: Long,
        amount: Long,
        allowNegative: Boolean,
    ): Int

    @Modifying
    @Query("UPDATE ledger.account SET balance = balance + :amount WHERE id = :id", nativeQuery = true)
    fun credit(
        id: Long,
        amount: Long,
    ): Int
}

interface LedgerTransactionRepository : JpaRepository<LedgerTransactionEntity, Long>

interface LedgerEntryRepository : JpaRepository<LedgerEntryEntity, Long> {
    // 칸 값으로 읽는다. Entity로 읽으면 같은 트랜잭션에서 방금 추가한 기록의 생성 시각(DB 기본값)이 비어 있다.
    @Query(
        "select new io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView(e.id, e.transactionId, e.type, e.amount, e.createdAt) " +
            "from LedgerEntryEntity e where e.accountId = :accountId order by e.id desc",
    )
    fun findLatest(
        accountId: Long,
        limit: Limit,
    ): List<LedgerEntryView>

    @Query(
        "select new io.github.thedevjunyoung.ledgerlab.ledger.LedgerEntryView(e.id, e.transactionId, e.type, e.amount, e.createdAt) " +
            "from LedgerEntryEntity e where e.accountId = :accountId and e.id < :beforeId order by e.id desc",
    )
    fun findBefore(
        accountId: Long,
        beforeId: Long,
        limit: Limit,
    ): List<LedgerEntryView>
}
