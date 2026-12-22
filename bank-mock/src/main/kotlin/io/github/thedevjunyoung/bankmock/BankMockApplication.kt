package io.github.thedevjunyoung.bankmock

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

// 가짜 외부 은행. 2부에서 timeout, 콜백 중복, 순서 꼬임 같은 장애를 스위치로 일으킨다.
@SpringBootApplication
class BankMockApplication

fun main(args: Array<String>) {
    runApplication<BankMockApplication>(*args)
}
