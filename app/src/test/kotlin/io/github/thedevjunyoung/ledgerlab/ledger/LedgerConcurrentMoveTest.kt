package io.github.thedevjunyoung.ledgerlab.ledger

import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 같은 지갑에서 잔액을 넘는 이동이 동시에 들어올 때(설계 02 8.4절). 각 이동은 자기 트랜잭션으로 커밋한다.
class LedgerConcurrentMoveTest : LedgerTestSupport() {
    @Test
    fun `잔액 100,000원 지갑에서 30,000원 이동 16건이 동시에 오면 3건만 성공한다`() {
        val payout = payoutAccount()
        val a = wallet(1)
        val receivers = (2L..5L).map { wallet(it) }
        fund(payout, a, 100_000)

        val ready = CountDownLatch(THREADS)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(THREADS)
        val futures =
            (1..THREADS).map { i ->
                pool.submit<MoveResult> {
                    ready.countDown()
                    start.await()
                    ledger.move(transfer(a, receivers[i % receivers.size], 30_000, sourceId = i.toLong()))
                }
            }
        ready.await()
        start.countDown()
        val results = futures.mapIndexed { i, f -> (i + 1).toLong() to f.get(60, TimeUnit.SECONDS) }
        pool.shutdown()

        val succeeded = results.filter { it.second is MoveResult.Moved }.map { it.first }
        val rejected = results.filter { it.second == MoveResult.InsufficientBalance }.map { it.first }
        assertEquals(3, succeeded.size, "$results")
        assertEquals(THREADS - 3, rejected.size, "$results")

        assertEquals(10_000, balance(a))
        assertEquals(10_000, ledgerSum(a))
        assertEquals(90_000, receivers.sumOf { balance(it) })
        // 거절된 이동의 쓰기는 0건이다
        assertEquals(
            0,
            count(
                "SELECT count(*) FROM ledger.ledger_transaction WHERE source_type = 'TRANSFER' AND source_id IN (${rejected.joinToString()})",
            ),
        )
        assertEquals(3, count("SELECT count(*) FROM ledger.ledger_transaction WHERE source_type = 'TRANSFER'"))
        assertEquals(2 + 3 * 2, count("SELECT count(*) FROM ledger.ledger_entry"))
        assertLedgerConsistent()

        val checks = runChecks()
        assertEquals(0, checks.exitCode, checks.output)
        assertTrue(checks.output.contains("checks: ok"), checks.output)
    }

    companion object {
        const val THREADS = 16
    }
}
