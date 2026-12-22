package io.github.thedevjunyoung.ledgerlab

import kotlin.test.Test
import kotlin.test.fail

class FailProbeTests {
    @Test
    fun `CI 확인용으로 실패한다`() {
        fail("CI가 테스트 실패를 잡는지 확인")
    }
}
