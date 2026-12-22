// 이 기기에 JDK 25가 없으면 toolchain을 자동으로 내려받는다.
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "ledger-lab"

include("app", "bank-mock")
