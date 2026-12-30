package io.github.thedevjunyoung.ledgerlab

import org.junit.jupiter.api.Test
import org.springframework.modulith.core.ApplicationModules
import kotlin.test.assertEquals
import kotlin.test.assertFalse

// 모듈 경계 검증(설계 02 8.2·8.3절). 기본 verify()는 의존 방향을 보지 않으므로 ledger의 직접 의존을 따로 단언한다.
class ModularityTest {
    private val modules = ApplicationModules.of(LedgerLabApplication::class.java)

    @Test
    fun `모듈 사이 순환과 내부 패키지 접근이 없다`() {
        modules.verify()
    }

    @Test
    fun `감지된 모듈은 ledger다`() {
        // transfer, reward는 아직 클래스가 없어 감지되지 않는다. 모듈이 생기면 이 목록을 늘린다.
        assertEquals(setOf("ledger"), modules.map { it.identifier.toString() }.toSet())
    }

    @Test
    fun `ledger는 다른 모듈에 의존하지 않는다`() {
        val ledger = modules.getModuleByName("ledger").orElseThrow()
        val dependencies = ledger.getDirectDependencies(modules)
        assertFalse(dependencies.containsModuleNamed("transfer"))
        assertFalse(dependencies.containsModuleNamed("reward"))
        assertEquals(emptyList(), dependencies.stream().map { it.targetModule.identifier.toString() }.toList())
    }
}
