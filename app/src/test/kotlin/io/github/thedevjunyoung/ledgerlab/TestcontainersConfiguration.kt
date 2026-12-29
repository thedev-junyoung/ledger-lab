package io.github.thedevjunyoung.ledgerlab

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistrar
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile

// 테스트는 로컬 docker-compose와 같은 PostgreSQL 버전과 계정 구성을 쓴다.
// @ServiceConnection은 접속 계정을 컨테이너의 superuser로 정하므로 쓰지 않는다.
// 앱은 앱 계정으로, Flyway는 소유 계정으로 접속해야 권한 검증이 의미가 있다.
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {
    @Bean
    fun postgresContainer(): PostgreSQLContainer =
        PostgreSQLContainer(DockerImageName.parse("postgres:18.7"))
            .withDatabaseName("ledger_lab")
            .withCopyFileToContainer(
                MountableFile.forHostPath(ROLES_SCRIPT),
                "/docker-entrypoint-initdb.d/01-roles.sql",
            )

    @Bean
    fun postgresProperties(postgres: PostgreSQLContainer): DynamicPropertyRegistrar =
        DynamicPropertyRegistrar { registry ->
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username") { DbAccounts.APP }
            registry.add("spring.datasource.password") { DbAccounts.APP }
            registry.add("spring.flyway.user") { DbAccounts.OWNER }
            registry.add("spring.flyway.password") { DbAccounts.OWNER }
        }

    companion object {
        // 테스트와 bootTestRun은 app 모듈 디렉터리에서 실행된다.
        private const val ROLES_SCRIPT = "../infra/postgres/init/01-roles.sql"
    }
}

object DbAccounts {
    const val OWNER = "ledger_owner"
    const val APP = "ledger_app"
}
