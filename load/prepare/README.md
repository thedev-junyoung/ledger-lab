# 실험 준비

송금 측정 전에 지갑에 웰컴머니를 지급한다. 결정과 근거는 [0002. 웰컴머니 지급과 1부 원장 스키마](../../docs/decisions/0002-welcome-money-ledger-schema.md)에 있다.

## 순서

DB 초기화 → 웰컴머니 지급 → 대조 → 송금 측정. 지급 누락·중복·오입금이 있으면 측정을 시작하지 않는다.

```bash
# 1. 인프라. 빈 볼륨이면 소유 계정(ledger_owner)과 앱 계정(ledger_app)이 함께 만들어진다.
docker compose -f infra/docker-compose.yml up -d --wait

# 계정을 나누기 전에 만든 볼륨이면 계정 생성이 자동으로 돌지 않는다. 볼륨을 지우지 말고 기존 superuser로 직접 실행한다.
# 여러 번 실행해도 결과가 같다. 기존 Flyway 이력 테이블의 소유자도 소유 계정으로 넘긴다.
docker compose -f infra/docker-compose.yml exec -T postgres \
  psql -v ON_ERROR_STOP=1 -U ledger_lab -d ledger_lab -f /docker-entrypoint-initdb.d/01-roles.sql

# 2. 스키마. 앱을 띄우면 Flyway가 소유 계정으로 migration을 적용한다.
./gradlew :app:bootRun

# 3. 실험 데이터 초기화(필요할 때). 소유 계정만 할 수 있다. TRUNCATE는 원장 트리거를 거치지 않는다.
PGPASSWORD=ledger_owner psql -h localhost -U ledger_owner -d ledger_lab -v ON_ERROR_STOP=1 -c "
  TRUNCATE ledger.ledger_entry, ledger.ledger_transaction, ledger.account,
           transfer.transfer, reward.payout, reward.event RESTART IDENTITY"

# 4. 웰컴머니 지급. 앱 계정으로 실행한다. 사용자 1~1000에게 이벤트 welcome-2026에서 10만 원씩.
PGPASSWORD=ledger_app \
PGOPTIONS="-c prepare.event_code=welcome-2026 -c prepare.first_user_id=1 -c prepare.last_user_id=1000 -c prepare.amount=100000" \
  psql -h localhost -U ledger_app -d ledger_lab -v ON_ERROR_STOP=1 -f load/prepare/welcome-money.sql
# 출력 예: NOTICE:  welcome-money: event=welcome-2026 created=1000 skipped=0
```

## 다시 실행할 때

| 상황 | 결과 |
|---|---|
| 같은 계획을 다시 실행 | 모두 건너뛴다. `created=0 skipped=1000` |
| 대상 범위를 넓혀 실행 | 새 대상만 지급하고 기존 대상은 건너뛴다 |
| 기존 지급과 금액이나 수취 지갑이 다르다, 원장 기록이 빠졌다, 지급 내역 없는 원장 입금이 있다 | 오류로 끝나고 배치 전체가 되돌아간다. 새 대상도 지급하지 않는다 |
| 다른 이벤트 코드로 실행 | 같은 사용자에게도 그 이벤트에서 따로 지급한다 |
| 같은 배치를 동시에 실행 | advisory lock으로 하나씩 돈다. 뒤의 배치는 건너뛰기로 끝난다 |

- 같은 지급인지는 지급 내역과 원장 기록으로만 판정한다. 현재 잔액은 이후 송금으로 바뀌므로 보지 않는다.
- psql 기본값(자동 커밋)으로 실행한다. REPEATABLE READ 트랜잭션 안에서 돌리면 잠금을 기다린 뒤에도 앞선 배치 결과를 보지 못해 DB 제약 오류로 끝난다.

## 측정에서 빼는 방법

- 지급은 측정 구간 전에 끝낸다. 송금 TPS와 지연은 측정 구간의 송금만 센다.
- 원장 합계와 잔액 검사(조건 1~3)에는 지급도 포함한다.
- 지급 대조: 지급 내역마다 출처가 그 지급 ID인 웰컴머니 거래가 하나이고, 이벤트 지급 계좌 −금액과 지급 내역의 지갑 +금액 두 기록뿐이어야 한다. 반대로 지급 내역이 없는 웰컴머니 거래가 없어야 한다. 허위 이벤트와 중복 없는 수취인 교체는 DB가 막지 못하므로 이 대조로 찾는다.
