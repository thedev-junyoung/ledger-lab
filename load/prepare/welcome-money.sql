-- 웰컴머니 실험 준비 배치. 이벤트 하나에서 사용자 범위에 같은 금액을 지급한다.
-- 결정: docs/decisions/0002-welcome-money-ledger-schema.md, 실행 방법: load/prepare/README.md
--
-- 설정값(prepare.*)은 PGOPTIONS나 SET으로 넘긴다.
--   prepare.event_code     이벤트 코드. 없으면 만든다
--   prepare.first_user_id  지급 대상 첫 사용자 ID
--   prepare.last_user_id   지급 대상 마지막 사용자 ID
--   prepare.amount         1인 지급액(원, 양의 정수)
--
-- DO 블록 하나가 한 트랜잭션이다. 지급 내역, 원장 양쪽 기록, 잔액 변경을 함께 반영하거나 함께 되돌린다.
-- 자동 커밋(psql 기본값)으로 실행한다. REPEATABLE READ 같은 바깥 트랜잭션 안에서 돌리면
-- 잠금을 기다린 뒤에도 앞선 배치의 결과를 보지 못해 직렬화 실패(40001)나 DB 제약 오류로 끝난다.
-- 지급 뒤에는 같은 설정값으로 welcome-money-check.sql을 실행해 계획과 대조한다.

DO
$$
DECLARE
    v_event_code     text   := current_setting('prepare.event_code');
    v_first_user_id  bigint := current_setting('prepare.first_user_id')::bigint;
    v_last_user_id   bigint := current_setting('prepare.last_user_id')::bigint;
    v_amount         bigint := current_setting('prepare.amount')::bigint;
    v_event_id       bigint;
    v_payout_account bigint;
    v_bad            bigint;
    v_created        bigint;
    v_skipped        bigint;
BEGIN
    -- reward.event의 CHECK와 같은 규칙. 공백·제어·서식·폭 없는 문자·변형 선택자·한글 채움 문자를 지우고 남는 것이 없으면 거부한다.
    -- 목록은 welcome-money-check.sql과 같다. 허용 문자 목록 방식은 이벤트 코드 식별 정책과 함께 정한다(미정).
    IF regexp_replace(v_event_code, '[[:space:]\u0001-\u001F\u007F-\u009F\u00A0\u00AD\u034F\u061C\u115F-\u1160\u1680\u17B4-\u17B5\u180B-\u180F\u2000-\u200F\u2028-\u202F\u205F-\u206F\u2800\u3000\u3164\uFE00-\uFE0F\uFEFF\uFFA0\uFFF9-\uFFFB\U0001BCA0-\U0001BCA3\U0001D173-\U0001D17A\U000E0001\U000E0020-\U000E007F\U000E0100-\U000E01EF]', '', 'g') = '' THEN
        RAISE EXCEPTION 'welcome-money: 이벤트 코드에 보이는 문자가 없다';
    END IF;
    IF v_first_user_id < 1 OR v_last_user_id < v_first_user_id OR v_amount <= 0 THEN
        RAISE EXCEPTION 'welcome-money: 잘못된 설정 (사용자 % ~ %, 금액 %)', v_first_user_id, v_last_user_id, v_amount;
    END IF;

    -- 같은 준비 배치는 한 번에 하나만 돈다. 트랜잭션이 끝나면 풀린다.
    -- 잠금이 없어도 중복 지급은 DB 제약이 막는다. 잠금은 동시 재실행이 건너뛰기로 끝나게 한다.
    PERFORM pg_advisory_xact_lock(hashtext('ledger-lab:prepare:welcome-money'));

    INSERT INTO ledger.account (role)
    VALUES ('EVENT_PAYOUT')
    ON CONFLICT (role) WHERE role = 'EVENT_PAYOUT' DO NOTHING;
    SELECT id INTO v_payout_account FROM ledger.account WHERE role = 'EVENT_PAYOUT';

    INSERT INTO reward.event (code) VALUES (v_event_code) ON CONFLICT (code) DO NOTHING;
    SELECT id INTO v_event_id FROM reward.event WHERE code = v_event_code;

    -- 지갑은 0원으로 만든다. 계좌를 만들 때는 원장 기록을 남기지 않는다.
    INSERT INTO ledger.account (role, owner_user_id)
    SELECT 'USER_WALLET', user_id
    FROM generate_series(v_first_user_id, v_last_user_id) AS user_id
    ON CONFLICT (owner_user_id) DO NOTHING;

    CREATE TEMP TABLE prepare_plan ON COMMIT DROP AS
    SELECT u.user_id, a.id AS wallet_account_id, v_amount AS amount
    FROM generate_series(v_first_user_id, v_last_user_id) AS u (user_id)
    JOIN ledger.account a ON a.owner_user_id = u.user_id;

    -- 이미 지급한 대상: 지급 내역의 금액·수취 지갑과 원장 양쪽 기록이 모두 계획과 같아야 건너뛴다.
    -- 현재 잔액은 이후 송금으로 달라질 수 있으므로 보지 않는다.
    CREATE TEMP TABLE prepare_existing ON COMMIT DROP AS
    SELECT p.user_id,
           p.amount = pl.amount
               AND p.wallet_account_id = pl.wallet_account_id
               AND EXISTS (
                   SELECT
                   FROM ledger.ledger_transaction t
                   WHERE t.source_type = 'REWARD_PAYOUT'
                     AND t.source_id = p.id
                     AND t.type = 'WELCOME_MONEY'
                     AND t.scope_key = v_event_id
                     AND (SELECT count(*) FROM ledger.ledger_entry e WHERE e.transaction_id = t.id) = 2
                     AND EXISTS (SELECT FROM ledger.ledger_entry e
                                 WHERE e.transaction_id = t.id AND e.account_id = v_payout_account AND e.amount = -pl.amount)
                     AND EXISTS (SELECT FROM ledger.ledger_entry e
                                 WHERE e.transaction_id = t.id AND e.account_id = pl.wallet_account_id AND e.amount = pl.amount)
               ) AS identical
    FROM reward.payout p
    JOIN prepare_plan pl ON pl.user_id = p.user_id
    WHERE p.event_id = v_event_id;

    SELECT count(*) INTO v_bad FROM prepare_existing WHERE NOT identical;
    IF v_bad > 0 THEN
        RAISE EXCEPTION 'welcome-money: 이벤트 %에서 계획과 다르거나 불완전한 기존 지급 %건. 배치 전체를 되돌린다', v_event_code, v_bad;
    END IF;

    -- 지급 내역 없이 원장에만 있는 같은 이벤트 입금은 건너뛸 수도, 새로 지급할 수도 없다.
    SELECT count(*) INTO v_bad
    FROM ledger.ledger_entry e
    JOIN prepare_plan pl ON pl.wallet_account_id = e.account_id
    WHERE e.type = 'WELCOME_MONEY'
      AND e.scope_key = v_event_id
      AND e.amount > 0
      AND NOT EXISTS (SELECT FROM prepare_existing x WHERE x.user_id = pl.user_id);
    IF v_bad > 0 THEN
        RAISE EXCEPTION 'welcome-money: 이벤트 %에서 지급 내역 없는 원장 입금 %건. 배치 전체를 되돌린다', v_event_code, v_bad;
    END IF;

    -- 새로 지급할 대상. 지급 ID를 먼저 받고 원장 거래의 출처로 쓴다.
    CREATE TEMP TABLE prepare_new ON COMMIT DROP AS
    SELECT nextval('reward.payout_id_seq') AS payout_id, pl.user_id, pl.wallet_account_id, pl.amount
    FROM prepare_plan pl
    WHERE NOT EXISTS (SELECT FROM prepare_existing x WHERE x.user_id = pl.user_id);

    INSERT INTO reward.payout (id, event_id, user_id, wallet_account_id, amount)
    SELECT payout_id, v_event_id, user_id, wallet_account_id, amount
    FROM prepare_new;

    INSERT INTO ledger.ledger_transaction (type, source_type, source_id, scope_key)
    SELECT 'WELCOME_MONEY', 'REWARD_PAYOUT', payout_id, v_event_id
    FROM prepare_new;

    -- 이벤트 지급 계좌 출금(−)과 지갑 입금(+). 거래마다 합이 0원이다.
    INSERT INTO ledger.ledger_entry (transaction_id, type, scope_key, account_id, amount)
    SELECT t.id, 'WELCOME_MONEY', v_event_id, x.account_id, x.amount
    FROM prepare_new n
    JOIN ledger.ledger_transaction t ON t.source_type = 'REWARD_PAYOUT' AND t.source_id = n.payout_id
    CROSS JOIN LATERAL (VALUES (v_payout_account, -n.amount), (n.wallet_account_id, n.amount)) AS x (account_id, amount);

    -- 잔액 칸은 원장 기록과 같은 트랜잭션에서 바꾼다.
    UPDATE ledger.account a
    SET balance = a.balance + n.amount
    FROM prepare_new n
    WHERE a.id = n.wallet_account_id;

    UPDATE ledger.account
    SET balance = balance - (SELECT coalesce(sum(amount), 0) FROM prepare_new)
    WHERE id = v_payout_account;

    SELECT count(*) INTO v_created FROM prepare_new;
    SELECT count(*) INTO v_skipped FROM prepare_existing;
    RAISE NOTICE 'welcome-money: event=% created=% skipped=%', v_event_code, v_created, v_skipped;
END
$$;
