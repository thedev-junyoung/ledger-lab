package io.github.thedevjunyoung.ledgerlab.schema

import io.github.thedevjunyoung.ledgerlab.DbAccounts
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.SQLException
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// 소유 계정과 앱 계정의 권한. 앱 경로에서는 원장을 고치거나 지울 수 없고, 잔액 칸만 바꿀 수 있다.
class DbAccountTest : DbTestSupport() {
    @Autowired
    lateinit var dataSource: DataSource

    @Test
    fun `앱은 앱 계정으로, migration은 소유 계정으로 실행된다`() {
        assertEquals(DbAccounts.APP, dataSource.connection.use { it.text("SELECT current_user") })
        assertEquals(
            DbAccounts.OWNER,
            owner().use { it.text("SELECT installed_by FROM public.flyway_schema_history WHERE version = '1'") },
        )
    }

    @Test
    fun `앱 계정은 잔액 칸을 바꿀 수 있다`() {
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 1)")
            c.runSql("UPDATE ledger.account SET balance = balance + 10 WHERE owner_user_id = 1")
            assertEquals(10, c.long("SELECT balance FROM ledger.account WHERE owner_user_id = 1"))
        }
    }

    @Test
    fun `앱 계정은 원장 수정·삭제, TRUNCATE, 트리거 해제, 잔액 외 계좌 칸 수정, 잔액을 정한 계좌 생성을 할 수 없다`() {
        seedOneTransaction()
        val attempts =
            listOf(
                "UPDATE ledger.ledger_entry SET amount = 1",
                "DELETE FROM ledger.ledger_entry",
                "UPDATE ledger.ledger_transaction SET scope_key = 2",
                "DELETE FROM ledger.ledger_transaction",
                "TRUNCATE ledger.ledger_entry",
                "ALTER TABLE ledger.ledger_entry DISABLE TRIGGER ledger_entry_append_only",
                "UPDATE ledger.account SET role = 'EVENT_PAYOUT'",
                "DELETE FROM ledger.account",
                // 계좌는 0원으로만 만든다. 처음 잔액을 정해 원장 없이 돈을 만들 수 없다.
                "INSERT INTO ledger.account (role, owner_user_id, balance) VALUES ('USER_WALLET', 7, 1000)",
            )
        for (sql in attempts) {
            val before = snapshot()
            val e = assertFailsWith<SQLException>(sql) { app().use { it.runSql(sql) } }
            assertEquals(INSUFFICIENT_PRIVILEGE, e.sqlState, sql)
            assertEquals(before, snapshot(), sql)
        }
    }

    @Test
    fun `소유 계정도 트리거가 켜져 있으면 원장을 고치거나 지울 수 없다`() {
        seedOneTransaction()
        for (sql in listOf("UPDATE ledger.ledger_entry SET amount = 1", "DELETE FROM ledger.ledger_transaction")) {
            val e = assertFailsWith<SQLException>(sql) { owner().use { it.runSql(sql) } }
            assertEquals(RAISE_EXCEPTION, e.sqlState, sql)
        }
    }

    private fun seedOneTransaction() {
        app().use { c ->
            c.runSql("INSERT INTO ledger.account (role) VALUES ('EVENT_PAYOUT')")
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 1)")
            c.runSql(
                """
                INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key)
                VALUES ('WELCOME_MONEY', 'REWARD_PAYOUT', 1, 1)
                """.trimIndent(),
            )
            c.runSql(
                """
                INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
                VALUES (1, 'WELCOME_MONEY', 1, 1, -100), (1, 'WELCOME_MONEY', 1, 2, 100)
                """.trimIndent(),
            )
        }
    }
}
