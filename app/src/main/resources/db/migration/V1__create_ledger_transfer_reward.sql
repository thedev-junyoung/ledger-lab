-- 1부 스키마. 모듈마다 PostgreSQL 스키마 하나를 소유하고, 모듈 사이에는 FK를 두지 않는다.
-- 설계: docs/design/02-data-model-and-modules.md, 결정: docs/decisions/0002-welcome-money-ledger-schema.md

CREATE SCHEMA ledger;
CREATE SCHEMA transfer;
CREATE SCHEMA reward;

-- ledger: 계좌, 원장 거래, 원장 기록, 잔액 -------------------------------------------

CREATE TABLE ledger.account (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    role          text        NOT NULL CHECK (role IN ('USER_WALLET', 'EVENT_PAYOUT')),
    owner_user_id bigint,
    -- 원장 기록 합계의 사본. 원장 기록과 같은 트랜잭션에서만 바꾼다.
    balance       bigint      NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now(),
    -- 사용자 지갑만 소유자가 있고, 사용자당 지갑은 하나다.
    CHECK ((role = 'USER_WALLET') = (owner_user_id IS NOT NULL)),
    UNIQUE (owner_user_id)
);

-- 이벤트 지급 계좌는 하나만 둔다.
CREATE UNIQUE INDEX account_single_event_payout ON ledger.account (role) WHERE role = 'EVENT_PAYOUT';

CREATE TABLE ledger.ledger_transaction (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    type        text        NOT NULL,
    source_type text        NOT NULL,
    source_id   bigint      NOT NULL,
    -- 업무 범위 키. 원장은 뜻을 모른다. 웰컴머니는 이벤트 ID를 넣는다.
    scope_key   bigint,
    created_at  timestamptz NOT NULL DEFAULT now(),
    -- 거래 유형마다 출처 종류가 하나로 정해진다.
    CHECK ((type = 'TRANSFER' AND source_type = 'TRANSFER')
        OR (type = 'WELCOME_MONEY' AND source_type = 'REWARD_PAYOUT')),
    CHECK ((type = 'WELCOME_MONEY') = (scope_key IS NOT NULL)),
    -- 같은 출처로 원장 거래는 최대 하나다.
    UNIQUE (source_type, source_id),
    -- 원장 기록이 거래 유형과 범위 키를 복사해 참조하기 위한 키
    UNIQUE (id, type),
    UNIQUE (id, scope_key)
);

CREATE TABLE ledger.ledger_entry (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id bigint      NOT NULL,
    type           text        NOT NULL,
    scope_key      bigint,
    account_id     bigint      NOT NULL REFERENCES ledger.account (id),
    -- 부호 있는 금액. 입금은 +, 출금은 −. 거래 안 합계는 0원이다.
    amount         bigint      NOT NULL CHECK (amount <> 0),
    created_at     timestamptz NOT NULL DEFAULT now(),
    -- 기록의 유형과 범위 키는 자기 거래의 값과 같아야 한다.
    FOREIGN KEY (transaction_id, type) REFERENCES ledger.ledger_transaction (id, type),
    FOREIGN KEY (transaction_id, scope_key) REFERENCES ledger.ledger_transaction (id, scope_key),
    CHECK ((type = 'WELCOME_MONEY') = (scope_key IS NOT NULL)),
    -- 한 거래에서 같은 계좌의 기록은 하나다.
    UNIQUE (transaction_id, account_id)
);

-- 같은 이벤트에서 같은 지갑으로 들어가는 웰컴머니 입금은 하나다. 지급 ID가 달라도 막는다.
CREATE UNIQUE INDEX ledger_entry_welcome_money_once
    ON ledger.ledger_entry (scope_key, account_id)
    WHERE type = 'WELCOME_MONEY' AND amount > 0;

CREATE INDEX ledger_entry_account_history ON ledger.ledger_entry (account_id, id);

-- 원장은 추가만 한다. 고칠 일이 생기면 반대 거래를 추가한다.
-- TRUNCATE는 행 트리거를 거치지 않으므로 실험 초기화에만 쓴다.
CREATE FUNCTION ledger.reject_ledger_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION '원장은 추가만 한다: % 를 % 할 수 없다', TG_TABLE_NAME, TG_OP;
END;
$$;

CREATE TRIGGER ledger_transaction_append_only
    BEFORE UPDATE OR DELETE ON ledger.ledger_transaction
    FOR EACH ROW EXECUTE FUNCTION ledger.reject_ledger_change();

CREATE TRIGGER ledger_entry_append_only
    BEFORE UPDATE OR DELETE ON ledger.ledger_entry
    FOR EACH ROW EXECUTE FUNCTION ledger.reject_ledger_change();

-- transfer: 송금 -----------------------------------------------------------------------

-- 송금 ID는 원장 이동을 요청하기 전에 nextval로 먼저 받는다.
CREATE SEQUENCE transfer.transfer_id_seq;

CREATE TABLE transfer.transfer (
    id              bigint      PRIMARY KEY DEFAULT nextval('transfer.transfer_id_seq'),
    -- ledger 계좌 ID. 모듈 사이 FK는 두지 않는다.
    from_account_id bigint      NOT NULL,
    to_account_id   bigint      NOT NULL,
    amount          bigint      NOT NULL CHECK (amount > 0),
    -- 거절 결과를 저장할지는 멱등성 정책에서 정한다.
    result          text        NOT NULL CHECK (result IN ('COMPLETED', 'REJECTED')),
    requested_at    timestamptz NOT NULL DEFAULT now(),
    CHECK (from_account_id <> to_account_id)
);

ALTER SEQUENCE transfer.transfer_id_seq OWNED BY transfer.transfer.id;

-- reward: 이벤트와 지급 내역 ------------------------------------------------------------

CREATE TABLE reward.event (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- 보이는 문자가 하나는 있어야 한다. 공백·제어·서식·폭 없는 문자·변형 선택자·한글 채움 문자를 지우고 남는 것이 있는지 본다.
    -- 로캘의 문자 분류는 NBSP·폭 없는 공백을 보이는 문자로 셀 수 있어 쓰지 않는다.
    code       text        NOT NULL UNIQUE CHECK (regexp_replace(code, '[[:space:]\u0001-\u001F\u007F-\u009F\u00A0\u00AD\u034F\u061C\u115F-\u1160\u1680\u17B4-\u17B5\u180B-\u180F\u2000-\u200F\u2028-\u202F\u205F-\u206F\u2800\u3000\u3164\uFE00-\uFE0F\uFEFF\uFFA0\uFFF9-\uFFFB\U0001BCA0-\U0001BCA3\U0001D173-\U0001D17A\U000E0001\U000E0020-\U000E007F\U000E0100-\U000E01EF]', '', 'g') <> ''),
    created_at timestamptz NOT NULL DEFAULT now()
);

-- 지급 ID는 원장 이동을 요청하기 전에 nextval로 먼저 받는다.
CREATE SEQUENCE reward.payout_id_seq;

CREATE TABLE reward.payout (
    id                bigint      PRIMARY KEY DEFAULT nextval('reward.payout_id_seq'),
    event_id          bigint      NOT NULL REFERENCES reward.event (id),
    user_id           bigint      NOT NULL,
    -- ledger 계좌 ID. 모듈 사이 FK는 두지 않는다. 실제 입금 지갑과는 외부 대조로 맞춘다.
    wallet_account_id bigint      NOT NULL,
    amount            bigint      NOT NULL CHECK (amount > 0),
    created_at        timestamptz NOT NULL DEFAULT now(),
    -- 같은 이벤트에서 같은 사용자는 최대 한 번 받는다.
    UNIQUE (event_id, user_id)
);

ALTER SEQUENCE reward.payout_id_seq OWNED BY reward.payout.id;

-- 앱 계정 권한 -----------------------------------------------------------------------
-- 앱은 원장을 추가만 하고 계좌는 잔액 칸만 바꾼다. TRUNCATE와 트리거 해제는 소유 계정만 할 수 있다.

GRANT USAGE ON SCHEMA ledger, transfer, reward TO ${app_role};

-- 계좌는 잔액 0원으로만 만든다. 잔액 칸은 INSERT할 수 없고 UPDATE로만 바꾼다.
GRANT SELECT ON ledger.account TO ${app_role};
GRANT INSERT (role, owner_user_id) ON ledger.account TO ${app_role};
GRANT UPDATE (balance) ON ledger.account TO ${app_role};
GRANT SELECT, INSERT ON ledger.ledger_transaction, ledger.ledger_entry TO ${app_role};

GRANT SELECT, INSERT ON transfer.transfer TO ${app_role};
GRANT USAGE ON SEQUENCE transfer.transfer_id_seq TO ${app_role};

GRANT SELECT, INSERT ON reward.event, reward.payout TO ${app_role};
GRANT USAGE ON SEQUENCE reward.payout_id_seq TO ${app_role};
