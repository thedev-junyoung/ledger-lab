# 0001. 기술 스택과 버전

- 날짜: 2026-12-22
- 상태: 결정

## 결정

| 항목 | 버전 | 근거 |
|---|---|---|
| 언어 | Kotlin 2.4.21 | Spring Boot 4.2.1 BOM이 관리하는 버전 |
| 프레임워크 | Spring Boot 4.2.1 | Spring Initializr 기본값(최신 안정판). 4.2 지원 종료는 2027-12-31 |
| JDK | 25 | 현재 LTS. 27은 LTS가 아니다 |
| 빌드 | Gradle 9.9.4, Kotlin DSL | Initializr가 만든 wrapper 버전 |
| DB | PostgreSQL 18.7 | 19.0은 첫 릴리스라 마이너 버전이 쌓인 18을 쓴다 |
| 마이그레이션 | Flyway | 스키마는 migration만 바꾸고 JPA는 `ddl-auto: validate`로 확인만 한다 |
| 메시지 브로커 | Redpanda v26.3.2 | Kafka 호환이면서 컨테이너 하나로 가볍게 뜬다. 3부에서 사용 |
| 테스트 | JUnit 5, Testcontainers 2 | 실제 PostgreSQL로 검증. 테스트와 docker-compose가 같은 이미지 버전을 쓴다 |
| 관측 | Actuator, Micrometer Prometheus | 처리량, 응답 시간 측정의 기반 |

라이브러리 버전(PostgreSQL JDBC, spring-kafka, Testcontainers 등)은 Spring Boot BOM에 맡기고 따로 고정하지 않는다.

## 구성

- `app`: `ledger`와 `transfer`를 한 프로세스에 담은 모듈러 모놀리스. 포트 8080
- `bank-mock`: 가짜 외부 은행, 별도 프로세스. 포트 8081
- 공통 설정(JDK toolchain, Kotlin 컴파일 옵션, JUnit)은 루트 `build.gradle.kts`의 `subprojects`에 둔다.

## Kotlin + JPA 설정

- `kotlin("plugin.spring")`: `@Component`, `@Transactional` 등이 붙은 클래스를 열어 Spring 프록시가 동작하게 한다.
- `kotlin("plugin.jpa")`와 `allOpen`(`@Entity`, `@MappedSuperclass`, `@Embeddable`): 기본 생성자를 만들고 Entity를 열어 지연 로딩 프록시가 동작하게 한다.

## JDK toolchain

- 레포에는 foojay toolchain resolver를 넣어, JDK 25가 없는 기기에서는 Gradle이 자동으로 내려받게 한다.
- Homebrew `openjdk@25`처럼 Gradle 자동 탐지 위치 밖에 설치한 경우는 기기별 `~/.gradle/gradle.properties`에 `org.gradle.java.installations.paths`로 경로를 알려 준다. 레포에는 넣지 않는다.

## 미정

- `ledger`와 `transfer` 모듈 경계를 무엇으로 강제할지(패키지 규칙만, ArchUnit, Spring Modulith, Gradle 모듈 분리). → 2026-12-23 Spring Modulith 검증 테스트로 결정. [02. 송금 데이터 모델과 모듈 경계](../design/02-data-model-and-modules.md) 8절. 의존성은 첫 구현 이슈에서 추가한다.
