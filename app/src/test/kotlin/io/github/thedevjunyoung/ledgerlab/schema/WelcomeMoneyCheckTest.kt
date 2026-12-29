package io.github.thedevjunyoung.ledgerlab.schema

import org.junit.jupiter.api.Test
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// 웰컴머니 지급 대조(load/prepare/welcome-money-check.sql). 계획대로 지급했으면 통과하고,
// DB 제약을 통과한 우회(허위 이벤트, 함께 맞바뀐 지갑, 계획 밖 지급)는 위반으로 끝나야 한다.
class WelcomeMoneyCheckTest : DbTestSupport() {
    private val plan = Plan("welcome-2026", 1, 5, AMOUNT)

    @Test
    fun `계획대로 지급했으면 통과한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        assertTrue(check(plan).any { it.contains("ok") })
    }

    @Test
    fun `지급 전이면 계획대로 지급되지 않은 대상으로 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan.copy(lastUserId = 3))
        assertViolation("계획대로 지급되지 않은 대상 2명")
    }

    @Test
    fun `이벤트 코드를 잘못 적어 다른 이벤트로 다시 지급했으면 계획 밖 지급으로 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        runPrepareScript(PREPARE_SCRIPT, plan.copy(eventCode = "welcome2026"))
        assertViolation("계획 밖 지급 내역 5건")
    }

    @Test
    fun `같은 이벤트에서 범위를 나눠 금액을 다르게 지급했으면 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan.copy(lastUserId = 4))
        runPrepareScript(PREPARE_SCRIPT, plan.copy(firstUserId = 5, amount = AMOUNT * 10))
        assertViolation("계획대로 지급되지 않은 대상 1명")
    }

    @Test
    fun `지급 내역과 원장이 함께 다른 사용자의 지갑을 가리키면 실패한다`() {
        // 사용자 1·2의 지갑을 맞바꿔 지급한다. 지급 내역과 원장은 서로 맞고 DB 제약도 통과한다.
        runPrepareScript(PREPARE_SCRIPT, plan.copy(firstUserId = 3))
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 1), ('USER_WALLET', 2)")
            for ((user, otherUser) in listOf(1L to 2L, 2L to 1L)) {
                val payoutId = 800 + user
                c.runSql(
                    """
                    INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount)
                    SELECT $payoutId, 1, $user, id, $AMOUNT FROM ledger.account WHERE owner_user_id = $otherUser
                    """.trimIndent(),
                )
                val tx =
                    c.long(
                        "INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', $payoutId, 1) RETURNING id",
                    )
                c.runSql(
                    """
                    INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                    SELECT $tx, 'WELCOME_MONEY', 1, id, CASE role WHEN 'EVENT_PAYOUT' THEN -$AMOUNT ELSE $AMOUNT END
                    FROM ledger.account WHERE role = 'EVENT_PAYOUT' OR owner_user_id = $otherUser
                    """.trimIndent(),
                )
                c.runSql("UPDATE ledger.account SET balance = balance + $AMOUNT WHERE owner_user_id = $otherUser")
                c.runSql("UPDATE ledger.account SET balance = balance - $AMOUNT WHERE role = 'EVENT_PAYOUT'")
            }
        }
        assertLedgerConsistent()
        assertViolation("사용자와 지갑 소유자가 다른 지급 내역 2건")
    }

    @Test
    fun `허위 이벤트로 원장에만 쓴 웰컴머니는 지급 내역 없는 거래로 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        app().use { c ->
            val tx =
                c.long(
                    "INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 999, 99) RETURNING id",
                )
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                SELECT $tx, 'WELCOME_MONEY', 99, id, CASE role WHEN 'EVENT_PAYOUT' THEN -$AMOUNT ELSE $AMOUNT END
                FROM ledger.account WHERE role = 'EVENT_PAYOUT' OR owner_user_id = 1
                """.trimIndent(),
            )
        }
        assertViolation("지급 내역 없는 웰컴머니 거래 1건")
    }

    @Test
    fun `잔액 칸만 바뀌었거나 합이 0원이 아닌 거래가 있으면 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        app().use { c -> c.runSql("UPDATE ledger.account SET balance = balance + 1 WHERE owner_user_id = 1") }
        assertViolation("잔액 칸과 원장 합이 다른 계좌 1개")
    }

    private fun check(plan: Plan): List<String> = runPrepareScript(CHECK_SCRIPT, plan)

    private fun assertViolation(expected: String) {
        val e = assertFailsWith<SQLException> { check(plan) }
        assertEquals(RAISE_EXCEPTION, e.sqlState, e.message)
        assertTrue(e.message!!.contains(expected), "기대한 위반: $expected, 실제: ${e.message}")
    }

    companion object {
        private const val AMOUNT = 100_000L
    }
}
