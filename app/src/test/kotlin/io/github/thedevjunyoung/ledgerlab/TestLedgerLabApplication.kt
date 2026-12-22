package io.github.thedevjunyoung.ledgerlab

import org.springframework.boot.fromApplication
import org.springframework.boot.with

// docker-compose 없이 Testcontainers PostgreSQL로 앱을 띄울 때 쓴다: ./gradlew :app:bootTestRun
fun main(args: Array<String>) {
    fromApplication<LedgerLabApplication>().with(TestcontainersConfiguration::class).run(*args)
}
