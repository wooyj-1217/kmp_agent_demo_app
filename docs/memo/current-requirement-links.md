# 현재 요구사항·승인·설계 연결

이 문서는 현재 원문·승인·요구·파생 연결을 안내한다. 앞선 네 항목의 문서 정정 승인 `MEMO-LINEAGE-LINK-REPAIR`와 기존 T2 결정은 보존한다. 현재 저장 실패·복구 추적 정정본은 `MEMO-STORAGE-POLICY-TRACE-REPAIR`의 실제 사용자 응답으로 적용 승인이 연결됐으며, 독립 품질 검증은 별도로 확인한다. 추가 보완 작업 1회는 `MEMO-STORAGE-POLICY-TRACE-RETRY`에서 실제 허용됐다.

## 현재 기준을 읽는 순서

1. 사용자 원문은 [decisions.md](decisions.md)와 [design-choice.md](design-choice.md)다.
2. 최소 지원 범위는 `MEMO-SUPPORT-SCOPE-V049`의 실제 사용자 답변과 [현재 설정](../../project-settings.json)의 `support_scope`다.
3. 웹 진입점은 `MEMO-WEB-ENTRY-T2`로 승인된 [T2 제안](../guard-inputs/memo-web-entry-t2-proposal.json)의 `proposed_change`와 `development_constraints`를 적용한다. 나머지 T1 기술·DB·공통 UI·명령 범위는 유지한다.
4. 동결된 [기획](requirements.md), [설계](design.md), [개발계획](development-plan.md), [실행 절차](runbook.md), [인수 기준](acceptance.md)은 해당 시점의 원본으로 보존한다. 아래 연결표가 후속 승인과 이전 표현의 적용 순서를 설명한다.
5. 실제 검증 여부는 [최종 통합 실행 보고서](../../verification/integration/095c954b-882d-4980-960b-cc5fdb7a46f8/report.json)와 [AC별 근거](../../verification/memo-final/095c954b-882d-4980-960b-cc5fdb7a46f8/acceptance-evidence.md)를 별도로 확인한다. 승인된 지원 범위가 곧 모든 OS의 실행 통과라는 뜻은 아니다.

## 1. 지원 범위의 원본 → 요구 → 파생 연결

| 연결 | 실제 근거와 적용 내용 |
| --- | --- |
| 사용자 확정 | `MEMO-SUPPORT-SCOPE-V049`: “이 지원 범위로 확정하고 계속”. 실제 원문 연결은 [structured answer](../guard-inputs/memo-support-answer-v049.json)에 기록돼 있다. |
| 원문 식별 | `record_ordinal=4320`, `payload_sha256=0ae7b82dd04678f06e766ba6626f93e0cb2c09520b4fdd2b3d30a6c5268f1eae`; `user_input_record_ordinal=4319`, `user_input_payload_sha256=52ad99d68e6562ae0e6c7e8742bb0ba41c98a34c7160ab56cf64b7f0bed9b1d4`. 이 값은 기존 원문 식별자이며 새 승인 영수증이 아니다. |
| 요구 항목 | `PLATFORMS`: Android API 26+, iOS 16+, 최신 데스크톱·모바일 Chrome. 공통 로직 KMP, 공통 UI Compose Multiplatform, 서버 Ktor를 유지한다. macOS는 개발 호스트이며 추가 앱 타깃이 아니다. |
| 파생 항목 | `IMPLEMENT-PLATFORMS`의 상세 지원 범위는 `project-settings.json → support_scope.value`에 확정돼 있다. T2 제안 `preserved[0]`도 Android API26+, iOS16+, latest Chrome 유지를 명시한다. |
| 이전 문구의 시점 | `technical-authority.md`의 지원 범위 PROPOSED 및 `development-plan.md`의 최소 OS 제안은 후속 확정 전 동결 기록이다. 현재 지원 범위 조회는 위 답변과 CONFIRMED 설정을 우선한다. T1 최초 승인에 최소 버전이 이미 있었다고 소급하지 않는다. |
| 검증 연결 | AC-01·02·10 및 플랫폼 실행 보고서. 기존 실제 환경은 Android API36, iOS27.2, Chrome158이다. 최소 OS와 실기기 실행을 통과했다고 표시하지 않는다. |

## 2. 목록 피드백의 원본 → 설계 → 파생 연결

원문은 [design-choice.md의 목록 가독성 지적](design-choice.md#목록-가독성-지적)이다. 긴 내용이 잘린다는 지적, 메모가 많을 때의 UX 우려, 목록에서 본문 전체를 펼치는 동작에 대한 반대와 후속 A 선택을 함께 읽는다.

| 기존 사용자 피드백 | 이미 구체화된 설계 | 요구·파생 및 확인 경로 |
| --- | --- | --- |
| 왼쪽 선택 영역에서 긴 내용이 잘림 | [design.md의 크기·접근성·탐색](design.md#크기접근성탐색): 제목을 잘라 숨기지 않고 공백 없는 긴 문자열도 항목 너비 안에서 줄바꿈한다. 본문은 두 줄 미리보기다. | `DESIGN → IMPLEMENT-DESIGN`; A 방향·목록은 찾고 선택하기, 상세는 전체 읽기·편집이라는 역할에 연결된다. `acceptance.md`의 웹 가독성·목록 관측과 실제 캡처로 확인한다. |
| 메모가 많을 때 탐색 UX 우려 | 검색·개수는 스크롤 영역 밖, 목록과 편집기는 독립 스크롤. 처음 20개와 “다음 20개 더 보기”, 검색 변경 시 표시 범위 초기화, 가능한 목록 위치 유지, 새 메모는 목록 상단. | `DESIGN → IMPLEMENT-DESIGN`, AC-03·09. 검색은 표시된 20개가 아니라 전체 저장 메모에 적용하며 결과 수와 표시 수를 구분한다. 공통 검색 시험과 실제 120개 메모 검색 관측을 연결한다. |
| 목록 본문 전체보기 반대 | 목록 내부 본문 펼침을 제공하지 않는다. 선택한 메모의 전체 본문은 상세 편집기에서 읽고 수정한다. | `DESIGN → IMPLEMENT-DESIGN`; 기존 A 선택과 목록/상세 역할 분리를 그대로 유지한다. 별도 전체보기 기능을 새로 추가하지 않는다. |

이 표는 기존 설계의 연결 누락을 보완한 것이며, 시안 검토 결과를 제품 성능 검증으로 바꾸지 않는다. 실제 검증 범위는 위 AC별 근거와 각 실행 보고서를 따른다.

## 3. T2의 실제 승인 출처와 정확한 앵커

| 연결 | 현재 찾아야 할 원본 |
| --- | --- |
| 승인된 제안 | [memo-web-entry-t2-proposal.json](../guard-inputs/memo-web-entry-t2-proposal.json), SHA-256 `7a596227686de5cbfea1a190d92347cde9a57d640e70c8785c80aee319c33a81`. 정확한 앵커는 JSON 키 `proposed_change`, `development_constraints`, `preserved`다. |
| 실제 승인 답변 | `MEMO-WEB-ENTRY-T2`의 “T2 웹 진입점 변경 승인하고 계속”. [structured answer](../guard-inputs/memo-web-entry-t2-structured-answer.json)의 `record_ordinal=9502`, `payload_sha256=565c6830cc2380c2389c9f178ffdec6980eaa6ebfc842521631c7bddc27639bd`, `user_input_record_ordinal=9501`, `user_input_payload_sha256=e91f9d0a4de12efc30123993b4a90b69b4211eb9f61c064bd78d1b6c103aa6b1`로 기존 원문과 대조한다. |
| 보존된 기존 T2 승인 출처 | [실제 승인 원장](../../.harness/tasks/tasks.yaml)의 `required_questions["MEMO-WEB-ENTRY-T2"].answer`에서 기존 T2 결정을 확인한다. 상태 ANSWERED, 선택 approve, `issued_at=2026-11-19T09:30:11.969450+00:00`, `answer.validation.contract_sha256=58bd5a31a7205bc6009937f717803ca83b655644fc674c9bdf0d131cbbb9e1a9`는 기존 결정의 기록이다. 현재 canonical의 `human_authorization`은 후속 저장 정책 연결 정정본의 `MEMO-STORAGE-POLICY-TRACE-REPAIR`와 `MEMO-TECH-PREP`을 가리킨다. 질문을 열 당시의 `question-*.json` 체크포인트는 현재 답변 원장이 아니다. 승인 사실과 현재 subject의 유효성을 구분한다. |
| 기술 요구·파생 연결 | `TECHNOLOGY → IMPLEMENT-TECHNOLOGY`의 현재 기술 소스는 위 승인된 제안이다. `development_constraints`는 기계 계약, `proposed_change`는 아래 진입 동작, `preserved`는 유지 범위를 설명한다. |

수정 전 T2 서명본의 `TECH.approval.source=ORIGINAL`은 T2 승인 답변 위치를 정확히 가리키지 못했고 `TECHNOLOGY.anchor=동결할 개발 제약`은 T1 제목이었다. 새 계보 버전은 `T2-ORIGINAL`을 [실제 T2 사용자 원문](approved-t2-source.md)으로 연결하고 앵커를 실제 JSON 키로 정정한다. **기존 T2 승인 사실은 위 structured answer와 native receipt로 확인하고, 이 문서 교정본의 적용 확인은 별도 `MEMO-LINEAGE-LINK-REPAIR`로 확인한다.** 원본 제안의 `PROPOSED_NOT_APPROVED` 문자열은 승인 전 역사적 표현이므로 원본은 보존한다.

## 4. T2 진입 동작 → 개발·검증 연결

| 승인된 `proposed_change` | 현재 적용 의미 | 파생·검증 연결 |
| --- | --- | --- |
| `web_source_rule` | `main.kt`에 `ComposeViewport`와 공통 `App(...)` 호출을 요구한다. iframe 금지를 유지한다. | `TECHNOLOGY/IMPLEMENT-TECHNOLOGY → development_constraints.source_rules`의 웹 규칙과 실제 웹 진입 파일. |
| `main_kotlin` | Kotlin/JS 타깃과 `onWasmReady` 초기화 유지. DOM에 연결된 HTMLElement를 실제 ComposeViewport에 전달하고 그 안에서 `App(dependencies)` 호출. 과거 deprecated 억제 제거. | 기존 KMP/공통 Compose 소유 경계를 유지한다. Wasm 앱 타깃 전환이나 별도 HTML 제품 UI를 뜻하지 않는다. 실제 제목·본문 키보드 입력과 자동 저장 검증으로 연결한다. |
| `index_html` | `ComposeTarget` canvas를 div로 변경하고 전체 viewport 크기와 기존 로컬 서비스 워커를 유지한다. | 웹 배포 파일과 실제 새로고침·브라우저 재시작·오프라인 재실행 검증에 연결한다. |
| `preserved` 및 `authority` | Android/iOS, A 디자인, DB·동기화·개인 토큰 작업공간, 기존 명령 argv·코드 소유·과거 승인·QA 증거 유지. 공개 배포·전역 설치 제외. | T1은 이 부분에서 계속 유효하다. T2가 바꾼 웹 진입점 규칙만 T1보다 우선한다. |

따라서 동결 `runbook.md`의 T1 현행 표현과 `development-plan.md`의 CanvasBasedWindow 고정은 승인 당시 이력으로 읽는다. 현재 웹 진입점은 승인된 T2가 우선한다. 실행 명령이나 DB 정책을 바꾸는 추가 승인으로 확대하지 않는다.

## 5. 저장 실패·복구 정책의 명시적 추적

[저장 정책 연결 문서](storage-policy-trace.md)는 기존 `requirements.md`의 ‘화면과 동작’ 및 AC-06·11을 `POLICY/IMPLEMENT-POLICY.storage_flow`와 `DERIVED-POLICY`에 연결한다. 기기에 먼저 저장한 뒤 전송하기, 서버 오류 시 저장된 초안 유지, 로컬 DB 쓰기 실패 시 입력 유지·복사·재시도·이탈 경고·저장 완료 표시 및 전송 금지, 재시도 성공 후 상태 전환, 강제 종료 한계를 그대로 보존한다. 새 앱 동작·DB·명령을 도입하지 않는다.

`REQUEST`에 모든 기능과 플랫폼을 다시 기재해야 한다는 추가 QA 제약은 철회한다. 전체 원문 요구를 REQUEST·POLICY·PLATFORMS 등 대응 항목과 각 파생으로 빠짐없이 추적한다는 기존 공통 기준을 적용한다. 기존 실패 기록과 관찰 결과는 보존하며, 기준 수정 자체를 QA 통과로 취급하지 않는다.

## 보완 범위와 독립 확인

README가 이 문서를 현재 진입점으로 연결한다. `MEMO-TRACE-REPAIR`의 안내 보완 뒤 독립 QA가 반환한 `MEMO-STAGE-P.R1.R2`에서 직렬화 계보의 네 항목도 직접 정정했다. [구체 수정안](canonical-repair-proposal.md), [플랫폼·지원 원문](approved-support-source.md), [T2 원문](approved-t2-source.md)을 함께 읽는다. 기존 원문·제안·과거 승인 subject·제품 코드·과거 실행 보고서는 보존한다.

수정 전 계보 SHA-256 `4f7d2acfa92f708b46a6d265649b855457724aa4d358390b0a5157ca5d0406ee`와 네 항목 정정본 `e79664ab91d0132c76a00f9033414741a7febc797fb78a37b420203832fda3dd`의 승인·검토는 보존한다. 현재 저장 정책 정정본의 SHA-256은 `3fae2fed4927bcacf534f82792c9aeb31ec51b9076c252c8516cfa57ed332f03`다. 공식 원장의 `required_questions["MEMO-STORAGE-POLICY-TRACE-REPAIR"].answer`에서 이 정정본의 실제 승인과 현재 입력을 확인한다. `canonical-repair-proposal.md`의 승인 대기 표현은 앞선 정정안 작성 시점의 동결 기록이다. 독립 QA의 이전 후처리 잠금 충돌은 NOT_RUN/BLOCKED로 보존하며 이번 문서로 QA PASS·제품 완료를 선언하지 않는다.

## 고정 원문 위치와 상태별 검증 근거

- [고정 원문 위치 색인](../../verification/candidate-378388df/source-index.md)은 canonical의 요약형 source anchor가 가리키는 실제 제목·행·JSON 키와 고정 SHA를 명시한다. 서명된 canonical anchor 값이나 원본 파일을 수정한 자료가 아니다.
- [AC-09 개별 근거와 미검증 표](../../verification/candidate-378388df/ac09-evidence.md)는 관측된 기기 저장 실패 여정과 검색 결과 없음·동기화 상태별 안내 등 추가 실제 UI 확인이 필요한 범위를 구분한다. 매핑 보완을 UI 실행 PASS로 취급하지 않는다.
- 후보 검증과 두 배포 승인 대상의 최신 실제 상태는 [진행 보고서](../../verification/candidate-378388df/report.md)에 기록한다.
