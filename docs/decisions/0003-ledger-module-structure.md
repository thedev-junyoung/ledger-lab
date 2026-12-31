# 0003. 원장 모듈의 구조와 저장 포트

- 날짜: 2026-12-30
- 상태: 결정
- 이슈: #42(처음 결정), #46(1·2·3번 구조 갱신), 설계 [02](../design/02-data-model-and-modules.md) 8·11절
- 결정한 사람: 레포 소유자(2026-12-30, 구현 에이전트가 올린 선택지 중 추천안 1A·2C·3A·4A를 그대로 승인. 2026-12-31 1·2·3번의 패키지 이름과 저장 포트 분리를 #46으로 지시)
- 구현: `app/src/main/kotlin/io/github/thedevjunyoung/ledgerlab/ledger/`, `app/src/test/kotlin/io/github/thedevjunyoung/ledgerlab/ModularityTest.kt`

## 배경

설계 02 11절은 패키지 구조, 도메인 모델과 JPA Entity의 분리 범위, 저장 포트의 모양, Modulith 명시적 허용 의존 사용 여부를 첫 구현 이슈에서 정하기로 했다. 잠금 방식은 1부 동시 처리 실험에서 비교하므로 이 결정이 비교를 막으면 안 된다.

## 결정

| 번호 | 결정 | 근거 | 검토한 대안 | 추가 비용 | 다시 볼 조건 |
|---|---|---|---|---|---|
| 1 | 패키지: `ledger`(공개 기능 `Ledger`와 입력·결과 타입만), `ledger.policy`(허용표·음수 정책·입력 검증, `AccountRole`·`AccountRef`), `ledger.application`(서비스, 저장 포트 `BalanceStore`·`LedgerRecords`), `ledger.persistence`(Entity, Repository, 포트 구현). #46에서 `domain`을 `policy`로 바꿨다. 이 패키지에는 입력 검증표만 있고 핵심 규칙(잔액 ≥ 금액)은 동시성 때문에 SQL에 있어, `domain`이라는 이름이 내용과 어긋났다. `policy`가 공개 타입(`MoveCommand`, `TransactionType`, `SourceType`)을 쓰는 것은 유지한다. 이 타입을 안쪽으로 옮기면 Modulith가 내부로 보아 다른 모듈이 쓸 수 없다 | Modulith는 모듈 최상위 패키지만 공개로 보고 하위 패키지를 내부로 본다. 어노테이션 없이 공개 경계가 생긴다 | 헥사고날 전체(`api` + `@NamedInterface`, `port.out`, `adapter.out`): 1부 규모에 비해 파일과 어노테이션이 많다. 한 패키지 + Kotlin `internal`: Modulith가 모듈 안을 전부 공개로 봐 경계 검사가 약해진다 | 없음 | 모듈 안 의존 방향(바깥 → 안쪽)을 기계로 검사해야 할 때 |
| 2 | 일부만 나눈다. 규칙 판단은 JPA를 모르는 순수 객체(`MovePolicy`). Entity는 `persistence` 안에만 두고, 거래·기록은 추가 전용, 계좌는 `@Immutable` 읽기 전용이다. 기준: 규칙은 `policy`, 저장 상태는 `persistence` | 규칙을 DB 없이 단위 테스트한다. 잔액 칸을 변경 감지로 쓰는 길을 막아 lost update 함정(`docs/conventions/kotlin-jpa.md` 3절)을 피한다 | Entity를 도메인으로 겸용: 코드가 가장 적지만 도메인이 JPA를 알고 변경 감지 함정에 노출된다. 완전 분리와 매핑: 추가 전용 원장에서는 두 벌 모델의 이득이 작다 | `policy`로 넘기는 작은 값(`AccountRef`) 변환 | 원장 기록에 상태 변화가 생기거나 도메인 객체가 커질 때 |
| 3 | 저장 포트는 `application`이 정의하고 둘로 나눈다(#46). `BalanceStore`는 `debit`·`credit`만 갖고 잠금 실험에서 row lock 구현을 더할 지점이다. `LedgerRecords`는 계좌 조회, 거래·기록 추가, 지갑·잔액·내역 조회를 맡는다. 구현은 `persistence`의 `JpaBalanceStore`·`JpaLedgerRecords`다. 하나의 포트(#42의 `LedgerStore`, 함수 7개)는 차감과 무관한 조회까지 감싸 잠금 구현을 바꿀 때 조회까지 다시 구현해야 했다. 차감은 `debit(계좌, 금액, 음수 허용) → DEBITED \| INSUFFICIENT` 연산 하나다. 음수 허용은 `ledger`가 계좌 역할로만 정하고 공개 입력에는 두지 않는다(설계 02 4.1절). 첫 구현은 조건부 `UPDATE ... SET balance = balance - :amount WHERE id = :id AND (balance >= :amount OR :allowNegative)`이고 0행이면 잔액 부족이다 | 확인과 차감이 한 문장이라 읽고-쓰기 틈이 없다. 설계 02 8.4절 재현에서 동시 차감 1건만 성공했다. 연산 하나 모양이라 row lock(`SELECT ... FOR UPDATE` 뒤 확인) 구현을 `BalanceStore`에 더할 수 있다 | 포트를 "읽기 + 저장" 두 단계로: 도메인 사전 검사만 믿게 되어 동시 차감에서 초과 인출이 난다. 첫 구현을 row lock으로: 왕복이 한 번 늘고 결과는 같다 | 0행이 계좌 없음과 같아 보이므로 서비스가 계좌 존재를 먼저 확인한다(앱 계정은 계좌를 지울 수 없다) | 1부 동시 처리 실험에서 잠금 방식을 정할 때 |
| 4 | Modulith `allowedDependencies`를 쓰지 않는다. 테스트에서 `verify()`, 감지된 모듈 이름, `ledger`의 직접 의존이 비어 있음을 단언한다 | 운영 코드에 Modulith 의존이 생기지 않는다(`testImplementation`만). 역방향 의존은 직접 의존 단언이 잡는다 | 쓴다: Kotlin은 `package-info`가 없어 `@PackageInfo` 클래스와 `spring-modulith-api`를 운영 의존으로 넣어야 한다 | 새 모듈이 생길 때 그 모듈의 방향 단언을 손으로 더한다. 지금은 `transfer`·`reward`에 클래스가 없어 감지되는 모듈이 `ledger` 하나다 | 모듈이 셋 이상이 되어 방향 단언을 손으로 관리하기 어려워질 때 |

## 이동 순서

입력 검증 → 두 계좌 조회(없으면 예외) → 허용표 → 보내는 쪽 차감(잔액 부족이면 아무것도 쓰지 않고 결과 반환) → 받는 쪽 입금 → 원장 거래 1개·기록 2개 추가. 같은 출처 재사용은 마지막 거래 추가에서 UNIQUE 예외가 되고 호출한 쪽 트랜잭션이 되돌린다.

- 잔액이 부족하면 출처 재사용 검사 전에 잔액 부족 결과를 돌려준다(쓰기 0건). 차감 전에 출처를 미리 조회하지 않는다. 같은 요청의 재전송은 멱등성 정책에서 다룬다(코디네이터 판단 2026-12-30, PR 리뷰 A1-1. 설계 02 4.3절 순서를 그대로 따른 것).
- 조회의 계약 위반 입력(내역 limit 1..100 밖)도 이동과 같이 롤백 대상 예외다. 없는 계좌의 잔액·지갑은 null, 내역은 빈 목록이다. 거절과 오류의 구분은 조회 API 이슈에서 정한다(코디네이터 판단 2026-12-30, PR 리뷰 B1-2, 설계 02 11절).

## 정하지 않은 것

- 잠금 순서와 교착 처리. A → B와 B → A가 동시에 오면 두 방식 모두 교착이 날 수 있다. 1부 동시 처리 실험에서 다룬다.
- 모듈 안 의존 방향 검사 도구.

## 검증

- 도메인 단위(`MovePolicyTest`), DB 통합(`LedgerMoveContractTest`, 커밋 뒤 별도 연결로 확인), 동시성(`LedgerConcurrentMoveTest`, 끝에 `checks/invariants.sql`), 경계(`ModularityTest`).
- 잔액 부족 쓰기 0건과 동시 차감 테스트는 구현을 일부러 깨뜨렸을 때 실패하는 것을 확인했다(#42 PR 본문).
