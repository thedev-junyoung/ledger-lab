package io.github.thedevjunyoung.ledgerlab.schema

import org.junit.jupiter.api.Test
import java.sql.SQLException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// 웰컴머니 준비 배치(load/prepare/welcome-money.sql)를 앱 계정으로 실행한다.
// 실패한 배치 뒤의 상태는 새 연결로 확인한다.
class WelcomeMoneyPrepareTest : DbTestSupport() {
    @Test
    fun `첫 실행은 대상마다 지급 내역 하나와 합 0원인 거래 하나를 만든다`() {
        assertEquals(Report(created = 5, skipped = 0), prepare("E1", 1, 5, AMOUNT))

        assertEquals(5, count("SELECT count(*) FROM reward.payout"))
        assertEquals(5, count("SELECT count(*) FROM ledger.ledger_transaction WHERE type = 'WELCOME_MONEY'"))
        assertEquals(10, count("SELECT count(*) FROM ledger.ledger_entry"))
        assertEquals(-5 * AMOUNT, count("SELECT balance FROM ledger.account WHERE role = 'EVENT_PAYOUT'"))
        assertPayoutsMatchLedger()
        assertLedgerConsistent()
    }

    @Test
    fun `같은 배치를 다시 실행하면 모두 건너뛰고 아무것도 바꾸지 않는다`() {
        prepare("E1", 1, 5, AMOUNT)
        val before = snapshot()
        assertEquals(Report(created = 0, skipped = 5), prepare("E1", 1, 5, AMOUNT))
        assertEquals(before, snapshot())
    }

    @Test
    fun `대상을 넓혀 다시 실행하면 새 대상만 지급한다`() {
        prepare("E1", 1, 5, AMOUNT)
        assertEquals(Report(created = 2, skipped = 5), prepare("E1", 1, 7, AMOUNT))
        assertEquals(7, count("SELECT count(*) FROM reward.payout"))
        assertPayoutsMatchLedger()
        assertLedgerConsistent()
    }

    @Test
    fun `금액이 다른 기존 지급이 있으면 새 대상까지 포함해 배치 전체를 되돌린다`() {
        prepare("E1", 1, 5, AMOUNT)
        val before = snapshot()
        assertPrepareFails { prepare("E1", 1, 7, AMOUNT + 1) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `원장 기록이 없는 불완전한 기존 지급이 있으면 배치 전체를 되돌린다`() {
        prepare("E1", 1, 5, AMOUNT)
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 6)")
            c.runSql(
                """
                INSERT INTO reward.payout (event_id, user_id, wallet_account_id, amount)
                SELECT 1, 6, id, $AMOUNT FROM ledger.account WHERE owner_user_id = 6
                """.trimIndent(),
            )
        }
        val before = snapshot()
        assertPrepareFails { prepare("E1", 1, 7, AMOUNT) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `지급 내역 없이 원장에만 같은 이벤트 입금이 있으면 배치 전체를 되돌린다`() {
        prepare("E1", 1, 5, AMOUNT)
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 6)")
            val wallet = c.long("SELECT id FROM ledger.account WHERE owner_user_id = 6")
            val tx =
                c.long(
                    """
                    INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key)
                    VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 999, 1) RETURNING id
                    """.trimIndent(),
                )
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                VALUES ($tx, 'WELCOME_MONEY', 1, 1, -$AMOUNT), ($tx, 'WELCOME_MONEY', 1, $wallet, $AMOUNT)
                """.trimIndent(),
            )
        }
        val before = snapshot()
        assertPrepareFails { prepare("E1", 1, 6, AMOUNT) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `기존 거래에 기록이 덧붙었거나 출금 계좌가 다르면 배치 전체를 되돌린다`() {
        prepare("E1", 1, 2, AMOUNT)
        // 사용자 1의 웰컴머니 거래에 세 번째 기록을 덧붙인다
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 99)")
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                SELECT t.id, 'WELCOME_MONEY', t.scope_key, (SELECT id FROM ledger.account WHERE owner_user_id = 99), 1
                FROM ledger.ledger_transaction t JOIN reward.payout p ON p.id = t.source_id WHERE p.user_id = 1
                """.trimIndent(),
            )
        }
        var before = snapshot()
        assertPrepareFails { prepare("E1", 1, 3, AMOUNT) }
        assertEquals(before, snapshot())

        // 사용자 4: 지급 내역과 원장은 있지만 출금이 이벤트 지급 계좌가 아니라 다른 지갑에서 나갔다
        resetData()
        prepare("E1", 1, 2, AMOUNT)
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 4), ('USER_WALLET', 98)")
            c.runSql(
                """
                INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount)
                SELECT 900, 1, 4, id, $AMOUNT FROM ledger.account WHERE owner_user_id = 4
                """.trimIndent(),
            )
            val tx =
                c.long(
                    "INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 900, 1) RETURNING id",
                )
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                SELECT $tx, 'WELCOME_MONEY', 1, id, CASE owner_user_id WHEN 98 THEN -$AMOUNT ELSE $AMOUNT END
                FROM ledger.account WHERE owner_user_id IN (4, 98)
                """.trimIndent(),
            )
        }
        before = snapshot()
        assertPrepareFails { prepare("E1", 1, 4, AMOUNT) }
        assertEquals(before, snapshot())
    }

    // 동일성 판정의 조건마다, 그 조건 하나만 어긋난 기존 지급으로 재실행하면 전체가 되돌아가야 한다.
    @Test
    fun `기존 지급 내역의 금액만 다르면 배치 전체를 되돌린다`() {
        assertRollbackWithExistingPayout(payoutAmount = AMOUNT + 1)
    }

    @Test
    fun `기존 지급 내역의 지갑만 계획 지갑과 다르면 배치 전체를 되돌린다`() {
        assertRollbackWithExistingPayout(payoutWalletOwner = 9)
    }

    @Test
    fun `기존 원장 입금만 다른 지갑으로 갔으면 배치 전체를 되돌린다`() {
        assertRollbackWithExistingPayout(creditWalletOwner = 9)
    }

    // 사용자 3의 기존 지급을 직접 쓴다. 기본값은 계획과 같은 정상 지급이고, 인자 하나만 바꿔 어긋나게 한다.
    private fun assertRollbackWithExistingPayout(
        payoutAmount: Long = AMOUNT,
        payoutWalletOwner: Long = 3,
        creditWalletOwner: Long = 3,
    ) {
        prepare("E1", 1, 2, AMOUNT)
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 3), ('USER_WALLET', 9)")
            c.runSql(
                """
                INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount)
                SELECT 950, 1, 3, id, $payoutAmount FROM ledger.account WHERE owner_user_id = $payoutWalletOwner
                """.trimIndent(),
            )
            val tx =
                c.long(
                    "INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 950, 1) RETURNING id",
                )
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                SELECT $tx, 'WELCOME_MONEY', 1, id, CASE role WHEN 'EVENT_PAYOUT' THEN -$AMOUNT ELSE $AMOUNT END
                FROM ledger.account WHERE role = 'EVENT_PAYOUT' OR owner_user_id = $creditWalletOwner
                """.trimIndent(),
            )
        }
        val before = snapshot()
        assertPrepareFails { prepare("E1", 1, 3, AMOUNT) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `지급 내역의 지갑이 대상 사용자의 지갑이 아니면 배치 전체를 되돌린다`() {
        prepare("E1", 1, 1, AMOUNT)
        // 사용자 2의 지급 내역과 원장이 함께 사용자 1의 지갑을 가리킨다. 다른 이벤트로 써야 원장 입금 제한에 걸리지 않는다.
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 2)")
            c.runSql("INSERT INTO reward.event (code) VALUES ('E9')")
            c.runSql("INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount) VALUES (901, 2, 2, 2, $AMOUNT)")
            val tx =
                c.long(
                    "INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 901, 2) RETURNING id",
                )
            c.runSql(
                "INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount) VALUES ($tx, 'WELCOME_MONEY', 2, 1, -$AMOUNT), ($tx, 'WELCOME_MONEY', 2, 2, $AMOUNT)",
            )
        }
        val before = snapshot()
        assertPrepareFails { prepare("E9", 1, 2, AMOUNT) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `다른 이벤트에서는 같은 사용자에게 다시 지급한다`() {
        prepare("E1", 1, 5, AMOUNT)
        assertEquals(Report(created = 5, skipped = 0), prepare("E2", 1, 5, AMOUNT))
        assertEquals(2 * AMOUNT, count("SELECT balance FROM ledger.account WHERE owner_user_id = 1"))
        assertPayoutsMatchLedger()
        assertLedgerConsistent()
    }

    @Test
    fun `이벤트 코드에 보이는 문자가 없으면 아무것도 만들지 않는다`() {
        val before = snapshot()
        for (code in listOf(
            "",
            " ",
            "\t",
            "\u00A0",
            "\u200B",
            "\uFEFF",
            "\u2060",
            "\u3000",
            "\u00A0\u200B",
            "\u3164",
            "\u2066",
            "\u00AD",
            "\u0001",
            "\uFE0F",
            "\u115F",
            "\uDB40\uDD00",
            "\u034F",
        )) {
            assertPrepareFails { prepare(code, 1, 5, AMOUNT) }
        }
        assertEquals(before, snapshot())
    }

    @Test
    fun `같은 배치를 동시에 실행하면 하나만 지급하고 나머지는 건너뛴다`() {
        val reports = runConcurrently({ prepare("E1", 1, 5, AMOUNT) }, { prepare("E1", 1, 5, AMOUNT) })
        assertEquals(setOf(Report(5, 0), Report(0, 5)), reports.map { it.getOrThrow() }.toSet())
        assertEquals(5, count("SELECT count(*) FROM reward.payout"))
        assertPayoutsMatchLedger()
        assertLedgerConsistent()
    }

    @Test
    fun `금액이 다른 배치를 동시에 실행하면 하나만 반영되고 다른 하나는 전체가 되돌아간다`() {
        val results = runConcurrently({ prepare("E1", 1, 5, AMOUNT) }, { prepare("E1", 1, 5, AMOUNT + 1) })
        assertEquals(1, results.count { it.isSuccess })
        val failure = results.single { it.isFailure }.exceptionOrNull()
        assertTrue(failure is SQLException && failure.sqlState == RAISE_EXCEPTION, "실패 원인: $failure")
        assertEquals(5, count("SELECT count(*) FROM reward.payout"))
        assertEquals(1, count("SELECT count(DISTINCT amount) FROM reward.payout"))
        assertPayoutsMatchLedger()
        assertLedgerConsistent()
    }

    // 준비 배치가 쓰는 잠금을 먼저 잡아 두 배치가 모두 기다리게 한 뒤 놓는다. 두 배치가 실제로 겹친다.
    // 실패해도 잠금 연결과 작업 스레드를 반드시 정리한다. 남겨 두면 다음 테스트가 같은 잠금을 기다린다.
    private fun runConcurrently(vararg tasks: () -> Report): List<Result<Report>> {
        val executor = Executors.newFixedThreadPool(tasks.size)
        try {
            val futures =
                owner().use { holder ->
                    holder.autoCommit = false
                    holder.runSql("SELECT pg_advisory_xact_lock(hashtext('ledger-lab:prepare:welcome-money'))")
                    val submitted = tasks.map { task -> executor.submit(Callable { runCatching { task() } }) }
                    try {
                        awaitAdvisoryWaiters(tasks.size, submitted)
                    } finally {
                        holder.rollback()
                    }
                    submitted
                }
            return futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    // 배치가 잠금을 기다리지 않고 먼저 끝났으면 그 결과를 실패 메시지에 담는다.
    private fun awaitAdvisoryWaiters(
        expected: Int,
        futures: List<Future<Result<Report>>>,
    ) {
        repeat(200) {
            val waiting = owner().use { it.long("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted") }
            if (waiting >= expected) return
            Thread.sleep(50)
        }
        val finishedEarly = futures.filter { it.isDone }.map { it.get() }
        error("준비 배치가 잠금을 기다리지 않았다. 먼저 끝난 배치: $finishedEarly")
    }

    private fun prepare(
        eventCode: String,
        firstUserId: Long,
        lastUserId: Long,
        amount: Long,
    ): Report {
        val line =
            runPrepareScript(PREPARE_SCRIPT, Plan(eventCode, firstUserId, lastUserId, amount)).single { it.startsWith("welcome-money:") }
        val created = Regex("created=(\\d+)").find(line)!!.groupValues[1].toInt()
        val skipped = Regex("skipped=(\\d+)").find(line)!!.groupValues[1].toInt()
        return Report(created, skipped)
    }

    private fun assertPrepareFails(block: () -> Unit) {
        val e = assertFailsWith<SQLException> { block() }
        assertEquals(RAISE_EXCEPTION, e.sqlState, e.message)
    }

    // 지급 내역의 지갑이 그 사용자의 지갑이고, 원장 거래가 하나이며, 이벤트 계좌 −금액과 지급 내역 지갑 +금액 두 기록뿐이다.
    private fun assertPayoutsMatchLedger() {
        assertEquals(
            0,
            count(
                """
                SELECT count(*) FROM reward.payout p
                WHERE NOT EXISTS (SELECT FROM ledger.account w WHERE w.id = p.wallet_account_id AND w.owner_user_id = p.user_id)
                   OR NOT EXISTS (
                    SELECT FROM ledger.ledger_transaction t
                    WHERE t.source_type = 'REWARD_PAYOUT' AND t.source_id = p.id AND t.scope_key = p.event_id
                      AND (SELECT count(*) FROM ledger.ledger_entry e WHERE e.transaction_id = t.id) = 2
                      AND EXISTS (SELECT FROM ledger.ledger_entry e
                                  WHERE e.transaction_id = t.id AND e.account_id = p.wallet_account_id AND e.amount = p.amount)
                      AND EXISTS (SELECT FROM ledger.ledger_entry e JOIN ledger.account a ON a.id = e.account_id
                                  WHERE e.transaction_id = t.id AND a.role = 'EVENT_PAYOUT' AND e.amount = -p.amount)
                )
                """.trimIndent(),
            ),
            "원장과 맞지 않는 지급 내역이 있다",
        )
        assertEquals(
            0,
            count(
                """
                SELECT count(*) FROM ledger.ledger_transaction t
                WHERE t.type = 'WELCOME_MONEY'
                  AND NOT EXISTS (SELECT FROM reward.payout p WHERE p.id = t.source_id AND p.event_id = t.scope_key)
                """.trimIndent(),
            ),
            "지급 내역이 없는 웰컴머니 거래가 있다",
        )
    }

    data class Report(
        val created: Int,
        val skipped: Int,
    )

    companion object {
        private const val AMOUNT = 100_000L
    }
}
