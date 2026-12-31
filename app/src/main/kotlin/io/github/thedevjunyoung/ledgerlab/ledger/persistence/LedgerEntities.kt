package io.github.thedevjunyoung.ledgerlab.ledger.persistence

import io.github.thedevjunyoung.ledgerlab.ledger.SourceType
import io.github.thedevjunyoung.ledgerlab.ledger.TransactionType
import io.github.thedevjunyoung.ledgerlab.ledger.policy.AccountRole
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable
import java.time.OffsetDateTime

// 계좌는 읽기만 한다. 잔액 칸은 변경 감지로 쓰지 않고 JpaBalanceStore의 UPDATE 문으로만 바꾼다(docs/conventions/kotlin-jpa.md 3절).
@Entity
@Immutable
@Table(schema = "ledger", name = "account")
class AccountEntity(
    @Id val id: Long,
    @Enumerated(EnumType.STRING) val role: AccountRole,
    val ownerUserId: Long?,
    val balance: Long,
    val createdAt: OffsetDateTime,
)

// 원장 거래와 기록은 추가만 한다. 생성 시각은 DB 기본값을 쓴다.
@Entity
@Table(schema = "ledger", name = "ledger_transaction")
class LedgerTransactionEntity(
    @Enumerated(EnumType.STRING) val type: TransactionType,
    @Enumerated(EnumType.STRING) val sourceType: SourceType,
    val sourceId: Long,
    val scopeKey: Long?,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null

    @Column(insertable = false, updatable = false)
    val createdAt: OffsetDateTime? = null
}

@Entity
@Table(schema = "ledger", name = "ledger_entry")
class LedgerEntryEntity(
    val transactionId: Long,
    @Enumerated(EnumType.STRING) val type: TransactionType,
    val scopeKey: Long?,
    val accountId: Long,
    // 부호 있는 금액. 입금 +, 출금 −
    val amount: Long,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null

    @Column(insertable = false, updatable = false)
    val createdAt: OffsetDateTime? = null
}
