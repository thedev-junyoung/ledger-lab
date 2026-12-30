-- 깨지면 안 되는 조건 검사(docs/requirements.md 4절 조건 1~3). 실행 방법: checks/README.md
--
-- psql 전용이다. 조건마다 위반 행을 출력하고, 위반이 하나라도 있으면 오류로 끝난다(종료 코드 3).
-- 위반이 0건이면 "checks: ok"를 출력하고 종료 코드 0으로 끝난다.
-- 읽기만 한다. 세 조건을 같은 시점의 데이터로 판정하도록 REPEATABLE READ 읽기 전용 트랜잭션 하나에서 읽는다.

\set ON_ERROR_STOP on
\set QUIET on

BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;

-- 조건 1: 거래마다 원장 기록 합이 0원이다(입금 +, 출금 −).
-- 1부의 원장 거래는 계좌 두 개 사이의 이동이라 기록이 정확히 두 개다(docs/design/02-data-model-and-modules.md 4.3절).
-- 기록이 없는 거래(거절된 이동의 거래만 남음)나 세 개 이상인 거래도 위반으로 본다. 합이 0원이어도 이동 계약을 어긴 기록이다.
\echo '== 조건 1: 합이 0원이 아니거나 기록이 두 개가 아닌 거래'
SELECT t.id                                        AS transaction_id,
       t.type,
       t.source_type,
       t.source_id,
       count(e.id)                                 AS entry_count,
       coalesce(sum(e.amount) FILTER (WHERE e.amount > 0), 0) AS plus_sum,
       coalesce(sum(e.amount) FILTER (WHERE e.amount < 0), 0) AS minus_sum,
       coalesce(sum(e.amount), 0)                  AS net
FROM ledger.ledger_transaction t
LEFT JOIN ledger.ledger_entry e ON e.transaction_id = t.id
GROUP BY t.id
HAVING coalesce(sum(e.amount), 0) <> 0 OR count(e.id) <> 2
ORDER BY t.id;
\set c1 :ROW_COUNT

-- 조건 2: 계좌의 잔액 칸이 그 계좌 원장 기록의 합과 같다. 기록이 없는 계좌의 원장 합은 0원이다.
\echo '== 조건 2: 잔액 칸과 원장 합이 다른 계좌'
SELECT a.id                          AS account_id,
       a.role,
       a.owner_user_id,
       a.balance,
       coalesce(s.ledger_sum, 0)     AS ledger_sum,
       a.balance - coalesce(s.ledger_sum, 0) AS diff
FROM ledger.account a
LEFT JOIN (SELECT account_id, sum(amount) AS ledger_sum
           FROM ledger.ledger_entry
           GROUP BY account_id) s ON s.account_id = a.id
WHERE a.balance <> coalesce(s.ledger_sum, 0)
ORDER BY a.id;
\set c2 :ROW_COUNT

-- 조건 3: 시스템 계좌를 뺀 계좌의 잔액이 음수가 아니다. 검사 시점의 최종 상태만 본다.
-- 시스템 계좌는 이름으로 뺀다(지금은 이벤트 지급 계좌 하나). 새 역할이 생기면 따로 빼기 전까지 검사 대상이다.
-- 잔액 칸과 원장 합을 각각 본다. 조건 2가 깨진 상태에서도 어느 쪽이 음수인지 드러나게 한다.
\echo '== 조건 3: 잔액 칸이나 원장 합이 음수인 계좌(시스템 계좌 제외)'
SELECT a.id                          AS account_id,
       a.role,
       a.owner_user_id,
       a.balance,
       coalesce(s.ledger_sum, 0)     AS ledger_sum
FROM ledger.account a
LEFT JOIN (SELECT account_id, sum(amount) AS ledger_sum
           FROM ledger.ledger_entry
           GROUP BY account_id) s ON s.account_id = a.id
WHERE a.role NOT IN ('EVENT_PAYOUT')
  AND (a.balance < 0 OR coalesce(s.ledger_sum, 0) < 0)
ORDER BY a.id;
\set c3 :ROW_COUNT

COMMIT;

SELECT :c1 + :c2 + :c3 > 0 AS failed \gset
\if :failed
    \echo 'checks: 실패 — 조건 1 위반' :c1 '건, 조건 2 위반' :c2 '건, 조건 3 위반' :c3 '건'
    -- 종료 코드를 0이 아니게 만든다. ON_ERROR_STOP으로 여기서 멈춘다.
    DO $$ BEGIN RAISE EXCEPTION 'checks: 불변 조건 위반'; END $$;
\endif
\echo 'checks: ok — 조건 1·2·3 위반 0건'
