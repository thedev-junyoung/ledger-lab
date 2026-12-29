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
    fun `지급 뒤 송금, 지급받지 않은 지갑, 같은 계획 재실행이 있어도 통과한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        app().use { c ->
            // 지급받지 않은 사용자 50의 지갑
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 50)")
            // 지급받은 지갑끼리, 그리고 지급받지 않은 지갑으로 송금한다
            for ((source, from, to) in listOf(Triple(1L, 1L, 2L), Triple(2L, 3L, 50L))) {
                val tx =
                    c.long(
                        "INSERT INTO ledger.ledger_transaction (type, source_type, source_id) VALUES ('TRANSFER', 'TRANSFER', $source) RETURNING id",
                    )
                c.runSql(
                    """
                    INSERT INTO ledger.ledger_entry (transaction_id, type, account_id, amount)
                    SELECT $tx, 'TRANSFER', id, CASE owner_user_id WHEN $from THEN -1000 ELSE 1000 END
                    FROM ledger.account WHERE owner_user_id IN ($from, $to)
                    """.trimIndent(),
                )
                c.runSql("UPDATE ledger.account SET balance = balance - 1000 WHERE owner_user_id = $from")
                c.runSql("UPDATE ledger.account SET balance = balance + 1000 WHERE owner_user_id = $to")
            }
        }
        runPrepareScript(PREPARE_SCRIPT, plan)
        assertLedgerConsistent()
        assertTrue(check(plan).any { it.contains("ok") })
    }

    @Test
    fun `계획 값이 잘못됐으면 대조하지 않고 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        // 이벤트 코드는 금지 목록 구간마다 양 끝 문자를 넣는다. 대조 SQL의 목록이 어긋나면 "잘못된 계획" 대신 다른 오류가 난다.
        val badPlans =
            listOf(plan.copy(firstUserId = 1, lastUserId = 0), plan.copy(firstUserId = 0), plan.copy(amount = 0)) +
                INVISIBLE_ONLY_CODES.map { plan.copy(eventCode = it) }
        for (bad in badPlans) {
            val e = assertFailsWith<SQLException> { check(bad) }
            assertTrue(e.message!!.contains("잘못된 계획"), "계획 $bad: ${e.message}")
        }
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
        // 계획 확인(대상 사용자 소유 지갑)과 지급 내역의 소유자 판정이 각각 잡는다
        assertViolation("계획대로 지급되지 않은 대상 2명", "사용자와 지갑 소유자가 다른 지급 내역 2건")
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
    fun `잔액 칸만 바뀐 계좌가 있으면 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        app().use { c -> c.runSql("UPDATE ledger.account SET balance = balance + 1 WHERE owner_user_id = 1") }
        assertViolation("잔액 칸과 원장 합이 다른 계좌 1개")
    }

    @Test
    fun `잔액은 원장과 맞지만 합이 0원이 아닌 거래가 있으면 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        // 한쪽짜리 송금 기록 −1원과 같은 잔액 변경. 잔액 칸과 원장 합은 맞는다.
        app().use { c ->
            val tx =
                c
                    .long(
                        "INSERT INTO ledger.ledger_transaction (type, source_type, source_id) VALUES ('TRANSFER', 'TRANSFER', 1) RETURNING id",
                    )
            c
                .runSql(
                    "INSERT INTO ledger.ledger_entry (transaction_id, type, account_id, amount) SELECT $tx, 'TRANSFER', id, -1 FROM ledger.account WHERE owner_user_id = 1",
                )
            c.runSql("UPDATE ledger.account SET balance = balance - 1 WHERE owner_user_id = 1")
        }
        assertLedgerBalancesMatch()
        assertViolation("합이 0원이 아닌 거래 1건")
    }

    @Test
    fun `지급 내역의 지갑은 맞지만 원장 입금이 다른 지갑으로 갔으면 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan.copy(lastUserId = 4))
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 5), ('USER_WALLET', 6)")
            c
                .runSql(
                    "INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount) SELECT 805, 1, 5, id, $AMOUNT FROM ledger.account WHERE owner_user_id = 5",
                )
            val tx =
                c.long(
                    "INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 805, 1) RETURNING id",
                )
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                SELECT $tx, 'WELCOME_MONEY', 1, id, CASE role WHEN 'EVENT_PAYOUT' THEN -$AMOUNT ELSE $AMOUNT END
                FROM ledger.account WHERE role = 'EVENT_PAYOUT' OR owner_user_id = 6
                """.trimIndent(),
            )
            c.runSql("UPDATE ledger.account SET balance = balance + $AMOUNT WHERE owner_user_id = 6")
            c.runSql("UPDATE ledger.account SET balance = balance - $AMOUNT WHERE role = 'EVENT_PAYOUT'")
        }
        assertViolation("지급 내역의 지갑이 아닌 곳으로 들어간 웰컴머니 1건")
    }

    @Test
    fun `이벤트 지급 계좌에서 웰컴머니가 아닌 유형으로 지갑에 보냈으면 실패한다`() {
        runPrepareScript(PREPARE_SCRIPT, plan)
        // 지급 내역 없이 송금 유형으로 기록한다. 거래 합 0원, 잔액도 원장과 맞는다.
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 77)")
            val tx =
                c
                    .long(
                        "INSERT INTO ledger.ledger_transaction (type, source_type, source_id) VALUES ('TRANSFER', 'TRANSFER', 77) RETURNING id",
                    )
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, account_id, amount)
                SELECT $tx, 'TRANSFER', id, CASE role WHEN 'EVENT_PAYOUT' THEN -$AMOUNT ELSE $AMOUNT END
                FROM ledger.account WHERE role = 'EVENT_PAYOUT' OR owner_user_id = 77
                """.trimIndent(),
            )
            c.runSql("UPDATE ledger.account SET balance = balance + $AMOUNT WHERE owner_user_id = 77")
            c.runSql("UPDATE ledger.account SET balance = balance - $AMOUNT WHERE role = 'EVENT_PAYOUT'")
        }
        assertLedgerConsistent()
        assertViolation("이벤트 지급 계좌의 웰컴머니가 아닌 기록 1건", "이벤트 지급 계좌 잔액이 계획 총액")
    }

    private fun check(plan: Plan): List<String> = runPrepareScript(CHECK_SCRIPT, plan)

    // 위반 메시지에 기대한 문구가 모두 있어야 한다. 판정 하나가 빠지면 그 문구가 사라져 실패한다.
    private fun assertViolation(vararg expected: String) {
        val e = assertFailsWith<SQLException> { check(plan) }
        assertEquals(RAISE_EXCEPTION, e.sqlState, e.message)
        for (text in expected) {
            assertTrue(e.message!!.contains(text), "기대한 위반: $text, 실제: ${e.message}")
        }
    }

    private fun assertLedgerBalancesMatch() {
        assertEquals(
            0,
            count(
                """
                SELECT count(*) FROM ledger.account a
                WHERE a.balance <> (SELECT coalesce(sum(e.amount), 0) FROM ledger.ledger_entry e WHERE e.account_id = a.id)
                """.trimIndent(),
            ),
        )
    }

    companion object {
        private const val AMOUNT = 100_000L
    }
}
