-- 웰컴머니 지급 대조. 송금 측정 전에 지급 계획·지급 내역·원장을 양방향으로 맞춘다.
-- 결정: docs/decisions/0002-welcome-money-ledger-schema.md 3번, 실행 방법: load/prepare/README.md
--
-- welcome-money.sql과 같은 설정값(prepare.*)으로 실행한다. 설정값이 이번 실험의 지급 계획이다.
-- 위반이 하나라도 있으면 오류로 끝난다. 그때는 송금 측정을 시작하지 않는다.
-- 읽기만 한다. 실험 준비 전용 대조이며, 조건 1~3의 판정은 checks/invariants.sql이 맡는다.
-- 측정 DB는 지급 계획 하나(이벤트 하나)로 만든다. 같은 DB에 다른 이벤트 지급이 있으면 계획 밖 지급으로 실패한다.
-- 시스템은 여러 이벤트 지급을 허용하며, 여러 계획을 한꺼번에 대조하는 방식은 후속 작업이다(2026-12-29 레포 소유자 결정).

DO
$$
DECLARE
    v_event_code      text   := current_setting('prepare.event_code');
    v_first_user_id   bigint := current_setting('prepare.first_user_id')::bigint;
    v_last_user_id    bigint := current_setting('prepare.last_user_id')::bigint;
    v_amount          bigint := current_setting('prepare.amount')::bigint;
    v_event_id        bigint;
    v_payout_account  bigint;
    v_violations      text[] := '{}';
    v_count           bigint;
BEGIN
    -- 계획 값은 준비 SQL과 같은 규칙으로 검사한다. 빈 범위나 0원 계획은 대조할 것이 없어 통과해 버린다.
    IF regexp_replace(v_event_code, '[[:space:]\u0001-\u001F\u007F-\u009F\u00A0\u00AD\u034F\u061C\u115F-\u1160\u1680\u17B4-\u17B5\u180B-\u180F\u2000-\u200F\u2028-\u202F\u205F-\u206F\u2800\u3000\u3164\uFE00-\uFE0F\uFEFF\uFFA0\uFFF9-\uFFFB\U0001BCA0-\U0001BCA3\U0001D173-\U0001D17A\U000E0001\U000E0020-\U000E007F\U000E0100-\U000E01EF]', '', 'g') = ''
       OR v_first_user_id < 1 OR v_last_user_id < v_first_user_id OR v_amount <= 0 THEN
        RAISE EXCEPTION 'welcome-money-check: 잘못된 계획 (이벤트 %, 사용자 % ~ %, 금액 %)',
            v_event_code, v_first_user_id, v_last_user_id, v_amount;
    END IF;

    SELECT id INTO v_event_id FROM reward.event WHERE code = v_event_code;
    SELECT id INTO v_payout_account FROM ledger.account WHERE role = 'EVENT_PAYOUT';
    IF v_event_id IS NULL OR v_payout_account IS NULL THEN
        RAISE EXCEPTION 'welcome-money-check: 이벤트 % 또는 이벤트 지급 계좌가 없다', v_event_code;
    END IF;

    -- 계획 → 지급 내역 → 원장: 대상마다 자기 지갑으로 계획한 금액을 정확히 한 번 받았는가.
    -- 지급 내역의 사용자와 지갑 소유자가 같아야 한다. 두 기록이 함께 다른 지갑을 가리키는 오입금도 여기서 잡는다.
    SELECT count(*) INTO v_count
    FROM generate_series(v_first_user_id, v_last_user_id) AS u (user_id)
    WHERE NOT EXISTS (
        SELECT
        FROM reward.payout p
        JOIN ledger.account w ON w.id = p.wallet_account_id AND w.owner_user_id = u.user_id
        JOIN ledger.ledger_transaction t
             ON t.source_type = 'REWARD_PAYOUT' AND t.source_id = p.id
            AND t.type = 'WELCOME_MONEY' AND t.scope_key = p.event_id
        WHERE p.event_id = v_event_id
          AND p.user_id = u.user_id
          AND p.amount = v_amount
          AND (SELECT count(*) FROM ledger.ledger_entry e WHERE e.transaction_id = t.id) = 2
          AND EXISTS (SELECT FROM ledger.ledger_entry e
                      WHERE e.transaction_id = t.id AND e.account_id = w.id AND e.amount = v_amount)
          AND EXISTS (SELECT FROM ledger.ledger_entry e
                      WHERE e.transaction_id = t.id AND e.account_id = v_payout_account AND e.amount = -v_amount)
    );
    IF v_count > 0 THEN
        v_violations := v_violations || format('계획대로 지급되지 않은 대상 %s명', v_count);
    END IF;

    -- 지급 내역 → 계획: 계획 밖 지급(다른 이벤트, 범위 밖 사용자)이 없어야 한다. 이벤트 코드 오타로 생긴 지급도 여기서 잡는다.
    SELECT count(*) INTO v_count
    FROM reward.payout p
    WHERE p.event_id <> v_event_id
       OR p.user_id NOT BETWEEN v_first_user_id AND v_last_user_id;
    IF v_count > 0 THEN
        v_violations := v_violations || format('계획 밖 지급 내역 %s건', v_count);
    END IF;

    -- 지급 내역의 사용자와 지갑 소유자가 다르다.
    SELECT count(*) INTO v_count
    FROM reward.payout p
    LEFT JOIN ledger.account w ON w.id = p.wallet_account_id
    WHERE w.owner_user_id IS DISTINCT FROM p.user_id;
    IF v_count > 0 THEN
        v_violations := v_violations || format('사용자와 지갑 소유자가 다른 지급 내역 %s건', v_count);
    END IF;

    -- 원장 → 지급 내역: 지급 내역이 없거나, 이벤트가 다르거나, 지급 내역의 지갑이 아닌 곳으로 들어간 웰컴머니가 없어야 한다.
    SELECT count(*) INTO v_count
    FROM ledger.ledger_transaction t
    WHERE t.type = 'WELCOME_MONEY'
      AND NOT EXISTS (SELECT FROM reward.payout p WHERE p.id = t.source_id AND p.event_id = t.scope_key);
    IF v_count > 0 THEN
        v_violations := v_violations || format('지급 내역 없는 웰컴머니 거래 %s건', v_count);
    END IF;

    SELECT count(*) INTO v_count
    FROM ledger.ledger_entry e
    JOIN ledger.ledger_transaction t ON t.id = e.transaction_id AND t.type = 'WELCOME_MONEY'
    LEFT JOIN reward.payout p ON p.id = t.source_id
    WHERE e.amount > 0
      AND e.account_id IS DISTINCT FROM p.wallet_account_id;
    IF v_count > 0 THEN
        v_violations := v_violations || format('지급 내역의 지갑이 아닌 곳으로 들어간 웰컴머니 %s건', v_count);
    END IF;

    -- 이벤트 지급 계좌: 측정 DB는 계획 하나로 만들므로 이 계좌에서 나간 돈은 이번 계획의 웰컴머니뿐이다.
    -- 다른 유형으로 지갑에 보낸 돈(지급 내역 없이 TRANSFER로 기록 등)도 계획 밖 지급으로 본다.
    SELECT count(*) INTO v_count
    FROM ledger.ledger_entry e
    WHERE e.account_id = v_payout_account
      AND e.type <> 'WELCOME_MONEY';
    IF v_count > 0 THEN
        v_violations := v_violations || format('이벤트 지급 계좌의 웰컴머니가 아닌 기록 %s건', v_count);
    END IF;

    SELECT count(*) INTO v_count
    FROM ledger.account a
    WHERE a.id = v_payout_account
      AND a.balance <> -(v_last_user_id - v_first_user_id + 1) * v_amount;
    IF v_count > 0 THEN
        v_violations := v_violations || format('이벤트 지급 계좌 잔액이 계획 총액 −%s원과 다름',
            (v_last_user_id - v_first_user_id + 1) * v_amount);
    END IF;

    -- 조건 1·2: 거래마다 합 0원, 잔액 칸 = 원장 합. 준비 중 지급도 포함한다.
    -- 이 대조만 단독으로 돌려도 준비가 원장을 깨뜨렸는지 드러나게 남겨 둔다. 판정 기준은 checks/invariants.sql이다.
    SELECT count(*) INTO v_count
    FROM (SELECT transaction_id FROM ledger.ledger_entry GROUP BY transaction_id HAVING sum(amount) <> 0) x;
    IF v_count > 0 THEN
        v_violations := v_violations || format('합이 0원이 아닌 거래 %s건', v_count);
    END IF;

    SELECT count(*) INTO v_count
    FROM ledger.account a
    WHERE a.balance <> (SELECT coalesce(sum(e.amount), 0) FROM ledger.ledger_entry e WHERE e.account_id = a.id);
    IF v_count > 0 THEN
        v_violations := v_violations || format('잔액 칸과 원장 합이 다른 계좌 %s개', v_count);
    END IF;

    IF cardinality(v_violations) > 0 THEN
        RAISE EXCEPTION 'welcome-money-check: event=% 위반 — %. 송금 측정을 시작하지 않는다',
            v_event_code, array_to_string(v_violations, ', ');
    END IF;
    RAISE NOTICE 'welcome-money-check: event=% users=% ok', v_event_code, v_last_user_id - v_first_user_id + 1;
END
$$;
