package io.github.thedevjunyoung.ledgerlab.schema

import io.github.thedevjunyoung.ledgerlab.DbAccounts
import io.github.thedevjunyoung.ledgerlab.TestcontainersConfiguration
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.MountableFile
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

    data class ChecksResult(
        val exitCode: Int,
        val output: String,
    )

    // README의 실행 방법과 같은 psql 명령을 앱 계정으로 실행한다. psqlrc는 읽지 않는다.
    fun runChecks(): ChecksResult {
        postgres.copyFileToContainer(MountableFile.forHostPath(CHECKS_SCRIPT), "/tmp/invariants.sql")
        val r =
            postgres.execInContainer(
                "env",
                "PGPASSWORD=${DbAccounts.APP}",
                "psql",
                "-X",
                "-h",
                "localhost",
                "-U",
                DbAccounts.APP,
                "-d",
                postgres.databaseName,
                "-f",
                "/tmp/invariants.sql",
            )
        return ChecksResult(r.exitCode, r.stdout + r.stderr)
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
        const val CHECKS_SCRIPT = "../checks/invariants.sql"
        val CHECK_SCRIPT: String by lazy { File("../load/prepare/welcome-money-check.sql").readText() }

        // 보이는 문자가 없는 이벤트 코드. 금지 목록(reward.event CHECK, 준비·대조 SQL에 같은 정규식)의 구간마다 양 끝 문자를 하나씩 넣었다.
        // 구간 하나를 목록에서 빼면 그 구간의 끝 문자가 통과해 테스트가 실패한다. 정규식에 구간을 더하면 이 목록도 손으로 늘린다.
        // 세 곳의 정규식이 같은지는 LedgerConstraintTest가 따로 확인한다.
        val INVISIBLE_ONLY_CODES =
            listOf(
                "",
                "\u0020",
                "\u0009",
                "\u000A",
                "\u000D",
                "\u000B",
                "\u000C",
                "\u0001",
                "\u001F",
                "\u007F",
                "\u009F",
                "\u00A0",
                "\u00AD",
                "\u034F",
                "\u061C",
                "\u115F",
                "\u1160",
                "\u1680",
                "\u17B4",
                "\u17B5",
                "\u180B",
                "\u180F",
                "\u2000",
                "\u200F",
                "\u2028",
                "\u202F",
                "\u205F",
                "\u206F",
                "\u2800",
                "\u3000",
                "\u3164",
                "\uFE00",
                "\uFE0F",
                "\uFEFF",
                "\uFFA0",
                "\uFFF9",
                "\uFFFB",
                "\uD82F\uDCA0",
                "\uD82F\uDCA3",
                "\uD834\uDD73",
                "\uD834\uDD7A",
                "\uDB40\uDC01",
                "\uDB40\uDC20",
                "\uDB40\uDC7F",
                "\uDB40\uDD00",
                "\uDB40\uDDEF",
                "\u00A0\u200B\u3164",
                "\u0020\uDB40\uDC01\uFE0F",
            )

        const val UNIQUE_VIOLATION = "23505"
        const val FOREIGN_KEY_VIOLATION = "23503"
        const val CHECK_VIOLATION = "23514"
        const val INSUFFICIENT_PRIVILEGE = "42501"
        const val RAISE_EXCEPTION = "P0001"
    }
}
