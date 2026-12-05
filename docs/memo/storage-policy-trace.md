# 저장 정책과 현재 요구사항의 연결

이 문서는 기존 기획의 저장 순서와 실패·복구 동작을 현재 요구사항에 연결한다. 새 정책이나 앱 동작을 제안하지 않는다. 보완 실행은 `MEMO-STORAGE-POLICY-TRACE-RETRY`의 추가 1회 허용에 따른다. 계보 정정본의 적용 승인은 별도 `MEMO-STORAGE-POLICY-TRACE-REPAIR`에서 현재 subject와 입력을 확인하며, 실제 상태는 공식 답변 원장에서 조회한다.

## SP1 — 원문과 요구·파생의 대응

| 요구 | 실제 출처와 파생 연결 |
| --- | --- |
| REQUEST | [사용자 결정](decisions.md)의 메모 앱·이전 브랜치/작업 비참조 → REQUEST/IMPLEMENT-REQUEST. 기능과 플랫폼의 상세는 아래 각각의 요구로 추적한다. 특정 ID에 같은 내용을 중복 기재하도록 요구하지 않는다. |
| PLATFORMS | [실제 지원 범위 원문](approved-support-source.md)과 CONFIRMED 설정 → PLATFORMS/IMPLEMENT-PLATFORMS. Android API26+·iOS16+·최신 Chrome, KMP 공통 로직·Compose 공통 UI·Ktor를 보존한다. |
| POLICY | [기획 선택 원문](decisions.md), [기존 기획](requirements.md)의 기획 검토 항목·화면과 동작·AC-06/11 → POLICY/IMPLEMENT-POLICY. 아래 JSON은 기존 기능·저장 스택과 실패 동작을 함께 명시한다. |
| DESIGN | [사용자 피드백과 A 선택](design-choice.md), [동결 설계](design.md), [네 항목 정정안](canonical-repair-proposal.md) → DESIGN/IMPLEMENT-DESIGN. 긴 제목·대량 목록·목록/상세 역할의 연결을 보존한다. |
| HARNESS | [기존 버전 선택 원문](design-choice.md) → HARNESS/IMPLEMENT-HARNESS. 당시 선택과 현재 설치 v0.4.15를 구분한다. |
| TECHNOLOGY | [실제 T2 원문](approved-t2-source.md), [승인된 T2 제안](../guard-inputs/memo-web-entry-t2-proposal.json)의 development_constraints/proposed_change/preserved → TECHNOLOGY/IMPLEMENT-TECHNOLOGY. 기존 승인·DB·소유·명령을 유지한다. |

정정된 계보 파일 SHA-256은 `3fae2fed4927bcacf534f82792c9aeb31ec51b9076c252c8516cfa57ed332f03`다. DERIVED-POLICY는 기존 `docs/memo/requirements.md`의 SHA-256 `d5d84c0befcebe2ef619a28c7d0cc4f1457d67364b51a65c77e3069da26e89e9`를 가리킨다. 이 AGENT_DERIVED 문서를 사용자 원문으로 승격하지 않는다. 계보의 전체 값과 source 파일에 대한 실제 사람의 승인은 위 별도 질문의 native 기록으로 확인한다.

## SP2 — 기존 저장·실패 정책의 정확한 값

원문은 [기획의 화면과 동작](requirements.md#화면과-동작)과 AC-06·11이다. POLICY와 IMPLEMENT-POLICY에 아래 동일 객체를 연결한다. 기존 기능·토큰 작업공간·충돌 사본·DB·공개 배포 제외를 보존한다.

```json
{
  "features": [
    "create",
    "edit",
    "delete",
    "search",
    "autosave",
    "offline_edits",
    "sync"
  ],
  "workspace": "personal private token workspace",
  "conflict": "preserve both contents using conflict/recovery copies",
  "server_database": "PostgreSQL + Exposed SQL DSL(JDBC) + Flyway",
  "client_database": "SQLite + SQLDelight",
  "web_persistence": "separately verify persistent web storage; in-memory alone is insufficient",
  "public_deployment": false,
  "storage_flow": {
    "reference": {
      "path": "docs/memo/requirements.md",
      "anchor": "화면과 동작; AC-06; AC-11",
      "sha256": "d5d84c0befcebe2ef619a28c7d0cc4f1457d67364b51a65c77e3069da26e89e9"
    },
    "save_order": "입력을 먼저 기기에 저장하고 서버로 전송한다.",
    "server_failure": "서버 오류가 나도 기기에 저장된 초안을 유지한다.",
    "local_write_failure": {
      "message": "기기에 저장하지 못했습니다",
      "retain_latest_input_in_current_process": true,
      "offer_retry": true,
      "offer_text_copy": true,
      "mark_saved": false,
      "send_to_server": false,
      "navigation": "화면 내 메모 전환·뒤로 이동은 미저장 경고와 함께 유지/다시 저장/버리고 이동 중 선택하게 한다.",
      "recovery": "재시도 성공 후에만 영속 저장 완료와 동기화 대기로 전환한다.",
      "browser_exit": "브라우저 닫기에는 지원되는 이탈 경고를 사용한다.",
      "limitation": "운영체제 강제 종료·탭 강제 종료·장치 전원 차단 시 DB에 기록되지 않은 입력의 복구는 보장할 수 없으며, 이 한계를 오류 안내에 명시한다."
    }
  }
}
```

서버 단절과 로컬 쓰기 실패는 구별한다. 서버 오류 때는 기기에 저장된 초안을 유지한다. 로컬 DB 쓰기 실패 때는 프로세스의 최신 입력을 유지하고 복사·재시도·이탈 경고를 제공하며 저장 완료 표시와 서버 전송을 금한다. DB 기록 전에 강제 종료된 입력의 복구는 보장하지 않는다는 기존 한계도 유지한다.

## SP3 — 인수 기준과 실제 검증의 대응

| 기준 | 기존 실행 증거와 이번 확인 범위 |
| --- | --- |
| AC-06 | [통합 실행](../../verification/integration/095c954b-882d-4980-960b-cc5fdb7a46f8/report.json)과 [웹 관측](../../verification/browser/2026-11-21T19-04-18-625Z-b84e578c-94bc-44b8-9065-919258f723d6/product-observations.json)의 단절 편집·재연결·중복 방지. |
| AC-11 | [Android 실행](../../verification/android/062888931ee64204b2f7afd99c70e5d9/report.json), [iOS 실행](../../verification/ios/2572e080767e44a187e96bccf4c42cef/report.json), 위 웹 관측의 실제 쓰기 실패 주입·입력 보존·복사·취소·재시도·다시 열기. |
| AC-01~11 전체 | [기존 인수 대응표](../../verification/memo-final/095c954b-882d-4980-960b-cc5fdb7a46f8/acceptance-evidence.md). 공통 28·실제 PostgreSQL 서버 5·웹 16 및 플랫폼 실행 원본과 구분해 읽는다. |

이 문서 작성은 기존 기기 시험을 새로 실행했다는 뜻이 아니다. 기존 실행 환경은 Android API36 에뮬레이터, iOS27.2 시뮬레이터, 데스크톱 Chrome158이며 최소 OS·물리 기기·실제 모바일 Chrome 실행을 입증하지 않는다. iOS OS PB13 토큰 붙여넣기 실패와 실제 수동 입력 검증도 구분한다.

이전 독립 검토의 원본 결과와 [후처리 실패 기록](../../verification/qa/failures/6a560ff8-0f78-4ee0-8803-0fcc764ad44c/report.json)은 보존한다. 후처리 잠금 충돌로 공식 QA는 NOT_RUN/BLOCKED였으며 이번 문서로 PASS로 바꾸지 않는다. 이번 정정본의 품질은 수정된 기준의 별도 독립 요구사항 QA, 담당 이슈 해소 검토와 후속 앱 실행·캡처 검토로 증명한다.
