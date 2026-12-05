# 기획 보완 검토 — v0.4.9 재개

대상은 `MEMO-STAGE-P.R1`과 반환 이슈 `ISSUE-a3dd278c-8bda-4b4a-a8e7-61b039beb5e4`다. 기존 기획·A 선택·기술 승인·실제 캡처를 유지한다. 원본 기획이나 동결 T1 파일을 새 요구로 바꾸지 않았다.

## 반환 원인과 실제 보완

에이전트가 `project-settings.json` 전체를 CONFIRMED로 전환하면서 T1에 없는 Android API 26+·iOS 16+ 최소 지원 버전까지 사용자 승인으로 표시했다. 독립 기술 QA가 이를 ISSUE-005로 반환했다. 현재 `support_scope.status`는 PROPOSED이며, 이유에 승인 범위 밖 최소 버전이라는 점을 명시했다. 최소 지원 버전은 아직 호환성 검증 전 제안이다. 나머지 동결 기술 값은 그대로다.

수정 후 독립 실행 `MEMO-TECH-LINEAGE-RETEST / 806bdb45-2b3f-4954-9d42-2f0f6fccd84f`는 TQ1·TQ2·TQ3 모두 PASS로 판정했고 ISSUE-005를 명시적으로 재검토해 해소했다. 이 보완 단계의 반환 이슈는 그 오류를 단계로 전달한 별도 기록이므로, 담당 review에서 현재 산출물에 연결된 근거로 공식 `resolve-issue`를 수행한 뒤 정상 단계 검토를 완료한다.

## 기준별 대조

| 기준 | 현재 확인 | 독립 근거 |
| --- | --- | --- |
| SP1 요구사항·원문 | 메모 앱, Android/iOS/web, KMP·Compose·Ktor, 비공개 작업공간, 오프라인·충돌 사본과 A 목록/상세 역할 유지. 과거 앱 구현을 입력으로 사용하지 않음 | 기존 기획 QA QP1 및 현재 기술 재검토 TQ1 |
| SP2 범위·정책 | 로컬 쓰기 실패의 입력 유지·복사·재시도·이탈 경고, 검색 경계 규칙 유지. 승인되지 않은 최소 OS 버전의 확정 표시를 철회 | 기존 QP2 및 현재 TQ2·TQ3, ISSUE-005 해소 |
| SP3 수용 기준 | AC-01~11과 플랫폼 영속성·동기화·충돌·인증·오류·마이그레이션 검증 계획 유지. 실제 플랫폼 실행 완료와 구분 | 기존 QP3 및 현재 TQ2 |

원본 기획은 `requirements.md` SHA-256 `d5d84c0befcebe2ef619a28c7d0cc4f1457d67364b51a65c77e3069da26e89e9`, 결정 원문은 `decisions.md` SHA-256 `17eb8941ddf716bdc9d2650c5a75a08a360fad848be94b3b61057f916940f2bd`를 유지한다.

기존 독립 기획 근거: `verification/qa/MEMO-PLAN-RETEST/428eb033-d039-4539-9d2d-c38f5034291e/report.json`.

현재 독립 보완 재검토: `verification/qa/MEMO-TECH-LINEAGE-RETEST/806bdb45-2b3f-4954-9d42-2f0f6fccd84f/report.json`.

## 승인·실행 상태의 구분

T1의 실제 native 선택은 v0.4.8 공식 명령으로 MEMO-TECH-T1-V047, `approve`, NATIVE_TEXT 응답으로 검증됐으며 v0.4.9에서도 ANSWERED 상태를 유지한다. 과거 동결 문서의 ‘승인 대기’ 표현은 당시 기록이고 현재 승인 원장을 대체하지 않는다. 설치 버전은 v0.4.9 / `fac32431d8ee474a378fef26a8ac790f7778af65`다.

실제 HTML 시안 캡처·프로그래밍된 조작 검증은 별도 `MEMO-PROTOTYPE-CAPTURE-QA`에서 PASS다. 이는 메모리 시안의 관측이며 Compose 제품, 실제 DB·서버 동기화나 Android·iOS 실행 검증이 아니다. 독립 시각 QA는 v0.4.9에서 재실행 중이다. 제품 Kotlin 소스와 개발계획 단계 검토는 아직 미완료다. 기획 보완 해소로 전체 제품 완료나 소스 착수 허가를 주장하지 않는다.
