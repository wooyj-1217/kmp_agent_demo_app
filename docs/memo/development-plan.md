# 메모 앱 개발계획

대상은 MEMO-STAGE-DEVPLAN.R1이다. 현재 기획 MEMO-STAGE-P.R1과 디자인 MEMO-STAGE-D.R1은 DONE이다. 기존 T1·A 선택·캡처·기술 QA를 유지하며 제품 Kotlin 소스는 아직 작성하지 않았다. 이 문서는 구현 전 계획이고 실행 성공 보고서가 아니다.

## SV1 — 모듈과 소유 경계

| 경로 | 책임 | 의존 |
| --- | --- | --- |
| shared | Kotlin 공통 메모·리비전·변경 DTO와 검색·정렬·순수 충돌 판단 규칙. 서버에서 공유 DTO/규칙을 쓰도록 JVM 타깃도 구성 | kotlinx.serialization. Compose·클라이언트 저장/전송 계층에 의존하지 않음 |
| composeApp/src/commonMain | 공통 Compose App, 목록/상세·검색·자동 저장·오류·삭제/이탈 UI. 저장/동기화 인터페이스·조정, SQLDelight 클라이언트 저장소와 Ktor client 어댑터 | shared, Compose, coroutines, SQLDelight, Ktor client |
| composeApp/src/androidMain | Android SQLite 드라이버 및 Keystore를 이용한 토큰 저장 어댑터 | Android 플랫폼 API |
| composeApp/src/iosMain | Native SQLite·Keychain 어댑터와 MainViewController | iOS 플랫폼 API |
| composeApp/src/jsMain | 웹 진입점·비동기 SQLite worker 드라이버·IndexedDB 영속 이미지 연결. 토큰은 sessionStorage | Kotlin/JS, SQL.js worker, 브라우저 API |
| androidApp | MainActivity에서 공통 App 호출, manifest·debug 로컬 서버 접근 및 APK 구성 | composeApp |
| iosApp | SwiftUI에서 MainViewController 연결, Xcode 프로젝트·시뮬레이터 빌드 | composeApp framework |
| server | Ktor/JVM HTTP·토큰 검증, Exposed JDBC 쿼리와 PostgreSQL 트랜잭션, Flyway 이행 | shared DTO, Ktor, Exposed, PostgreSQL, Flyway |
| 루트 Gradle·gradle·tools·qa-tools·compose.yaml | 버전/빌드·로컬 의존 준비·실행·증거 수집. 사용자 제품 흐름에 검증용 조작 UI를 넣지 않음 | T1의 integration 소유 경로 |

UI 소유는 `composeApp/src/commonMain → kmp`, Android/iOS/web은 같은 `App()`을 사용한다. Android/iOS에 별도 기능 UI를 복제하거나 웹을 iframe/WebView로 대체하지 않는다. SQLDelight 생성 DB·저장 어댑터는 클라이언트 모듈에 두어 서버의 공유 DTO 의존이 UI/클라이언트 DB 드라이버를 요구하지 않게 한다.

고정 진입점은 Android `androidApp/src/main/kotlin/com/yeobaek/memo/MainActivity.kt`, iOS `composeApp/src/iosMain/kotlin/com/yeobaek/memo/MainViewController.kt`와 `iosApp/iosApp/YeobaekApp.swift`, 웹 `composeApp/src/jsMain/kotlin/com/yeobaek/memo/main.kt`다. 서버는 `server/src/main/kotlin/com/yeobaek/memo/server/Application.kt`다. T1의 소스 필수/금지 패턴은 그대로 적용한다.

## 저장·동기화 책임

- UI 편집 상태와 마지막 영속 저장값을 구분한다. 로컬 쓰기 실패 시 입력을 메모리에 유지하고 미저장·재시도·복사·이탈 경고를 제공한다. 실패한 내용을 서버 전송 대상으로 확정하지 않는다.
- SQLDelight 트랜잭션으로 메모·localVersion·dirty/outbox 상태를 함께 기록한다. 자동 저장과 전송은 직렬화하며, 전송 중 이후 편집은 응답으로 지우지 않는다.
- 웹은 실제 SQLite를 사용하고 IndexedDB에 저장된 이미지가 성공해야 영속 저장 완료로 간주한다. worker의 SQLDelight 프로토콜, 트랜잭션 경계, 재시작·쓰기 실패·마이그레이션·여러 탭 직렬화를 검증한다. 메모리/LocalStorage 대체로 합격시키지 않는다.
- 서버는 api.md의 workspace 잠금·리비전·opId 멱등·동시 수정 및 수정/삭제 사본 보존을 PostgreSQL 트랜잭션으로 구현한다. 클라이언트 시각으로 충돌을 결정하지 않는다.
- Flyway와 SQLDelight `.sqm`을 실제 데이터 이행에 사용한다. 테스트 편의를 위한 DB 재생성으로 기존 데이터 보존 시험을 대신하지 않는다.

## SV2 — 필수 의존과 구현 순서

아래는 구현 작업에 연결할 순차 계획이다. 아직 실행되거나 완료된 작업이 아니다. 기본 담당은 메인이며 병렬 위임을 선언하지 않는다.

| 단계 | 필수 선행 | 산출·완료 기준 |
| --- | --- | --- |
| I1 빌드 골격·로컬 준비 | 세 문서 단계 검토와 공식 구현 착수 허가 | Gradle wrapper/버전 카탈로그·세 플랫폼 진입점·JVM server·최소 공유 App·tools/dev.py 준비. 승인 명령의 실제 task 이름/호환성 확인 |
| I2 공통 도메인·DTO | I1 | shared의 메모·검색·정렬·리비전 DTO/순수 충돌 규칙과 composeApp의 클라이언트 CRUD·outbox 버전 모델. 아래 명시한 composeApp/commonTest에서 실제 shared 규칙을 호출하는 의미 있는 시험 |
| I3 서버·DB | I2 DTO | 실제 토큰 검증·Flyway·Exposed·PostgreSQL API. 리비전 순서/멱등/충돌/삭제-편집 보존 및 인증 실패 시험 |
| I4 클라이언트 영속성 | I1, I2 | Android/iOS SQLite와 웹 SQLite+IndexedDB 구현. 쓰기 실패·재시작·이행·복수 탭 시험. 웹 worker 프로토콜은 이 단계 초기에 실제 확인 |
| I5 공통 UI·동기화 | I2, I4; 실제 동기화에는 I3 | A 목록/상세, 20개 점진 표시·전체 검색, 자동 저장·미저장 보호, 전송/오류/충돌 표현. 서버 어댑터와 동기화 연결 |
| I6 플랫폼 통합·검증 도구 | I3, I4, I5 | Android APK/에뮬레이터, iOS Xcode/시뮬레이터, 웹 배포 디렉터리/실제 브라우저, Node CDP product runner와 integration-smoke 준비 |
| I7 인수·독립 QA | I6 | acceptance.md AC-01~11 실제 증거, 두 클라이언트 동기화·실패/복구·충돌·데이터 이행 및 독립 재검토 |

I3와 I4는 계약상 분리 가능하지만, 실제 위임이 필요하면 별도 소유·예산·입출력 계획을 먼저 등록한다. 순차 순서를 모두 불필요한 코드 의존으로 바꾸지 않는다. 공유 DTO/API 또는 승인된 기술 정책이 달라져야 하면 변경 근거와 영향을 먼저 검토한다.

공통 시험의 소유 경로는 `composeApp/src/commonTest`다. 이 시험은 실제 shared의 검색·정렬·리비전·순수 충돌 규칙을 import해 AC 예시와 경계값을 검증하며, 구현을 복제하거나 의존 모듈의 test task가 자동 실행된다고 가정하지 않는다. 승인된 `:composeApp:testDebugUnitTest`와 `:composeApp:iosSimulatorArm64Test`가 이 소스셋의 시험을 실행하도록 I1에서 연결한다. 서버 DTO 직렬화/역직렬화와 실제 shared 충돌 규칙의 사용은 `server/src/test`에서 검증하고 `:server:test`에 연결한다. 웹에서는 `--product`/`integration-smoke`의 실제 입력·검색·새로고침 시나리오로 공통 규칙과 영속성의 브라우저 동작을 추가 확인한다. 승인되지 않은 `:shared:*Test` 명령을 조용히 추가하지 않는다.

## SV3 — 검증 명령과 생성 순서

명령 argv는 T1과 같으며 셸 연결이나 임의 실행기를 추가하지 않는다. I1 전에는 gradlew·tools/dev.py, I6 전에는 제품용 qa-tools runner가 없으므로 현재 실행 성공을 주장하지 않는다. 이 파일들의 생성 책임을 위 단계에 연결했다. 후보 의존 버전은 T1 기술 문서의 제안값에서 시작해 실제 호환성/다운로드 무결성을 확인하고 중앙 버전 카탈로그에 고정한다.

| 명령 | 생성 책임·검증 목적 |
| --- | --- |
| `rtk proxy python3 tools/dev.py bootstrap` | I1: 설치된 도구 탐지와 필요한 프로젝트 로컬 의존 준비. 전역 설치·사용자 도구 덮어쓰기·공개 배포 제외 |
| `rtk proxy sh gradlew :androidApp:assembleDebug :composeApp:testDebugUnitTest` | I1 task 구성, I2~I6: Android 컴파일과 공통/클라이언트 로직 시험 |
| `rtk proxy python3 tools/dev.py android-smoke` | I6: 실제 에뮬레이터 앱 실행·드라이브·캡처·정리. 빌드만으로 대체하지 않음 |
| `rtk proxy sh gradlew :composeApp:iosSimulatorArm64Test` | I1 task 구성, I2~I6: iOS 시뮬레이터 타깃 시험 |
| `rtk proxy xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator -configuration Debug -destination "generic/platform=iOS Simulator" CODE_SIGNING_ALLOWED=NO build` | I1 Xcode 프로젝트 구성, I6: 실제 iOS 통합 빌드 |
| `rtk proxy sh gradlew :composeApp:jsBrowserDevelopmentExecutableDistribution :server:test` | I1 task 구성, I3~I6: 실제 웹 산출물 및 서버 시험 |
| `rtk proxy node qa-tools/browser-check.mjs --prototype` | 기존 격리 QA에서 실제 사용한 도구를 I6에 통합 소유 경로로 인계. HTML 시안 증거와 제품 증거 구분 |
| `rtk proxy node qa-tools/browser-check.mjs --product` | I6: 실제 Compose 웹 실행·키보드/포인터·화면 캡처·새로고침/재시작 영속성 및 장애 복구. 시안 DOM을 제품 UI로 가장하지 않음 |
| `rtk proxy python3 tools/dev.py integration-smoke` | I6: 실제 PostgreSQL/Ktor·두 클라이언트 동기화·충돌/인증/영속성·이행 시험. 실제 iOS UI 드라이브·캡처·프로세스 정리도 이 명령에 포함 |
| `rtk proxy open docs/memo/prototype/index.html` | 기존 시안의 로컬 열기. 실제 제품 실행이나 UI 검증 통과의 대체가 아님 |

시뮬레이터·브라우저·서버는 실행별 별도 프로필/포트와 소유 PID를 기록하고 자신이 시작한 자원만 정리한다. 도구 부재·권한·네트워크 실패는 NOT_RUN/BLOCKED로 기록한다. 실제 제품 실패와 구별하고 선택 플랫폼을 조용히 제외하지 않는다. Android/iOS 실제 드라이브와 웹 영속성·동기화 인수는 아직 NOT_RUN이다.

## 호환성 위험과 범위 경계

T1이 지정한 웹 `CanvasBasedWindow`는 현재 공식 문서에서 deprecated로 표시된다([1.9.3 변경 사항](https://kotlinlang.org/docs/multiplatform/whats-new-compose-190.html)). 승인된 필수 패턴은 그대로 유지하며 I1에서 실제 컴파일을 확인한다. 더 새로운 진입점이나 Wasm 타깃으로 바꿔야 한다면 T1 변경으로 명시하고 몰래 바꾸지 않는다. 제안된 최소 OS 버전은 아직 PROPOSED다.

최종 완료는 위 명령 존재·계획 문서가 아니라 실제 산출물과 AC-01~11의 실행 증거 및 독립 QA로 판단한다. 공개 배포·계정/공유·첨부·태그·휴지통 UI·AI 기능은 추가하지 않는다. 현재 단계 검토 통과와 제품 구현 착수 허가·플랫폼 인수는 별개다.
