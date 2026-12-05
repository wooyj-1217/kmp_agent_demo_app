# 메모 앱 실행·검증 계획

현재는 실행 가능한 앱 코드가 없는 준비 단계다. 아래 명령은 구현할 모듈·드라이버의 정확한 인수 계약이며 실행 결과는 NOT_RUN이다. 명령 목록·소스 경로·타깃은 technical-policy.md의 전체 개발 제약 JSON을 그대로 따른다. 여기서 다른 스택이나 명령으로 대체하지 않는다.

## 원본 요구와 기술 정책 대응

현재 요청·플랫폼·정책 원문은 decisions.md, 목록/상세 수정과 A 선택은 design-choice.md, 구체화한 기술 제안은 technical-policy.md다. requirements.md AC-01~11을 유지하고 design.md와 prototype/system.md의 A 표현을 적용한다. 이전 브랜치·작업내역을 구현 입력으로 사용하지 않는다. 설치된 하네스는 v0.4.6이며 source/ref를 자동 변경하지 않는다.

## 준비와 실행 순서

1. native 기술 승인·독립 원본 대조·현재 단계 검토와 ready/begin을 통과한 뒤 소스를 작성한다.
2. tools/dev.py bootstrap으로 프로젝트 내부 Gradle wrapper·필요한 캐시를 준비한다. 네트워크/OS 승인은 별도이며 전역 패키지 설치나 훅 변경은 하지 않는다. 시스템의 Android SDK·Xcode·JDK·Chrome·PostgreSQL 가용성을 점검한다.
3. 로컬 격리 PostgreSQL 또는 compose.yaml로 정의할 개발 DB를 준비한다. DATABASE_URL, DATABASE_USER, DATABASE_PASSWORD, MEMO_TOKEN, MEMO_ALLOWED_ORIGINS 등의 값은 로컬 환경으로 전달하며 저장소·로그에 비밀을 넣지 않는다. 값이 없으면 명시적 오류로 중단한다.
4. 서버 테스트·Flyway 적용 후 로컬 Ktor 서버를 기동하고 /health 및 인증 실패를 확인한다. 기본 바인딩은 로컬 개발 호스트이며 외부 게시·배포를 하지 않는다.
5. Android 빌드·단위 시험·실제 에뮬레이터 smoke, iOS simulator 시험·Xcode 빌드, 웹 배포물 빌드·실제 브라우저 smoke를 각각 수행한다. 설치하지 않은 SDK·시뮬레이터를 존재한다고 가정하지 않는다.
6. tools/dev.py integration-smoke로 실제 PostgreSQL·Ktor와 두 클라이언트의 저장→재조회→재시작 유지·오프라인 복구·충돌·멱등을 확인한다. 코드 상태와 명령 시작/종료·exit code·출력 해시·스크린샷을 verification/ 아래에 보존한다.

## 시안·브라우저 검증

open docs/memo/prototype/index.html은 사용자에게 A 시안을 표시하기 위한 로컬 실행이다. qa-tools/browser-check.mjs --prototype은 실제 Chrome·임시 프로필·로컬 시안을 사용해 DOM·스크롤·검색·목록 선택·삭제 확인·미저장 이탈을 검증하고 PNG와 JSON 근거를 생성한다. --product는 같은 범위를 실제 KMP 웹 배포물·서버로 확장한다. 모델이 스크립트를 읽거나 파일을 만든 것만으로 브라우저 실행 PASS를 선언하지 않는다.

기존 macOS Chrome crash report는 _RegisterApplication/TransformProcessType 단계의 SIGABRT를 가리킨다. 기존 독립 worker는 workspace-write sandbox에서 실행됐다. 이 둘은 앱 HTML 실행 전에 기동이 실패했다는 근거이며, sandbox를 유일한 확정 원인으로 단정하지 않는다. 승인된 argv를 관리 wrapper/QA command 경로에서 실제 수행하고 같은 환경 밖/안 결과를 대조한다. 워커 sandbox·guard·설치본을 임의 변경하지 않는다.

## 중단·정리

시험 드라이버가 시작한 PID·포트·프로필·격리 DB만 소유하고 종료 때 해당 자원만 정리한다. 사용자 브라우저 프로필·기존 앱 데이터·기존 DB를 삭제하지 않는다. 권한·환경·명령 실패를 앱 결함과 구별하고 원본 로그를 남긴다. 앱 기능·실제 플랫폼·서버 연동·공식 인증의 결과를 구분한다.
