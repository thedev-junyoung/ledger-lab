package io.github.thedevjunyoung.ledgerlab.schema

import io.github.thedevjunyoung.ledgerlab.DbAccounts
import io.github.thedevjunyoung.ledgerlab.TestcontainersConfiguration
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.testcontainers.postgresql.PostgreSQLContainer
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties
import kotlin.test.assertEquals
import kotlin.test.fail

// 스키마 검증 테스트의 공통 도구. 앱 계정과 소유 계정으로 각각 새 연결을 연다.
// 실패한 트랜잭션 뒤의 확인은 항상 새 연결로 한다. 같은 연결에서 읽으면 되돌린 상태를 보지 못할 수 있다.
@Import(TestcontainersConfiguration::class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
abstract class DbTestSupport {
    @Autowired
    lateinit var postgres: PostgreSQLContainer

    // 테스트가 잠금을 놓지 못하고 실패해도 다른 테스트가 끝없이 기다리지 않게 대기 시간에 상한을 둔다.
    fun connect(account: String): Connection =
        DriverManager.getConnection(
            postgres.jdbcUrl,
            Properties().apply {
                setProperty("user", account)
                setProperty("password", account)
                setProperty("options", "-c lock_timeout=10s -c statement_timeout=30s")
            },
        )

    fun app(): Connection = connect(DbAccounts.APP)

    fun owner(): Connection = connect(DbAccounts.OWNER)

    // 원장 트리거는 행 단위 UPDATE·DELETE만 막는다. 실험 초기화는 소유 계정의 TRUNCATE로 한다.
    @BeforeEach
    fun resetData() {
        owner().use {
            it.runSql(
                """
                TRUNCATE ledger.ledger_entry, ledger.ledger_transaction, ledger.account,
                         transfer.transfer, reward.payout, reward.event RESTART IDENTITY
                """.trimIndent(),
            )
        }
    }

    fun Connection.runSql(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    fun Connection.long(sql: String): Long =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                check(rs.next()) { "결과 행이 없다: $sql" }
                rs.getLong(1)
            }
        }

    fun Connection.text(sql: String): String =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                check(rs.next()) { "결과 행이 없다: $sql" }
                rs.getString(1)
            }
        }

    // 새 연결로 읽는다.
    fun count(sql: String): Long = app().use { it.long(sql) }

    fun snapshot(): Map<String, Long> =
        app().use { c ->
            mapOf(
                "account" to c.long("SELECT count(*) FROM ledger.account"),
                "event" to c.long("SELECT count(*) FROM reward.event"),
                "payout" to c.long("SELECT count(*) FROM reward.payout"),
                "transaction" to c.long("SELECT count(*) FROM ledger.ledger_transaction"),
                "entry" to c.long("SELECT count(*) FROM ledger.ledger_entry"),
                "balanceSum" to c.long("SELECT coalesce(sum(balance), 0) FROM ledger.account"),
                "balanceAbs" to c.long("SELECT coalesce(sum(abs(balance)), 0) FROM ledger.account"),
            )
        }

    // 한 트랜잭션으로 실행하고, 실패하면 되돌린 뒤 SQLState를 돌려준다.
    fun runInTransaction(
        connection: Connection,
        block: Connection.() -> Unit,
    ): String? =
        connection.use { c ->
            c.autoCommit = false
            try {
                c.block()
                c.commit()
                null
            } catch (e: SQLException) {
                c.rollback()
                e.sqlState
            }
        }

    // 거부돼야 하는 시도. 거부 코드와, 새 연결에서 본 상태가 시도 전과 같은지 확인한다.
    fun assertRejected(
        expectedSqlState: String,
        block: Connection.() -> Unit,
    ) {
        val before = snapshot()
        val sqlState = runInTransaction(app(), block) ?: fail("거부되지 않았다")
        assertEquals(expectedSqlState, sqlState)
        assertEquals(before, snapshot(), "실패한 트랜잭션이 기록을 남겼다")
    }

    // 잔액 칸이 원장 합계와 같은지(조건 2), 거래마다 합이 0원인지(조건 1) 확인한다.
    fun assertLedgerConsistent() {
        assertEquals(
            0,
            count(
                """
                SELECT count(*) FROM (
                    SELECT transaction_id FROM ledger.ledger_entry GROUP BY transaction_id HAVING sum(amount) <> 0
                ) t
                """.trimIndent(),
            ),
            "합이 0원이 아닌 거래가 있다",
        )
        assertEquals(
            0,
            count(
                """
                SELECT count(*) FROM ledger.account a
                WHERE a.balance <> (SELECT coalesce(sum(e.amount), 0) FROM ledger.ledger_entry e WHERE e.account_id = a.id)
                """.trimIndent(),
            ),
            "잔액 칸과 원장 합계가 다른 계좌가 있다",
        )
    }

    // 실험 준비 SQL(load/prepare/)을 앱 계정으로 실행하고 NOTICE를 돌려준다. 설정값이 지급 계획이다.
    fun runPrepareScript(
        script: String,
        plan: Plan,
    ): List<String> =
        app().use { c ->
            c.prepareStatement("SELECT set_config('prepare.event_code', ?, false)").use {
                it.setString(1, plan.eventCode)
                it.execute()
            }
            c.runSql("SELECT set_config('prepare.first_user_id', '${plan.firstUserId}', false)")
            c.runSql("SELECT set_config('prepare.last_user_id', '${plan.lastUserId}', false)")
            c.runSql("SELECT set_config('prepare.amount', '${plan.amount}', false)")
            c.createStatement().use { st ->
                st.execute(script)
                generateSequence(st.warnings) { it.nextWarning }.mapNotNull { it.message }.toList()
            }
        }

    data class Plan(
        val eventCode: String,
        val firstUserId: Long,
        val lastUserId: Long,
        val amount: Long,
    )

    companion object {
        // 테스트는 app 모듈 디렉터리에서 실행된다.
        val PREPARE_SCRIPT: String by lazy { File("../load/prepare/welcome-money.sql").readText() }
        val CHECK_SCRIPT: String by lazy { File("../load/prepare/welcome-money-check.sql").readText() }

        const val UNIQUE_VIOLATION = "23505"
        const val FOREIGN_KEY_VIOLATION = "23503"
        const val CHECK_VIOLATION = "23514"
        const val INSUFFICIENT_PRIVILEGE = "42501"
        const val RAISE_EXCEPTION = "P0001"
    }
}
