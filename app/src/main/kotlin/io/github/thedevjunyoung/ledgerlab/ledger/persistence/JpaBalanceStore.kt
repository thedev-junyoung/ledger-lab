package io.github.thedevjunyoung.ledgerlab.ledger.persistence

import io.github.thedevjunyoung.ledgerlab.ledger.application.BalanceStore
import io.github.thedevjunyoung.ledgerlab.ledger.application.DebitResult
import org.springframework.stereotype.Repository

// 잔액 포트의 첫 구현. 차감은 조건부 UPDATE로 한다. row lock 구현은 1부 동시 처리 실험에서 같은 포트로 더한다.
@Repository
class JpaBalanceStore(
    private val accounts: AccountRepository,
) : BalanceStore {
    // 계좌 존재는 서비스가 먼저 확인했고 앱 계정은 계좌를 지울 수 없으므로, 0행은 잔액 부족이다.
    override fun debit(
        accountId: Long,
        amount: Long,
        allowNegative: Boolean,
    ): DebitResult =
        if (accounts.debitIfSufficient(accountId, amount, allowNegative) == 1) DebitResult.DEBITED else DebitResult.INSUFFICIENT

    override fun credit(
        accountId: Long,
        amount: Long,
    ) {
        check(accounts.credit(accountId, amount) == 1) { "입금할 계좌가 없다: $accountId" }
    }
}
