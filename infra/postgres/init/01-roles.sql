-- DB 계정을 소유 계정과 앱 계정으로 나눈다.
-- 소유 계정: Flyway migration과 실험 초기화(TRUNCATE)에 쓴다. 테이블과 트리거를 소유한다.
-- 앱 계정: 앱과 실험 준비 SQL이 쓴다. migration이 준 권한만 가진다(원장 추가, 잔액 칸 갱신).
--
-- 빈 볼륨으로 처음 뜰 때 docker-entrypoint-initdb.d에서 자동 실행된다.
-- 이미 만든 볼륨에는 자동 실행되지 않으므로 기존 superuser로 직접 실행한다. 여러 번 실행해도 결과가 같다.
--   docker compose -f infra/docker-compose.yml exec -T postgres \
--     psql -v ON_ERROR_STOP=1 -U ledger_lab -d ledger_lab -f /docker-entrypoint-initdb.d/01-roles.sql

DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ledger_owner') THEN
        CREATE ROLE ledger_owner LOGIN PASSWORD 'ledger_owner';
    END IF;
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ledger_app') THEN
        CREATE ROLE ledger_app LOGIN PASSWORD 'ledger_app';
    END IF;

    -- 소유 계정은 모듈 스키마를 만들고, Flyway 이력 테이블을 public에 둔다.
    EXECUTE format('GRANT CREATE ON DATABASE %I TO ledger_owner', current_database());
    GRANT CREATE ON SCHEMA public TO ledger_owner;

    -- 계정을 나누기 전에 앱이 기존 계정으로 Flyway를 실행했으면 이력 테이블이 남아 있다.
    -- 소유 계정이 이어서 기록할 수 있게 소유자를 넘긴다.
    IF to_regclass('public.flyway_schema_history') IS NOT NULL THEN
        ALTER TABLE public.flyway_schema_history OWNER TO ledger_owner;
    END IF;
END
$$;
