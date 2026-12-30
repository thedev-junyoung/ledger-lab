package io.github.thedevjunyoung.ledgerlab.ledger

import io.github.thedevjunyoung.ledgerlab.schema.DbTestSupport
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate

// 원장 모듈 통합 테스트의 공통 도구. 계좌는 앱 계정 SQL로 만들고, 초기 잔액은 웰컴머니 이동으로 넣는다.
abstract class LedgerTestSupport : DbTestSupport() {
    @Autowired
    lateinit var ledger: Ledger

    @Autowired
    lateinit var tx: TransactionTemplate

    fun payoutAccount(): Long = app().use { it.long("INSERT INTO ledger.account (role) VALUES ('EVENT_PAYOUT') RETURNING id") }

    fun wallet(userId: Long): Long =
        app().use { it.long("INSERT INTO ledger.account (role, owner_user_id) VALUES ('USER_WALLET', $userId) RETURNING id") }

    // 이벤트 지급 계좌에서 지갑으로 웰컴머니를 넣는다. 지급 ID와 이벤트 ID는 호출마다 다르게 준다.
    fun fund(
        payout: Long,
        wallet: Long,
        amount: Long,
    ) {
        val n = ++funded
        val result =
            ledger.move(
                MoveCommand(payout, wallet, amount, TransactionType.WELCOME_MONEY, SourceType.REWARD_PAYOUT, sourceId = n, scopeKey = n),
            )
        check(result is MoveResult.Moved) { "웰컴머니 실패: $result" }
    }

    fun transfer(
        from: Long,
        to: Long,
        amount: Long,
        sourceId: Long,
    ) = MoveCommand(from, to, amount, TransactionType.TRANSFER, SourceType.TRANSFER, sourceId)

    // 새 연결로 읽는다.
    fun balance(account: Long): Long = count("SELECT balance FROM ledger.account WHERE id = $account")

    fun ledgerSum(account: Long): Long = count("SELECT coalesce(sum(amount), 0) FROM ledger.ledger_entry WHERE account_id = $account")

    private var funded = 0L
}
