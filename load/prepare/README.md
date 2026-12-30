# 실험 준비

송금 측정 전에 지갑에 웰컴머니를 지급한다. 결정과 근거는 [0002. 웰컴머니 지급과 1부 원장 스키마](../../docs/decisions/0002-welcome-money-ledger-schema.md)에 있다.

## 순서

DB 초기화 → 지급 계획 확정 → 웰컴머니 지급 → 대조 → 불변 조건 검사 → 송금 측정. 대조(지급 누락·중복·오입금·계획 밖 지급)나 불변 조건 검사(조건 1~3)가 실패하면 측정을 시작하지 않는다.

**지급 계획은 실험 전에 정해 실험 기록(`experiments/<단계>/README.md`의 설정)에 먼저 적는다.** 이벤트 코드, 대상 사용자 범위, 1인 금액이 계획이다. 지급과 대조에는 그 기록의 값을 넣는다. 직전 실행 명령을 복사해 대조하면 잘못 넣은 값끼리 비교하게 되어 대조가 의미를 잃는다.

```bash
# 1. 인프라. 빈 볼륨이면 소유 계정(ledger_owner)과 앱 계정(ledger_app)이 함께 만들어진다.
docker compose -f infra/docker-compose.yml up -d --wait

# 계정을 나누기 전에 만든 볼륨이면 계정 생성이 자동으로 돌지 않는다. 볼륨을 지우지 말고 기존 superuser로 직접 실행한다.
# 여러 번 실행해도 결과가 같다. 기존 Flyway 이력 테이블의 소유자도 소유 계정으로 넘긴다.
docker compose -f infra/docker-compose.yml exec -T postgres \
  psql -v ON_ERROR_STOP=1 -U ledger_lab -d ledger_lab -f /docker-entrypoint-initdb.d/01-roles.sql

# 2. 스키마. 앱을 띄우면 Flyway가 소유 계정으로 migration을 적용한다.
./gradlew :app:bootRun
# "Migration checksum mismatch for migration version 1"로 멈추면 아래 "PR 초안 V1을 적용한 DB" 절을 따른다.

# 3. 실험 데이터 초기화(필요할 때). 소유 계정만 할 수 있다. TRUNCATE는 원장 트리거를 거치지 않는다.
PGPASSWORD=ledger_owner psql -h localhost -U ledger_owner -d ledger_lab -v ON_ERROR_STOP=1 -c "
  TRUNCATE ledger.ledger_entry, ledger.ledger_transaction, ledger.account,
           transfer.transfer, reward.payout, reward.event RESTART IDENTITY"

# 4. 웰컴머니 지급. 앱 계정으로 실행한다. 사용자 1~1000에게 이벤트 welcome-2026에서 10만 원씩.
PGPASSWORD=ledger_app \
PGOPTIONS="-c prepare.event_code=welcome-2026 -c prepare.first_user_id=1 -c prepare.last_user_id=1000 -c prepare.amount=100000" \
  psql -h localhost -U ledger_app -d ledger_lab -v ON_ERROR_STOP=1 -f load/prepare/welcome-money.sql
# 출력 예: NOTICE:  welcome-money: event=welcome-2026 created=1000 skipped=0

# 5. 대조. 지급과 같은 계획 값으로 실행한다. 위반이 있으면 오류로 끝나며, 그때는 측정을 시작하지 않는다.
PGPASSWORD=ledger_app \
PGOPTIONS="-c prepare.event_code=welcome-2026 -c prepare.first_user_id=1 -c prepare.last_user_id=1000 -c prepare.amount=100000" \
  psql -h localhost -U ledger_app -d ledger_lab -v ON_ERROR_STOP=1 -f load/prepare/welcome-money-check.sql
# 출력 예: NOTICE:  welcome-money-check: event=welcome-2026 users=1000 ok

# 6. 불변 조건 검사(조건 1~3). 위반이 있으면 위반 행을 출력하고 종료 코드 3으로 끝난다. 자세한 내용은 checks/README.md
PGPASSWORD=ledger_app psql -X -h localhost -U ledger_app -d ledger_lab -f checks/invariants.sql
# 출력 끝: checks: ok — 조건 1·2·3 위반 0건
```

## PR 초안 V1을 적용한 DB

`V1` migration은 머지 전에 여러 번 고쳤다. 주석만 바꿔도 Flyway 확인값이 달라진다. 그래서 이 PR 브랜치(`feat/#28`)에서 지금과 V1 내용이 다른 커밋(`11d238a`, `17a265d`, `5c64774`)으로 앱을 띄운 적이 있는 DB는 V1 확인값이 지금 파일과 달라 앱이 시작하지 않는다. `87fafe0` 이후 커밋의 V1은 지금과 같다. `main`의 이전 커밋(`891998f`)으로 만든 DB는 해당하지 않는다.

- 그 DB와 볼륨은 지우지 않는다. 멈추기만 하고, 별도 Compose 프로젝트의 빈 볼륨에서 새로 시작한다.
- Flyway `repair`는 쓰지 않는다. 확인값만 맞추고 스키마는 그대로 둬서, 옛 권한(잔액을 정한 계좌 생성)과 옛 이벤트 코드 CHECK가 남는다.

```bash
# 기존 프로젝트를 멈춘다(볼륨 보존). 5432 포트를 비우기 위해서다.
docker compose -f infra/docker-compose.yml stop postgres
# 별도 프로젝트와 빈 볼륨으로 띄운다. 계정은 자동으로 만들어진다.
docker compose -p ledger-lab-fresh -f infra/docker-compose.yml up -d --wait postgres
./gradlew :app:bootRun
# 예전 DB로 돌아갈 때: 새 프로젝트를 멈추고 기존 프로젝트를 다시 띄운다.
# docker compose -p <전환한 프로젝트 이름> -f infra/docker-compose.yml stop postgres && docker compose -f infra/docker-compose.yml start postgres
```

`ledger-lab-fresh`를 이미 이전 V1으로 만들어 같은 오류가 다시 나면, 그 프로젝트도 지우지 말고 멈춘 뒤 쓰지 않은 새 이름(예: `ledger-lab-fresh2`)으로 위 절차를 반복한다.

전환한 뒤에는 이 문서와 README의 `docker compose` 명령에 `-p <전환한 프로젝트 이름>`(예: `-p ledger-lab-fresh`)을 붙인다. 붙이지 않으면 멈춰 둔 기존 프로젝트를 가리켜, `up`은 5432 포트 충돌로 실패하고 `exec`는 멈춘 컨테이너를 찾는다. `psql -h localhost` 명령은 포트만 보므로 그대로 쓴다.

## 다시 실행할 때

| 상황 | 결과 |
|---|---|
| 같은 계획을 다시 실행 | 모두 건너뛴다. `created=0 skipped=1000` |
| 대상 범위를 넓혀 실행 | 새 대상만 지급하고 기존 대상은 건너뛴다 |
| 기존 지급과 금액이나 수취 지갑이 다르다, 원장 기록이 빠졌다, 지급 내역 없는 원장 입금이 있다 | 오류로 끝나고 배치 전체가 되돌아간다. 새 대상도 지급하지 않는다 |
| 다른 이벤트 코드로 실행 | 같은 사용자에게도 그 이벤트에서 따로 지급한다 |
| 같은 배치를 동시에 실행 | advisory lock으로 하나씩 돈다. 뒤의 배치는 건너뛰기로 끝난다 |

- 같은 지급인지는 지급 내역과 원장 기록으로만 판정한다. 현재 잔액은 이후 송금으로 바뀌므로 보지 않는다.
- psql 기본값(자동 커밋)으로 실행한다. REPEATABLE READ 트랜잭션 안에서 돌리면 잠금을 기다린 뒤에도 앞선 배치 결과를 보지 못해 직렬화 실패(40001)나 DB 제약 오류로 끝난다. 지급은 생기지 않는다.
- 이벤트 코드는 보이는 문자가 하나 이상 있어야 한다. 공백, NBSP, 폭 없는 문자, 제어 문자, 방향 제어 문자, 변형 선택자, 한글 채움 문자 같은 보이지 않는 문자만 있으면 거부한다. 결합 문자만 있는 코드는 아직 막지 않는다. 대소문자나 앞뒤 공백만 다른 코드는 다른 이벤트로 만들어지므로 계획에 적은 코드를 그대로 쓴다. 이렇게 생긴 다른 이벤트 지급은 대조가 "계획 밖 지급"으로 잡는다. 이벤트 코드를 어떻게 식별할지는 미정이다.

## 측정에서 빼는 방법

- 지급은 측정 구간 전에 끝낸다. 송금 TPS와 지연은 측정 구간의 송금만 센다.
- 원장 합계와 잔액 검사(조건 1~3, `checks/invariants.sql`)에는 지급도 포함한다.
- 지급 대조(`welcome-money-check.sql`)는 계획·지급 내역·원장을 양방향으로 맞춘다. DB 제약이 막지 못하는 우회(허위 이벤트, 중복 없는 수취인 교체, 지급 내역과 원장이 함께 다른 지갑을 가리키는 오입금, 계획 밖 지급)를 여기서 찾는다.

| 방향 | 확인 |
|---|---|
| 계획 → 지급 내역 → 원장 | 대상마다 그 사용자 소유 지갑으로 계획 금액을 정확히 한 번 받았다. 원장 거래는 이벤트 지급 계좌 −금액, 지갑 +금액 두 기록뿐이다 |
| 지급 내역 → 계획 | 다른 이벤트나 범위 밖 사용자의 지급이 없다 |
| 지급 내역 | 사용자와 지갑 소유자가 같다 |
| 원장 → 지급 내역 | 지급 내역이 없거나 이벤트가 다른 웰컴머니 거래, 지급 내역의 지갑이 아닌 곳으로 들어간 입금이 없다 |
| 이벤트 지급 계좌 | 웰컴머니가 아닌 기록이 없고, 잔액이 −(대상 수 × 금액)이다 |
| 조건 1·2 | 거래마다 합 0원, 잔액 칸 = 원장 합 |

- 측정 DB는 지급 계획 하나(이벤트 하나)로 만들고 그 계획으로 대조한다. 같은 DB에 다른 이벤트 지급이 있으면 "계획 밖 지급"으로 실패한다. 시스템은 여러 이벤트 지급을 허용하며, 여러 계획을 한꺼번에 대조하는 방식은 후속 작업이다(2026-12-29 레포 소유자 결정).
- 실험 준비 전용 대조다. 조건 1~3의 판정은 [`checks/`](../../checks/README.md)가 맡는다. 대조의 조건 1·2 항목은 대조만 단독으로 돌려도 준비가 원장을 깨뜨렸는지 드러나게 남겨 둔 것이다.
