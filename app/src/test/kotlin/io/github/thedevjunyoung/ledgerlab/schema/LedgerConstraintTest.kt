package io.github.thedevjunyoung.ledgerlab.schema

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.sql.Connection
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull

// 원장과 지급 내역의 DB 제약. 앱 계정으로 직접 SQL을 써서 우회를 시도하고, 잠금 없이 동시에 실행한다.
// DB가 막지 못하는 우회(허위 이벤트, 중복 없는 수취인 교체)는 외부 대조로 잡는다는 것을 테스트로 남긴다.
class LedgerConstraintTest : DbTestSupport() {
    @BeforeEach
    fun seedAccounts() {
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role) VALUES ('EVENT_PAYOUT')") // 계좌 1
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 100)") // 계좌 2
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 101)") // 계좌 3
            c.runSql("INSERT INTO reward.event (code) VALUES ('E1'), ('E2')") // 이벤트 1, 2
        }
    }

    @Test
    fun `정상 지급은 거래 합 0원이고 잔액 칸이 원장 합계와 같다`() {
        assertNull(runInTransaction(app()) { pay(payoutId = 1, eventId = E1, userId = U100, wallet = W100) })
        assertEquals(AMOUNT, count("SELECT balance FROM ledger.account WHERE id = $W100"))
        assertEquals(-AMOUNT, count("SELECT balance FROM ledger.account WHERE id = $EVENT_ACCOUNT"))
        assertLedgerConsistent()
    }

    @Test
    fun `같은 지급 ID를 원장 출처로 다시 쓰면 거부한다`() {
        assertNull(runInTransaction(app()) { pay(payoutId = 1, eventId = E1, userId = U100, wallet = W100) })
        assertRejected(UNIQUE_VIOLATION) { pay(payoutId = 1, eventId = E2, userId = U100, wallet = W100, writePayout = false) }
    }

    @Test
    fun `같은 이벤트와 사용자에 지급 ID만 바꾼 지급 내역은 원장 없이도 거부한다`() {
        // 원장까지 쓰면 원장 입금 제한이 먼저 거부해 지급 내역 제약을 검증하지 못한다. 지급 내역만 쓴다.
        val insertPayout = { id: Long ->
            "INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount) VALUES ($id, $E1, $U100, $W100, $AMOUNT)"
        }
        assertNull(runInTransaction(app()) { runSql(insertPayout(1)) })
        assertRejected(UNIQUE_VIOLATION) { runSql(insertPayout(2)) }
    }

    @Test
    fun `지급 내역 없이 원장에만 새 지급 ID로 같은 이벤트 입금을 쓰면 거부한다`() {
        assertNull(runInTransaction(app()) { pay(payoutId = 1, eventId = E1, userId = U100, wallet = W100) })
        assertRejected(UNIQUE_VIOLATION) { pay(payoutId = 2, eventId = E1, userId = U100, wallet = W100, writePayout = false) }
    }

    @Test
    fun `수취인을 바꿔 같은 지갑이 같은 이벤트에서 두 번 받으면 거부한다`() {
        assertNull(runInTransaction(app()) { pay(payoutId = 1, eventId = E1, userId = U100, wallet = W100) })
        // U101의 지급 내역인데 입금은 U100 지갑으로
        assertRejected(UNIQUE_VIOLATION) { pay(payoutId = 2, eventId = E1, userId = U101, wallet = W100) }
    }

    @Test
    fun `다른 이벤트의 지급은 허용한다`() {
        assertNull(runInTransaction(app()) { pay(payoutId = 1, eventId = E1, userId = U100, wallet = W100) })
        assertNull(runInTransaction(app()) { pay(payoutId = 2, eventId = E2, userId = U100, wallet = W100) })
        assertEquals(2 * AMOUNT, count("SELECT balance FROM ledger.account WHERE id = $W100"))
        assertLedgerConsistent()
    }

    @Test
    fun `DB만으로 막지 못하는 우회 - 허위 이벤트와 중복 없는 수취인 교체는 외부 대조로 잡는다`() {
        // 존재하지 않는 이벤트 99를 범위 키로 적은 원장 입금. 원장은 이벤트를 모르므로 통과한다.
        assertNull(runInTransaction(app()) { pay(payoutId = 1, eventId = 99, userId = U100, wallet = W100, writePayout = false) })
        // U101 몫(지급 내역은 U101·지갑 3)을 아직 E1을 받지 않은 U100 지갑에 입금. 중복이 아니라 통과한다.
        assertNull(
            runInTransaction(app()) {
                runSql(
                    "INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount) VALUES (2, $E1, $U101, $W101, $AMOUNT)",
                )
                pay(payoutId = 2, eventId = E1, userId = U101, wallet = W100, writePayout = false)
            },
        )
        // 외부 대조: 지급 내역이 없는 웰컴머니 거래와, 지급 내역의 지갑과 다른 계좌로 들어간 입금이 1건씩 보인다.
        assertEquals(
            1,
            count(
                """
                SELECT count(*) FROM ledger.ledger_transaction t
                WHERE t.type = 'WELCOME_MONEY'
                  AND NOT EXISTS (SELECT FROM reward.payout p WHERE p.id = t.source_id AND p.event_id = t.scope_key)
                """.trimIndent(),
            ),
        )
        assertEquals(
            1,
            count(
                """
                SELECT count(*) FROM reward.payout p
                JOIN ledger.ledger_transaction t ON t.source_type = 'REWARD_PAYOUT' AND t.source_id = p.id
                JOIN ledger.ledger_entry e ON e.transaction_id = t.id AND e.amount > 0
                WHERE e.account_id <> p.wallet_account_id
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `범위 키와 기록 유형으로 우회할 수 없다`() {
        // 웰컴머니 거래에 범위 키가 없다
        assertRejected(CHECK_VIOLATION) {
            runSql("INSERT INTO ledger.ledger_transaction (type, source_type, source_id) VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 9)")
        }
        // 기록의 범위 키가 거래와 다르다
        assertRejected(FOREIGN_KEY_VIOLATION) { pay(payoutId = 9, eventId = E1, userId = U100, wallet = W100, entryScope = E2) }
        // 웰컴머니 거래에 송금 유형 기록을 붙인다
        assertRejected(FOREIGN_KEY_VIOLATION) { pay(payoutId = 9, eventId = E1, userId = U100, wallet = W100, creditType = "TRANSFER") }
        // 웰컴머니 기록인데 범위 키가 없다
        assertRejected(CHECK_VIOLATION) { pay(payoutId = 9, eventId = E1, userId = U100, wallet = W100, entryScope = null) }
        // 유형과 출처 종류가 맞지 않는다
        assertRejected(CHECK_VIOLATION) {
            runSql(
                "INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('WELCOME_MONEY', 'TRANSFER', 9, 1)",
            )
        }
        // 0원 기록
        assertRejected(CHECK_VIOLATION) { pay(payoutId = 9, eventId = E1, userId = U100, wallet = W100, amount = 0) }
        // 빈 이벤트 코드
        assertRejected(CHECK_VIOLATION) { runSql("INSERT INTO reward.event (code) VALUES (' ')") }
    }

    @Test
    fun `보이는 문자가 없는 이벤트 코드는 준비 SQL을 거치지 않아도 DB가 거부한다`() {
        for (code in INVISIBLE_ONLY_CODES.filter { it.isNotEmpty() }) {
            assertRejected(CHECK_VIOLATION) {
                prepareStatement("INSERT INTO reward.event (code) VALUES (?)").use {
                    it.setString(1, code)
                    it.execute()
                }
            }
        }
        assertNull(runInTransaction(app()) { runSql("INSERT INTO reward.event (code) VALUES ('가입축하-2026')") })
    }

    @Test
    fun `이벤트 코드 금지 목록은 DB CHECK와 준비·대조 SQL에서 같다`() {
        val pattern = Regex("""regexp_replace\([a-z_]+, ('\[\[:space:][^']*'), '', 'g'\)""")
        val sources =
            mapOf(
                "V1" to File("src/main/resources/db/migration/V1__create_ledger_transfer_reward.sql").readText(),
                "준비 SQL" to PREPARE_SCRIPT,
                "대조 SQL" to CHECK_SCRIPT,
            )
        val lists =
            sources.mapValues { (name, text) ->
                pattern
                    .findAll(text)
                    .map { it.groupValues[1] }
                    .toList()
                    .also { check(it.isNotEmpty()) { "$name: 금지 목록이 없다" } }
            }
        assertEquals(
            1,
            lists.values
                .flatten()
                .toSet()
                .size,
            "금지 목록이 다르다: $lists",
        )
    }

    @Test
    fun `송금에는 웰컴머니 입금 제한이 걸리지 않고, 출처와 계좌 중복은 막는다`() {
        assertNull(runInTransaction(app()) { transfer(transferId = 1) })
        assertNull(runInTransaction(app()) { transfer(transferId = 2) })
        assertLedgerConsistent()
        assertRejected(UNIQUE_VIOLATION) { transfer(transferId = 1) }
        // 송금 거래에 범위 키를 붙일 수 없다
        assertRejected(CHECK_VIOLATION) {
            runSql("INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key) VALUES ('TRANSFER', 'TRANSFER', 9, 1)")
        }
        // 한 거래에 같은 계좌 기록 두 개
        assertRejected(UNIQUE_VIOLATION) {
            val tx =
                long("INSERT INTO ledger.ledger_transaction (type, source_type, source_id) VALUES ('TRANSFER', 'TRANSFER', 9) RETURNING id")
            runSql(
                "INSERT INTO ledger.ledger_entry (transaction_id, type, account_id, amount) VALUES ($tx, 'TRANSFER', $W100, -1), ($tx, 'TRANSFER', $W100, 1)",
            )
        }
    }

    @Test
    fun `잠금 없이 같은 이벤트와 지갑에 동시에 지급하면 하나만 반영된다`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val second =
                app().use { first ->
                    first.autoCommit = false
                    first.pay(payoutId = 20, eventId = E1, userId = U101, wallet = W101, writePayout = false)
                    val second =
                        executor.submit<String?> {
                            runInTransaction(app()) { pay(payoutId = 21, eventId = E1, userId = U101, wallet = W101, writePayout = false) }
                        }
                    try {
                        awaitLockWaiter(second)
                        first.commit()
                    } finally {
                        if (!first.isClosed && !first.autoCommit) first.rollback()
                    }
                    second
                }
            assertEquals(UNIQUE_VIOLATION, second.get(30, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
        assertEquals(1, count("SELECT count(*) FROM ledger.ledger_transaction WHERE scope_key = $E1"))
        assertEquals(AMOUNT, count("SELECT balance FROM ledger.account WHERE id = $W101"))
        assertLedgerConsistent()
    }

    // 두 번째 트랜잭션이 첫 번째의 커밋을 기다리는 상태가 될 때까지 본다.
    private fun awaitLockWaiter(second: Future<String?>) {
        repeat(100) {
            val waiting = owner().use { it.long("SELECT count(*) FROM pg_locks WHERE NOT granted") }
            if (waiting > 0) return
            Thread.sleep(50)
        }
        val early = if (second.isDone) second.get() else "아직 실행 중"
        error("두 번째 트랜잭션이 잠금을 기다리지 않았다. 두 번째 결과: $early")
    }

    // 지급 내역(선택), 원장 거래, 양쪽 기록, 잔액을 한 트랜잭션에 쓴다.
    private fun Connection.pay(
        payoutId: Long,
        eventId: Long,
        userId: Long,
        wallet: Long,
        writePayout: Boolean = true,
        entryScope: Long? = eventId,
        creditType: String = "WELCOME_MONEY",
        amount: Long = AMOUNT,
    ) {
        if (writePayout) {
            runSql(
                "INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount) VALUES ($payoutId, $eventId, $userId, $wallet, $amount)",
            )
        }
        val tx =
            long(
                """
                INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key)
                VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', $payoutId, $eventId) RETURNING id
                """.trimIndent(),
            )
        val creditScope = if (creditType == "WELCOME_MONEY") entryScope?.toString() ?: "NULL" else "NULL"
        runSql(
            """
            INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
            VALUES ($tx, 'WELCOME_MONEY', ${entryScope ?: "NULL"}, $EVENT_ACCOUNT, ${-amount}),
                   ($tx, '$creditType', $creditScope, $wallet, $amount)
            """.trimIndent(),
        )
        runSql("UPDATE ledger.account SET balance = balance + $amount WHERE id = $wallet")
        runSql("UPDATE ledger.account SET balance = balance - $amount WHERE id = $EVENT_ACCOUNT")
    }

    // 지급받은 U100이 U101에게 1원을 보낸다. 송금 기록과 원장을 한 트랜잭션에 쓴다.
    private fun Connection.transfer(transferId: Long) {
        runSql(
            "INSERT INTO transfer.transfer (id, from_account_id, to_account_id, amount, result) VALUES ($transferId, $W100, $W101, 1, 'COMPLETED')",
        )
        val tx =
            long(
                "INSERT INTO ledger.ledger_transaction (type, source_type, source_id) VALUES ('TRANSFER', 'TRANSFER', $transferId) RETURNING id",
            )
        runSql(
            "INSERT INTO ledger.ledger_entry (transaction_id, type, account_id, amount) VALUES ($tx, 'TRANSFER', $W100, -1), ($tx, 'TRANSFER', $W101, 1)",
        )
        runSql("UPDATE ledger.account SET balance = balance - 1 WHERE id = $W100")
        runSql("UPDATE ledger.account SET balance = balance + 1 WHERE id = $W101")
    }

    companion object {
        private const val EVENT_ACCOUNT = 1L
        private const val W100 = 2L
        private const val W101 = 3L
        private const val U100 = 100L
        private const val U101 = 101L
        private const val E1 = 1L
        private const val E2 = 2L
        private const val AMOUNT = 100_000L
    }
}
