package io.github.thedevjunyoung.ledgerlab.ledger

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// 이동 계약(설계 02 4.3절)을 실제 DB에서 본다. 바깥 트랜잭션을 끝낸 뒤 별도 연결로 확인한다.
class LedgerMoveContractTest : LedgerTestSupport() {
    private var payout = 0L
    private var a = 0L
    private var b = 0L

    // 설계 02 6절의 출발점: A 70,000원, B 80,000원
    @BeforeEach
    fun accounts() {
        payout = payoutAccount()
        a = wallet(1)
        b = wallet(2)
        fund(payout, a, 70_000)
        fund(payout, b, 80_000)
    }

    @Test
    fun `성공하면 커밋 뒤 거래 1개, 기록 2개, 두 잔액이 바뀐다`() {
        val result = tx.execute { ledger.move(transfer(a, b, 30_000, sourceId = 1)) }
        val moved = assertIs<MoveResult.Moved>(result)

        assertEquals(
            moved.transactionId,
            count("SELECT id FROM ledger.ledger_transaction WHERE type = 'TRANSFER' AND source_type = 'TRANSFER' AND source_id = 1"),
        )
        assertEquals(1, count("SELECT count(*) FROM ledger.ledger_transaction WHERE type = 'TRANSFER'"))
        assertEquals(2, count("SELECT count(*) FROM ledger.ledger_entry WHERE transaction_id = ${moved.transactionId}"))
        assertEquals(
            -30_000,
            count("SELECT amount FROM ledger.ledger_entry WHERE transaction_id = ${moved.transactionId} AND account_id = $a"),
        )
        assertEquals(
            30_000,
            count("SELECT amount FROM ledger.ledger_entry WHERE transaction_id = ${moved.transactionId} AND account_id = $b"),
        )
        assertEquals(40_000, balance(a))
        assertEquals(110_000, balance(b))
        assertLedgerConsistent()
    }

    @Test
    fun `잔액 부족이면 바깥 트랜잭션을 커밋해도 쓰기가 0건이다`() {
        val before = snapshot()
        val result = tx.execute { ledger.move(transfer(a, b, 80_000, sourceId = 1)) }

        assertEquals(MoveResult.InsufficientBalance, result)
        assertEquals(before, snapshot())
        assertEquals(0, count("SELECT count(*) FROM ledger.ledger_transaction WHERE source_type = 'TRANSFER'"))
        assertEquals(70_000, balance(a))
        assertEquals(80_000, balance(b))
    }

    @Test
    fun `성공한 뒤 바깥 트랜잭션을 되돌리면 이동도 함께 사라진다`() {
        val before = snapshot()
        tx.execute { status ->
            assertIs<MoveResult.Moved>(ledger.move(transfer(a, b, 30_000, sourceId = 1)))
            status.setRollbackOnly()
        }
        assertEquals(before, snapshot())
    }

    @Test
    fun `같은 출처를 다시 쓰면 예외이고 되돌린 뒤 첫 이동만 남는다`() {
        tx.execute { ledger.move(transfer(a, b, 10_000, sourceId = 1)) }
        val after = snapshot()

        assertFailsWith<DataIntegrityViolationException> { tx.execute { ledger.move(transfer(a, b, 5_000, sourceId = 1)) } }
        assertEquals(after, snapshot())
        assertEquals(60_000, balance(a))
        assertLedgerConsistent()
    }

    @Test
    fun `조회 - 지갑, 잔액, 최신순 거래 내역과 커서`() {
        assertEquals(a, ledger.findUserWallet(1))
        assertNull(ledger.findUserWallet(999))
        assertNull(ledger.balanceOf(9_999))
        for (i in 1L..3L) ledger.move(transfer(a, b, i * 1_000, sourceId = i))

        val first = ledger.history(a, limit = 2)
        assertEquals(listOf(-3_000L, -2_000L), first.map { it.amount })
        assertTrue(first.all { it.type == TransactionType.TRANSFER })
        val second = ledger.history(a, beforeEntryId = first.last().entryId, limit = 2)
        assertEquals(listOf(-1_000L, 70_000L), second.map { it.amount })
        assertEquals(TransactionType.WELCOME_MONEY, second.last().type)
        assertEquals(emptyList(), ledger.history(a, beforeEntryId = second.last().entryId))
        assertEquals(64_000, ledger.balanceOf(a))
    }
}
