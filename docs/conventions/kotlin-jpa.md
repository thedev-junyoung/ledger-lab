# Kotlin + JPA 규칙

Kotlin과 JPA를 함께 쓸 때 오류 없이 조용히 틀어지는 곳을 모았다. 컴파일과 테스트가 통과해도 동시 요청이나 지연 로딩에서만 드러나는 것들이다.

## 1. 클래스는 기본이 `final`이다

`kotlin("plugin.spring")`, `kotlin("plugin.jpa")`, `allOpen`(`app/build.gradle.kts`)을 빼지 않는다.

- Spring은 `@Transactional` 등을 프록시(클래스를 상속한 대리 객체)로 건다. `final` 클래스는 상속할 수 없어 트랜잭션이 오류 없이 빠진다.
- 같은 클래스 안에서 다른 메서드를 부르면 프록시를 지나지 않는다. 트랜잭션 경계가 필요한 메서드는 다른 빈에서 부른다.

## 2. Entity는 `data class`가 아니다

`data class`의 `equals`·`hashCode`·`toString`은 모든 칸을 쓴다.

- 연관 관계 칸을 건드려 지연 로딩이 일어나거나, 양방향 연관에서 `toString`이 끝없이 돈다.
- 저장 전후로 `id`가 바뀌어 `HashSet`에서 Entity를 잃어버린다.

## 3. 동시에 바뀌는 숫자는 변경 감지로 쓰지 않는다

Entity 값을 바꾸고 flush에 맡기면(변경 감지) "읽고 → 계산하고 → 덮어쓰기"가 된다. 동시 요청 두 개가 같은 값을 읽으면 나중 쓰기가 앞 쓰기를 덮는다(lost update).

- 잔액처럼 동시에 바뀌는 칸은 `UPDATE ... SET balance = balance + :delta`처럼 DB에서 계산하는 문장으로 쓴다.
- 어떤 방식(조건부 `UPDATE`, row lock 등)으로 막을지는 1부 실험에서 비교해 `docs/decisions/`에 정한다.

## 4. 코루틴은 쓰지 않는다

트랜잭션이 스레드에 묶여 있다. 코루틴이나 다른 스레드로 넘어가면 트랜잭션 밖에서 쓰기가 일어나 정합성 실험 결과가 흐려진다.

## 5. 금액

원 단위 정수 `Long`으로 다룬다. `Double`·`Float`·소수 `BigDecimal`은 쓰지 않는다.

## 6. 스키마

Flyway migration(`app/src/main/resources/db/migration/`)으로만 바꾼다. JPA는 `ddl-auto: validate`로 Entity와 테이블이 맞는지만 확인한다. 이미 적용된 migration 파일은 고치지 않고 새 파일을 더한다.
