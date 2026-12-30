plugins {
    kotlin("plugin.spring")
    kotlin("plugin.jpa")
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

// Kotlin 클래스는 기본이 final이다. JPA 지연 로딩 프록시가 Entity를 상속할 수 있게 연다.
allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

// 모듈 경계 검증 테스트에만 쓴다. Boot BOM이 관리하지 않아 직접 가져온다(설계 02 8.2절).
dependencyManagement {
    imports {
        mavenBom("org.springframework.modulith:spring-modulith-bom:2.2.0")
    }
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")

    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 테스트가 모듈 밖의 SQL(검사, 실험 준비, DB 계정)을 읽어 실행한다. 입력으로 등록해야 SQL만 바꿨을 때 테스트가 건너뛰어지지 않는다.
tasks.test {
    inputs
        .files("../checks", "../load/prepare", "../infra/postgres/init")
        .withPropertyName("externalSql")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
