// 플러그인 버전은 여기서만 정하고, 각 모듈은 필요한 플러그인을 버전 없이 적용한다.
plugins {
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.spring") version "2.4.21" apply false
    kotlin("plugin.jpa") version "2.4.21" apply false
    id("org.springframework.boot") version "4.2.1" apply false
    id("io.spring.dependency-management") version "1.1.7" apply false
    id("org.jlleitschuh.gradle.ktlint") version "15.0.1" apply false
}

subprojects {
    group = "io.github.thedevjunyoung"
    version = "0.0.1-SNAPSHOT"

    repositories {
        mavenCentral()
    }

    // 모든 모듈에 공통인 Kotlin·JVM·테스트 설정
    apply(plugin = "org.jetbrains.kotlin.jvm")
    // 코드 스타일 검사. 규칙은 루트 .editorconfig를 따른다. 자동 수정: ./gradlew ktlintFormat
    apply(plugin = "org.jlleitschuh.gradle.ktlint")

    // 플러그인 기본값(ktlint 1.5)은 Kotlin 2.4 소스를 읽지 못한다.
    extensions.configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        version.set("2.0.0")
    }

    extensions.configure<org.gradle.api.plugins.JavaPluginExtension> {
        toolchain {
            languageVersion = JavaLanguageVersion.of(25)
        }
    }

    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
        compilerOptions {
            freeCompilerArgs.addAll("-Xjsr305=strict")
        }
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}
