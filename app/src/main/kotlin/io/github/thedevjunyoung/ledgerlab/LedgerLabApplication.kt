package io.github.thedevjunyoung.ledgerlab

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

// ledger, transfer 모듈을 한 프로세스에 담은 모듈러 모놀리스.
// 모듈끼리는 인터페이스로만 호출하고 남의 테이블을 직접 읽지 않는다(3부 분리 대비).
@SpringBootApplication
class LedgerLabApplication

fun main(args: Array<String>) {
    runApplication<LedgerLabApplication>(*args)
}
