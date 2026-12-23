# 에이전트 규칙

이 레포에서 일하는 에이전트와 사람이 함께 따르는 규칙이다. `CLAUDE.md`는 이 파일의 심볼릭 링크이므로 이 파일만 고친다.

원칙: 모델은 만들고, 사람은 판단하고, 기계는 강제한다.

## 읽을 순서

송금·원장 도메인에서 정합성, 멱등성, 동시 처리를 장애 주입으로 깨뜨려 보고 고치는 Kotlin + Spring 실험 레포다.

1. `README.md`: 목표, 원칙, 도메인, 로드맵
2. `docs/requirements.md`: 기능, 업무 규칙, 깨지면 안 되는 조건(4절)
3. `docs/decisions/`: 결정 기록
4. [개발 절차와 의사결정 기준](docs/workflow.md)

이 파일과 위 문서가 어긋나면 위 문서를 믿고, 어긋난 점을 알린다.

## 작업에 따라 먼저 읽을 문서

| 작업 | 문서 |
|---|---|
| Entity, Repository, `@Transactional`, 금액·잔액을 다루는 코드 | `docs/conventions/kotlin-jpa.md` |
| 리뷰 | `docs/review.md` |
| PR 작성 | `.github/pull_request_template.md` |

## 실행과 검증

```bash
docker compose -f infra/docker-compose.yml up -d --wait   # PostgreSQL, Redpanda
./gradlew :app:bootRun                                    # 앱(8080)
./gradlew :bank-mock:bootRun                              # 가짜 은행(8081)
./gradlew :app:bootTestRun                                # docker-compose 없이 Testcontainers PostgreSQL로 앱 실행
./gradlew build                                           # 빌드, 전체 테스트(Docker 필요), ktlint 검사
./gradlew ktlintFormat                                    # 코드 스타일 자동 수정
./gradlew :app:test --tests '<클래스 이름>'                 # 테스트 하나
```

- 코드를 바꾸면 `./gradlew build`를 통과시키고 결과를 PR 본문에 적는다. 스타일 위반은 `./gradlew ktlintFormat`으로 고친다. 규칙은 `.editorconfig`(`ktlint_official`)를 따른다.
- PR은 CI(`lint`, `test`)가 통과해야 머지할 수 있다.
- 띄운 프로세스는 자기가 띄운 PID로만 끈다. `pkill -f`처럼 이름으로 고르지 않는다.
- `.env`, `.claude/settings.local.json`은 커밋하지 않는다.

## 실험

- 판정은 `docs/requirements.md` 4절 조건을 `checks/`의 검사로 한다. 검사 스크립트와 부하 시나리오는 HTTP와 SQL로만 쓴다.
- 장애는 이름 붙은 위치(예: 커밋 직후, 발행 직전)에 넣어 같은 실패를 다시 만들 수 있게 한다.
- 결과는 `experiments/TEMPLATE.md`를 복사해 `experiments/<단계>/README.md`에 가설 → 설정 → 결과 수치 → 결론 순서로 남긴다.
- 실험으로 정하기로 한 방식(예: 잔액 차감의 row lock과 조건부 `UPDATE` 비교)은 결과가 나오기 전에 규칙으로 고정하지 않는다. 정해지면 `docs/decisions/`에 남긴다.

## Git과 PR

- 작업은 이슈에서 시작한다. 일반 작업은 `.github/ISSUE_TEMPLATE/task.md`, 실험은 `.github/ISSUE_TEMPLATE/experiment.md`를 쓴다.
- 브랜치는 `main`에서 `feat|fix|docs|chore/#<이슈 번호>`로 만든다. 커밋과 PR 제목은 `[#<이슈 번호>] 한국어 제목`.
- PR base는 `main`. 본문은 `.github/pull_request_template.md`를 따른다.
- PR 하나에 목적 하나. 리팩터링과 기능, 서로 다른 결함 수정을 한 PR에 섞지 않는다.
- 운영 코드(테스트·문서 제외)가 400줄을 넘을 것 같으면 이슈를 쪼개 PR을 나눈다.
- 무엇이 원인이라고 주장할 때는 그 동작을 들여온 커밋과, 같은 실패를 다시 만드는 재현 근거(명령·결과)를 함께 적는다.
- squash merge만 쓴다. PR 본문이 `main` 이력에 남는다.
- `main` 반영은 브랜치에 `main`을 merge한다. rebase, force push, `--no-verify`, `git add .`/`-A`는 쓰지 않는다.
- 에이전트는 지시 없이 머지하지 않는다. 위험을 받아들이는 것은 레포 소유자만 한다.
- 문서, 커밋, PR, 이슈, 코드 주석은 한국어. 식별자, 경로, 명령, 기술 용어는 영어.
