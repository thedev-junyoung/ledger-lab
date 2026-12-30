package io.github.thedevjunyoung.ledgerlab.ledger.domain

import io.github.thedevjunyoung.ledgerlab.ledger.LedgerContractViolation
import io.github.thedevjunyoung.ledgerlab.ledger.MoveCommand
import io.github.thedevjunyoung.ledgerlab.ledger.SourceType
import io.github.thedevjunyoung.ledgerlab.ledger.TransactionType

enum class AccountRole { USER_WALLET, EVENT_PAYOUT }

data class AccountRef(
    val id: Long,
    val role: AccountRole,
)

// 이동 입력의 업무 규칙(설계 02 4.1·4.2절). DB와 JPA를 모른다.
object MovePolicy {
    private data class Rule(
        val sourceType: SourceType,
        val from: AccountRole,
        val to: AccountRole,
        val needsScopeKey: Boolean,
    )

    // 허용표: 1부에서는 거래 유형마다 출처 종류와 계좌 역할이 하나로 정해진다.
    private val rules =
        mapOf(
            TransactionType.TRANSFER to Rule(SourceType.TRANSFER, AccountRole.USER_WALLET, AccountRole.USER_WALLET, needsScopeKey = false),
            TransactionType.WELCOME_MONEY to
                Rule(SourceType.REWARD_PAYOUT, AccountRole.EVENT_PAYOUT, AccountRole.USER_WALLET, needsScopeKey = true),
        )

    // 계좌를 읽기 전에 확인할 수 있는 입력 조건
    fun validateInput(command: MoveCommand) {
        val rule = rules.getValue(command.type)
        require(command.amount > 0) { "금액은 양의 정수여야 한다: ${command.amount}" }
        require(command.fromAccountId != command.toAccountId) { "보내는 계좌와 받는 계좌가 같다: ${command.fromAccountId}" }
        require(command.sourceType == rule.sourceType) { "${command.type} 거래의 출처 종류가 아니다: ${command.sourceType}" }
        require((command.scopeKey != null) == rule.needsScopeKey) { "${command.type} 거래의 범위 키가 맞지 않는다: ${command.scopeKey}" }
    }

    fun validateRoles(
        command: MoveCommand,
        from: AccountRef,
        to: AccountRef,
    ) {
        val rule = rules.getValue(command.type)
        require(from.role == rule.from && to.role == rule.to) {
            "${command.type} 거래에 허용되지 않는 계좌 역할이다: ${from.role} → ${to.role}"
        }
    }

    // 시스템 계좌만 음수 잔액을 허용한다. 호출하는 쪽이 고를 수 없다.
    fun allowsNegative(role: AccountRole): Boolean = role == AccountRole.EVENT_PAYOUT

    private inline fun require(
        condition: Boolean,
        message: () -> String,
    ) {
        if (!condition) throw LedgerContractViolation(message())
    }
}
