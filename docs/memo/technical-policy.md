# 메모 앱 기술 계약 초안 T1

이 문서는 기획·A 디자인 선택을 재승인하는 문서가 아니다. 구현 전에 동결할 모듈·저장·진입점·실행 명령의 전체 기술 범위를 제안한다. 아직 사용자 기술 승인과 독립 requirements QA는 미완료다. 실제 제품 소스·빌드·서버 동기화는 NOT_RUN이다.

## 현재 확정과 제안의 경계

확정: KMP 공통 로직·Compose 공통 UI, Android·iOS·웹, Ktor 서버 동기화, 개인 토큰 작업공간, PostgreSQL·Exposed·Flyway와 SQLite·SQLDelight, 오프라인 편집 및 충돌 사본, A 방향과 목록/상세 역할 분리.
제안: 아래 실제 모듈·진입 파일·소스 소유 경로와 정확한 명령, 웹 SQLite 이미지의 IndexedDB 영속 보존, 지원 환경과 토큰 보관 위치. 문서의 상태 문자열만으로 승인이나 착수 허가를 만들지 않는다.

## 모듈과 데이터 경계

- shared: 순수 데이터 모델·직렬화 DTO·충돌 및 검색 규칙. UI·플랫폼 API와 서버 DB를 참조하지 않는다.
- composeApp: commonMain의 공유 화면·상태·저장/동기화 인터페이스 및 공통 SQLDelight 스키마. Android/iOS/JS의 플랫폼 진입과 드라이버·HTTP 엔진·토큰 보관만 분리한다.
- androidApp: Android 진입과 공통 App 호출. iosApp: SwiftUI 진입과 공통 ComposeUIViewController 호출. 웹은 Kotlin/JS IR + Compose Canvas 공통 UI를 사용하고 별도 HTML 제품 UI나 WebView로 대체하지 않는다.
- server: Ktor HTTP·토큰 확인·서버 검증·PostgreSQL 트랜잭션·리비전·멱등 처리. Exposed SQL DSL(JDBC), Flyway SQL 마이그레이션을 사용한다.
- 웹 SQLDelight의 비동기 WebWorkerDriver 및 sql.js 기반 SQLite를 IndexedDB에 내보내고 다시 불러오는 영속 계층을 둔다. IndexedDB 트랜잭션 완료 전에는 기기 저장 완료를 표시하지 않는다. 저장 거부·용량 부족 시 입력을 메모리에 유지하고 AC-11의 실패·복구 흐름을 적용한다. 인메모리 DB만으로 새로고침 보존을 충족했다고 표시하지 않는다. 다중 탭의 쓰기는 Web Locks 등 origin 단위 직렬화로 기존 SQLite 이미지를 덮어쓰지 않게 검증한다.
- Android 토큰은 Keystore로 보호한 앱 저장소, iOS는 Keychain, 웹은 sessionStorage에 둔다. 웹 새 탭/세션에서는 다시 연결할 수 있다. 서버 URL은 비밀이 아니며 일반 설정에 보존할 수 있다. 토큰을 URL·로그·메모 DB에 넣지 않는다.

## 버전과 환경

초기 구현 검토 후보: Kotlin 2.2.21, Compose Multiplatform 1.9.3, Gradle 8.14, AGP 8.11.1, SQLDelight 2.1.0, Ktor 3.3.3. 서버 Exposed·Flyway·PostgreSQL JDBC와 sql.js의 정확한 패치 버전은 공식 호환성과 실제 의존성 해석을 확인하여 lock한다. 이 후보 나열은 호환성 시험 PASS가 아니다. 핵심 엔진·공유 경계·명령 변경은 기술 계약 재검토 대상이다.

확인 자료: [KMP 호환성 표](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html), [Compose 1.9.3 릴리스](https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.9.3), [SQLDelight JS 공통 설정과 드라이버](https://sqldelight.github.io/sqldelight/2.1.0/js_sqlite/multiplatform/), [Ktor 3.3.3 릴리스](https://github.com/ktorio/ktor/releases/tag/3.3.3). SQLDelight 웹 드라이버가 영속 저장을 자동 보장한다는 주장은 하지 않는다.

## 실행 범위

명령은 프로젝트 루트에서 실행한다. Gradle 의존성·공식 wrapper 및 테스트용 브라우저 연결이 필요하며 OS 권한·네트워크 승인은 실행 시 별도 처리한다. bootstrap은 프로젝트 내부 캐시·wrapper 준비이며 관리자 권한 설치·전역 패키지 설치·외부 공개를 하지 않는다. 기동·시험은 로컬 개발/격리 데이터에 한정한다. 서버 테스트와 통합 시험에는 PostgreSQL 및 실행 가능한 기기/시뮬레이터·브라우저가 필요하며 미구비는 NOT_RUN이다.

qa-tools/browser-check.mjs는 실제 브라우저 기동·DOM/키보드/선택·검색·삭제·저장 오류 시나리오·PNG 캡처를 수행하는 검증 드라이버다. --prototype은 로컬 시안, --product는 실제 KMP 웹 제품을 대상으로 분리한다. 독립 QA는 격리 작업본의 qa-tools에서 같은 역할의 검증 스크립트·근거를 생성할 수 있다. 이를 원본 제품 변경 권한으로 확대하지 않는다. open 명령은 사용자에게 로컬 시안을 보여주기 위한 실행이며 외부 업로드·게시를 하지 않는다.

## 동결할 개발 제약

아래 전체 JSON이 UI 소유·플랫폼 진입·명령·구조 검사의 원본이다. 명령이 모두 실행되거나 검증됐다는 뜻은 아니다.

```json
{
  "settings": {
    "implementation_targets": [
      "android",
      "ios",
      "web"
    ],
    "ui_technology": "Kotlin Multiplatform + shared Compose Multiplatform UI",
    "database": {
      "engine": "PostgreSQL + Exposed SQL DSL(JDBC) + Flyway; SQLite + SQLDelight; web SQLite image persisted in IndexedDB",
      "location": "server PostgreSQL; Android/iOS app-private SQLite; web origin-scoped IndexedDB",
      "role": "server authoritative synchronized state; client durable cache and pending local edits"
    },
    "server_mode": "new",
    "code_ownership": {
      "kmp": [
        "composeApp",
        "shared"
      ],
      "android": [
        "androidApp"
      ],
      "ios": [
        "iosApp"
      ],
      "server": [
        "server"
      ],
      "integration": [
        "settings.gradle.kts",
        "build.gradle.kts",
        "gradle.properties",
        "gradlew",
        "gradlew.bat",
        "gradle",
        "tools",
        "qa-tools",
        "compose.yaml",
        ".gitignore"
      ]
    }
  },
  "ui_sharing": "shared",
  "ui_owners": {
    "composeApp/src/commonMain": "kmp"
  },
  "platform_entrypoints": {
    "android": [
      "androidApp/src/main/kotlin/com/yeobaek/memo/MainActivity.kt"
    ],
    "ios": [
      "composeApp/src/iosMain/kotlin/com/yeobaek/memo/MainViewController.kt",
      "iosApp/iosApp/YeobaekApp.swift"
    ],
    "web": [
      "composeApp/src/jsMain/kotlin/com/yeobaek/memo/main.kt"
    ]
  },
  "target_commands": {
    "android": [
      [
        "rtk",
        "proxy",
        "sh",
        "gradlew",
        ":androidApp:assembleDebug",
        ":composeApp:testDebugUnitTest"
      ],
      [
        "rtk",
        "proxy",
        "python3",
        "tools/dev.py",
        "android-smoke"
      ]
    ],
    "ios": [
      [
        "rtk",
        "proxy",
        "sh",
        "gradlew",
        ":composeApp:iosSimulatorArm64Test"
      ],
      [
        "rtk",
        "proxy",
        "xcodebuild",
        "-project",
        "iosApp/iosApp.xcodeproj",
        "-scheme",
        "iosApp",
        "-sdk",
        "iphonesimulator",
        "-configuration",
        "Debug",
        "-destination",
        "generic/platform=iOS Simulator",
        "CODE_SIGNING_ALLOWED=NO",
        "build"
      ]
    ],
    "web": [
      [
        "rtk",
        "proxy",
        "python3",
        "tools/dev.py",
        "bootstrap"
      ],
      [
        "rtk",
        "proxy",
        "sh",
        "gradlew",
        ":composeApp:jsBrowserDevelopmentExecutableDistribution",
        ":server:test"
      ],
      [
        "rtk",
        "proxy",
        "node",
        "qa-tools/browser-check.mjs",
        "--prototype"
      ],
      [
        "rtk",
        "proxy",
        "node",
        "qa-tools/browser-check.mjs",
        "--product"
      ],
      [
        "rtk",
        "proxy",
        "python3",
        "tools/dev.py",
        "integration-smoke"
      ],
      [
        "rtk",
        "proxy",
        "open",
        "docs/memo/prototype/index.html"
      ]
    ]
  },
  "source_rules": [
    {
      "glob": "composeApp/src/commonMain/kotlin/com/yeobaek/memo/App.kt",
      "required_patterns": [
        "@Composable",
        "fun App\\("
      ],
      "forbidden_patterns": [
        "WebView"
      ]
    },
    {
      "glob": "androidApp/src/main/kotlin/com/yeobaek/memo/MainActivity.kt",
      "required_patterns": [
        "setContent",
        "App\\("
      ],
      "forbidden_patterns": [
        "WebView"
      ]
    },
    {
      "glob": "composeApp/src/iosMain/kotlin/com/yeobaek/memo/MainViewController.kt",
      "required_patterns": [
        "ComposeUIViewController",
        "App\\("
      ],
      "forbidden_patterns": [
        "WKWebView"
      ]
    },
    {
      "glob": "composeApp/src/jsMain/kotlin/com/yeobaek/memo/main.kt",
      "required_patterns": [
        "CanvasBasedWindow",
        "App\\("
      ],
      "forbidden_patterns": [
        "iframe"
      ]
    },
    {
      "glob": "server/src/main/kotlin/com/yeobaek/memo/server/Application.kt",
      "required_patterns": [
        "embeddedServer",
        "io.ktor"
      ],
      "forbidden_patterns": []
    },
    {
      "glob": "server/build.gradle.kts",
      "required_patterns": [
        "ktor-server",
        "exposed",
        "flyway",
        "postgresql"
      ],
      "forbidden_patterns": []
    },
    {
      "glob": "server/**/*.py",
      "required_patterns": [],
      "forbidden_patterns": [
        "(?s).+"
      ]
    }
  ]
}
```

API·충돌·검증 책임은 api.md, 마이그레이션은 migrations.md, 실행 순서는 runbook.md, 통합 인수 기준은 acceptance.md에 연결한다. 현재 단계는 초안이며 이 문서와 계보의 실제 native 기술 승인 및 독립 원본 대조 후 configure-stage로 동결한다.
