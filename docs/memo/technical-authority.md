# 현재 기술 근거와 상태

이 문서는 현재 상태의 설명이며 사용자 원문·동결 정책·실제 native 승인 기록을 대체하지 않는다.

| 대상 | 실제 근거·현재 상태 |
| --- | --- |
| 설치 | v0.4.9, fac32431d8ee474a378fef26a8ac790f7778af65 |
| 기획 | requirements.md·decisions.md 유지. MEMO-STAGE-P.R1 DONE, 담당 반환 이슈 공식 해소 |
| 디자인 | A 선택 유지. design.md·mockup.html 해시 유지. MEMO-STAGE-D.R1 DONE |
| 기술 선택 | MEMO-TECH-T1-V047, approve, NATIVE_TEXT. 기존 사용자 입력 ordinal 2219와 event ordinal 2220 |
| 현재 승인 재검증 | v0.4.9 공식 recover-question이 REVERIFIED, approval_consumable=true로 확인. 입력은 docs/guard-inputs/memo-approval-reverify-v049.json |
| 기술 QA | MEMO-TECH-LINEAGE-RETEST / 806bdb45-2b3f-4954-9d42-2f0f6fccd84f: TQ1~3 PASS, ISSUE-005 해소 |
| 기본 시안 관측 | MEMO-PROTOTYPE-CAPTURE-QA / f37657a8-412f-4ae8-9df0-4764d8feb2a5: 실제 명령 PASS, 두 크기 PNG와 목록·검색·편집·삭제·복구 관측 |
| 시각 QA | v0.4.9 native 실행 216783ae-26b5-4df1-bb5c-87e03bf25491: 실제 이미지 전달·AQ1/AQ3 PASS, AQ2 상태별 근거 누락으로 전체 NOT_RUN. 이 과거 결과를 덮지 않음 |
| 상태 보충 | MEMO-PROTOTYPE-STATES-QA / dc5b4637-3023-436b-bdc4-4b0afd695906: 외부 실제 Chrome 명령 PASS, 두 크기 전체 상태 DOM/재시도 및 19장 PNG. 별도 읽기 전용 시각 검토가 실제 19장을 확인해 누락 보완 PASS |
| 지원 버전 | project-settings.support_scope는 PROPOSED. Android API 26+·iOS 16+를 사용자 승인으로 표시하지 않음 |
| 제품 실행 | Kotlin 소스·플랫폼 빌드·실제 DB/서버·기기 인수는 미완료. HTML 메모리 시안 검증을 승계하지 않음 |

T1 동결 자료는 decisions.md `17eb8941ddf716bdc9d2650c5a75a08a360fad848be94b3b61057f916940f2bd`, design-choice.md `99620a4909987a58399e839e40ea300467da260a50e92c5069cc32b9e2c44171`, technical-policy.md `8bdd28453b42e741a4d4c018466bf4278ef1e536f2f856664f6f96a2e1f31a55`, runbook.md `4b5593411250d9a064f81a1dfc06135d86901e176bca78bf5a6138e2b007c477`다. 과거 문서의 버전·승인 대기 문구를 수정해 원래 승인 bytes를 바꾸지 않았다. 현재 native 원장과 실제 후속 근거를 함께 읽는다.

개발계획은 development-plan.md에서 모듈·순서·정확한 검증 argv를 구체화한다. API·DB·이행·인수의 동결 계약은 api.md, migrations.md, runbook.md, acceptance.md와 project-settings.json / requirement-lineage.json을 그대로 사용한다. 계획 문서나 역할 검토로 인간 승인·제품 인수 권한을 만들지 않는다.
