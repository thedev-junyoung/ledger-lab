package io.github.thedevjunyoung.ledgerlab.ledger.domain

import io.github.thedevjunyoung.ledgerlab.ledger.LedgerContractViolation
import io.github.thedevjunyoung.ledgerlab.ledger.MoveCommand
import io.github.thedevjunyoung.ledgerlab.ledger.SourceType
import io.github.thedevjunyoung.ledgerlab.ledger.TransactionType
import org.junit.jupiter.api.Test
import kotlin.reflect.full.primaryConstructor
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// DB 없이 이동 입력 규칙을 본다(설계 02 4.1·4.2절). 실패 방식마다 대표 사례 하나.
class MovePolicyTest {
    @Test
    fun `허용표와 입력 검증`() {
        val wallet = AccountRole.USER_WALLET
        val system = AccountRole.EVENT_PAYOUT
        val transfer = MoveCommand(1, 2, 1_000, TransactionType.TRANSFER, SourceType.TRANSFER, sourceId = 100)
        val welcome = MoveCommand(1, 2, 1_000, TransactionType.WELCOME_MONEY, SourceType.REWARD_PAYOUT, sourceId = 100, scopeKey = 7)
        val cases =
            listOf(
                Case("송금: 지갑 → 지갑", transfer, wallet, wallet, ok = true),
                Case("웰컴머니: 지급 계좌 → 지갑", welcome, system, wallet, ok = true),
                Case("유형과 출처 종류가 어긋남", transfer.copy(sourceType = SourceType.REWARD_PAYOUT), wallet, wallet, ok = false),
                Case("허용표 밖 계좌 역할", transfer, system, wallet, ok = false),
                Case("0원", transfer.copy(amount = 0), wallet, wallet, ok = false),
                Case("같은 계좌", transfer.copy(toAccountId = 1), wallet, wallet, ok = false),
                Case("웰컴머니인데 범위 키 없음", welcome.copy(scopeKey = null), system, wallet, ok = false),
                Case("송금인데 범위 키 있음", transfer.copy(scopeKey = 7), wallet, wallet, ok = false),
            )
        for (case in cases) {
            val check = {
                MovePolicy.validateInput(case.command)
                MovePolicy.validateRoles(case.command, AccountRef(1, case.from), AccountRef(2, case.to))
            }
            if (case.ok) check() else assertFailsWith<LedgerContractViolation>(case.name) { check() }
        }
    }

    @Test
    fun `음수 잔액은 시스템 계좌만 허용하고 호출하는 쪽은 고를 수 없다`() {
        assertEquals(
            mapOf(AccountRole.USER_WALLET to false, AccountRole.EVENT_PAYOUT to true),
            AccountRole.entries.associateWith(MovePolicy::allowsNegative),
        )
        // 공개 입력에 음수 허용을 고르는 칸이 없다(설계 02 4.1절). 입력 칸이 늘면 이 목록을 손으로 고친다.
        assertEquals(
            listOf("fromAccountId", "toAccountId", "amount", "type", "sourceType", "sourceId", "scopeKey"),
            MoveCommand::class.primaryConstructor!!.parameters.map { it.name },
        )
    }

    private data class Case(
        val name: String,
        val command: MoveCommand,
        val from: AccountRole,
        val to: AccountRole,
        val ok: Boolean,
    )
}
