# Kotlin + JPA 규칙

Kotlin과 JPA를 함께 쓸 때 틀어지기 쉬운 곳을 모았다. 대부분 컴파일과 단건 테스트는 통과하고, 동시 요청이나 지연 로딩에서만 드러난다.

## 1. 클래스는 기본이 `final`이다

`kotlin("plugin.spring")`, `kotlin("plugin.jpa")`, `allOpen`(`app/build.gradle.kts`)을 빼지 않는다. Spring의 `@Transactional`과 JPA 지연 로딩은 클래스를 상속한 프록시(대리 객체)로 동작한다.

- `final` 클래스에 `@Transactional`: 프록시를 만들지 못해 앱이 시작할 때 실패한다(`Cannot subclass final class`).
- 열린 클래스의 `final` 메서드에 `@Transactional`: 오류 없이 트랜잭션이 빠진다.
- 같은 클래스 안에서 다른 메서드를 부르면 프록시를 지나지 않아 트랜잭션이 빠진다. 트랜잭션 경계가 필요한 메서드는 다른 빈에서 부른다.
- Entity가 `final`이면 지연 로딩 프록시를 만들지 못한다. 그래서 `allOpen`이 `@Entity`, `@MappedSuperclass`, `@Embeddable`을 연다.

## 2. Entity는 `data class`가 아니다

`data class`의 `equals`·`hashCode`·`toString`·`copy`는 주 생성자에 선언한 속성으로 만들어진다. Entity의 칸과 연관 관계는 보통 주 생성자에 둔다.

- 연관 관계를 건드려 지연 로딩이 일어나거나, 양방향 연관에서 `toString`이 끝없이 돈다.
- 저장 전후로 `id`나 다른 칸이 바뀌면 `hashCode`가 바뀌어 `HashSet`에서 Entity를 잃어버린다.
- `copy()`로 `id`까지 그대로 복사하면 같은 식별자를 가진 객체가 영속성 컨텍스트 밖에 하나 더 생긴다.

## 3. 보호 없이 변경 감지로 쓰면 lost update가 생긴다

Entity 값을 바꾸고 flush에 맡기면(변경 감지) "읽고 → 계산하고 → 덮어쓰기"가 된다. 잠금이나 버전 확인 없이 두 요청이 같은 값을 읽으면 나중 쓰기가 앞 쓰기를 덮는다.

- 잔액처럼 동시에 바뀌는 칸을 변경 감지로 쓰려면 row lock(`SELECT ... FOR UPDATE`)이나 `@Version` 같은 보호가 있어야 한다.
- DB에서 계산하는 `UPDATE ... SET balance = balance - :amount`는 lost update는 막지만, 조건이 없으면 음수 잔액(`docs/requirements.md` 4절 조건 3)은 막지 못한다.
- 어느 방식을 쓸지는 1부 실험에서 비교해 `docs/decisions/`에 정한다. 그 전까지는 실험 코드마다 어떤 방식인지 `experiments/` 기록에 적는다.

## 4. 원장은 추가만 한다

원장 기록을 수정·삭제하는 코드를 만들지 않는다. 고칠 일이 생기면 반대 기록을 추가한다. 원장을 고치거나 지우면 과거 기록이 사라져, 잔액과 원장 합이 맞더라도(조건 2) 그 사이에 무슨 일이 있었는지 되짚을 수 없다.

## 5. 코루틴은 쓰지 않는다

트랜잭션이 스레드에 묶여 있다. 코루틴이나 다른 스레드로 넘어가면 트랜잭션 밖에서 쓰기가 일어나 정합성 실험 결과가 흐려진다.

## 6. 금액

원 단위 정수 `Long`으로 다룬다. `Double`·`Float`·소수 `BigDecimal`은 쓰지 않는다.

## 7. 스키마

Flyway migration(`app/src/main/resources/db/migration/`)으로만 바꾼다. JPA는 `ddl-auto: validate`로 Entity와 테이블이 맞는지만 확인한다. 이미 적용된 migration 파일은 고치지 않고 새 파일을 더한다.
