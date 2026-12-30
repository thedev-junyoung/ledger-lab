package io.github.thedevjunyoung.ledgerlab.schema

import io.github.thedevjunyoung.ledgerlab.DbAccounts
import org.junit.jupiter.api.Test
import org.testcontainers.utility.MountableFile
import java.sql.Connection
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 불변 조건 검사(checks/invariants.sql). 문서의 실행 방법과 같게 컨테이너 안의 psql로 파일을 실행한다.
// 정상 데이터에서는 통과하고, 조건마다 일부러 깨뜨린 데이터에서는 해당 조건의 위반 행을 출력하며 실패해야 한다.
class InvariantChecksTest : DbTestSupport() {
    @Test
    fun `준비 1000명과 그 뒤 송금이 있는 정상 데이터에서 통과한다`() {
        runPrepareScript(PREPARE_SCRIPT, Plan("welcome-2026", 1, 1000, AMOUNT))
        app().use { c ->
            // 지급받지 않은 사용자 2000의 지갑은 기록 없이 0원이다
            c.runSql("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', 2000)")
            c.transfer(1, fromUser = 1, toUser = 2, amount = AMOUNT)
            c.transfer(2, fromUser = 3, toUser = 2000, amount = 1)
        }
        val result = runChecks()
        assertEquals(0, result.exitCode, result.output)
        assertTrue(result.output.contains("checks: ok"), result.output)
        // 이벤트 지급 계좌는 −1억 원이지만 시스템 계좌라 조건 3 대상이 아니다
        assertEquals(-1000 * AMOUNT, count("SELECT balance FROM ledger.account WHERE role = 'EVENT_PAYOUT'"))
    }

    @Test
    fun `데이터가 없으면 통과한다`() {
        val result = runChecks()
        assertEquals(0, result.exitCode, result.output)
        assertTrue(result.output.contains("checks: ok"), result.output)
    }

    @Test
    fun `조건 1 - 잔액은 원장과 맞지만 합이 0원이 아닌 거래를 찾는다`() {
        prepare()
        // 한쪽짜리 기록 −1원과 같은 잔액 변경. 조건 2·3은 지킨다.
        val tx =
            app().use { c ->
                val tx = c.newTransfer(1)
                c.entry(tx, user = 1, amount = -1)
                c.runSql("UPDATE ledger.account SET balance = balance - 1 WHERE owner_user_id = 1")
                tx
            }
        assertViolations(c1 = 1, c2 = 0, c3 = 0)
        assertRowIn(1, "$tx", "TRANSFER", "TRANSFER", "1", "1", "0", "-1", "-1")
    }

    @Test
    fun `조건 1 - 기록이 없거나 세 개인 거래를 합이 0원이어도 찾는다`() {
        prepare()
        val (empty, three) =
            app().use { c ->
                // 거절된 이동의 거래만 남은 경우
                val empty = c.newTransfer(1)
                // 1 → 2, 3으로 나눠 보낸 기록 세 개. 합은 0원이다.
                val three = c.newTransfer(2)
                c.entry(three, user = 1, amount = -2)
                c.entry(three, user = 2, amount = 1)
                c.entry(three, user = 3, amount = 1)
                c.runSql("UPDATE ledger.account SET balance = balance - 2 WHERE owner_user_id = 1")
                c.runSql("UPDATE ledger.account SET balance = balance + 1 WHERE owner_user_id IN (2, 3)")
                empty to three
            }
        assertViolations(c1 = 2, c2 = 0, c3 = 0)
        assertRowIn(1, "$empty", "TRANSFER", "TRANSFER", "1", "0", "0", "0", "0")
        assertRowIn(1, "$three", "TRANSFER", "TRANSFER", "2", "3", "2", "-2", "0")
    }

    @Test
    fun `조건 2 - 잔액 칸만 바뀌었거나 원장만 추가된 계좌를 찾는다`() {
        prepare()
        app().use { c ->
            c.runSql("UPDATE ledger.account SET balance = balance + 1 WHERE owner_user_id = 1")
            // 2 → 3 송금의 원장은 맞게 넣고 잔액 칸은 바꾸지 않는다
            c.transfer(1, fromUser = 2, toUser = 3, amount = 500, updateBalance = false)
        }
        assertViolations(c1 = 0, c2 = 3, c3 = 0)
        assertRowIn(2, "${wallet(1)}", "USER_WALLET", "1", "100001", "100000", "1")
        assertRowIn(2, "${wallet(2)}", "USER_WALLET", "2", "100000", "99500", "500")
        assertRowIn(2, "${wallet(3)}", "USER_WALLET", "3", "100000", "100500", "-500")
    }

    @Test
    fun `조건 3 - 잔액보다 많이 보내 음수가 된 지갑을 찾는다`() {
        prepare()
        // 잔액 10만 원에서 15만 원을 보낸다. 거래 합 0원, 잔액 칸 = 원장 합이라 조건 1·2는 지킨다.
        app().use { c -> c.transfer(1, fromUser = 1, toUser = 2, amount = 150_000) }
        assertViolations(c1 = 0, c2 = 0, c3 = 1)
        assertRowIn(3, "${wallet(1)}", "USER_WALLET", "1", "-50000", "-50000")
    }

    @Test
    fun `조건 3 - 잔액 칸이나 원장 합 한쪽만 음수여도 찾는다`() {
        prepare()
        app().use { c ->
            // 잔액 칸만 음수
            c.runSql("UPDATE ledger.account SET balance = -1 WHERE owner_user_id = 1")
            // 원장 합만 음수. 잔액 칸은 그대로 10만 원
            c.transfer(1, fromUser = 2, toUser = 3, amount = 100_001, updateBalance = false)
        }
        assertViolations(c1 = 0, c2 = 3, c3 = 2)
        assertRowIn(3, "${wallet(1)}", "USER_WALLET", "1", "-1", "100000")
        assertRowIn(3, "${wallet(2)}", "USER_WALLET", "2", "100000", "-1")
    }

    @Test
    fun `조건 3 - 이벤트 지급 계좌의 음수 잔액은 위반으로 세지 않는다`() {
        // 이벤트 지급 계좌는 −30만 원이고, 사용자 지갑 하나만 −1원이 된다
        prepare()
        app().use { c -> c.transfer(1, fromUser = 1, toUser = 2, amount = 100_001) }
        assertViolations(c1 = 0, c2 = 0, c3 = 1)
        val section = section(runChecks().output, 3)
        assertTrue(!section.contains("EVENT_PAYOUT"), section)
    }

    // 사용자 1~3에게 10만 원씩 지급한 상태
    private fun prepare() {
        runPrepareScript(PREPARE_SCRIPT, Plan("welcome-2026", 1, 3, AMOUNT))
    }

    private fun wallet(user: Long): Long = count("SELECT id FROM ledger.account WHERE owner_user_id = $user")

    private fun Connection.newTransfer(sourceId: Long): Long =
        long("INSERT INTO ledger.ledger_transaction (type, source_type, source_id) VALUES ('TRANSFER', 'TRANSFER', $sourceId) RETURNING id")

    private fun Connection.entry(
        tx: Long,
        user: Long,
        amount: Long,
    ) {
        runSql(
            "INSERT INTO ledger.ledger_entry (transaction_id, type, account_id, amount) " +
                "SELECT $tx, 'TRANSFER', id, $amount FROM ledger.account WHERE owner_user_id = $user",
        )
    }

    // 잔액 확인 없이 원장 기록 두 개와 잔액 칸을 쓴다. updateBalance가 false면 잔액 칸은 그대로 둔다.
    private fun Connection.transfer(
        sourceId: Long,
        fromUser: Long,
        toUser: Long,
        amount: Long,
        updateBalance: Boolean = true,
    ) {
        val tx = newTransfer(sourceId)
        entry(tx, fromUser, -amount)
        entry(tx, toUser, amount)
        if (updateBalance) {
            runSql("UPDATE ledger.account SET balance = balance - $amount WHERE owner_user_id = $fromUser")
            runSql("UPDATE ledger.account SET balance = balance + $amount WHERE owner_user_id = $toUser")
        }
    }

    data class ChecksResult(
        val exitCode: Int,
        val output: String,
    )

    // README의 실행 방법과 같은 psql 명령을 앱 계정으로 실행한다. psqlrc는 읽지 않는다.
    private fun runChecks(): ChecksResult {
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

    // 위반이 있으면 종료 코드 3(ON_ERROR_STOP)과 조건별 건수를 출력하고, 조건마다 그 건수만큼 행을 출력한다.
    private fun assertViolations(
        c1: Int,
        c2: Int,
        c3: Int,
    ) {
        val result = runChecks()
        assertEquals(3, result.exitCode, result.output)
        assertTrue(
            result.output.contains("checks: 실패 — 조건 1 위반 $c1 건, 조건 2 위반 $c2 건, 조건 3 위반 $c3 건"),
            result.output,
        )
        assertTrue(!result.output.contains("checks: ok"), result.output)
        for ((condition, expected) in listOf(1 to c1, 2 to c2, 3 to c3)) {
            val footer = if (expected == 1) "(1 row)" else "($expected rows)"
            assertTrue(section(result.output, condition).contains(footer), "조건 $condition: ${result.output}")
        }
    }

    // 표 출력의 한 행을 칸 단위로 비교한다. 칸 너비는 값에 따라 달라지므로 앞뒤 공백을 뺀다.
    private fun assertRowIn(
        condition: Int,
        vararg cells: String,
    ) {
        val section = section(runChecks().output, condition)
        val rows = section.lines().map { line -> line.split("|").map { it.trim() } }
        assertTrue(rows.any { it == cells.toList() }, "조건 $condition 에서 ${cells.toList()} 를 찾지 못했다:\n$section")
    }

    private fun section(
        output: String,
        condition: Int,
    ): String = output.substringAfter("== 조건 $condition:").substringBefore("== 조건 ${condition + 1}:").substringBefore("checks:")

    companion object {
        const val AMOUNT = 100_000L
        const val CHECKS_SCRIPT = "../checks/invariants.sql"
    }
}
