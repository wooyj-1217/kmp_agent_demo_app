# 문서 계보 누락 정정안

상태: 승인 연결 확인 대기 수정본. 기존 사용자 결정·원문·제품 코드·DB·명령을 유지하고 누락된 출처·기대값·파생 연결만 정정한다. 수정 전 기준 계보 SHA-256은 4f7d2acfa92f708b46a6d265649b855457724aa4d358390b0a5157ca5d0406ee이며 원본을 기록에 보존했다. 현재 requirement-lineage.json에는 교정된 문서 버전을 저장했으며 새 승인 연결과 독립 QA는 아직 완료되지 않았다.

## 보완 근거

독립 QA MEMO-TRACE-REPAIR-REQUIREMENTS-QA / f2840cb0-d76d-4793-9d89-0248ad6893f3는 반환 형식 오류 없이 ISSUE-009~012를 등록하고 planning 보완 MEMO-STAGE-P.R1.R2를 만들었다. [실제 보고서](../../verification/qa/MEMO-TRACE-REPAIR-REQUIREMENTS-QA/f2840cb0-d76d-4793-9d89-0248ad6893f3/report.json)를 보존한다. 현재 안내 문서만으로 canonical 연결 누락이 해소되지 않았으므로 다음을 직접 반영한다.

| 대상 | 정정할 정확한 연결 |
| --- | --- |
| 지원 범위 | PLATFORMS.source를 아래 SUPPORT-ORIGINAL로 연결하고 support_scope를 추가한다. IMPLEMENT-PLATFORMS에는 같은 기대값을 정확히 반영한다. |
| 목록 UX | 기존 DESIGN 값은 유지하고 design.md의 이미 확정된 목록 행동을 list_feedback에 명시한다. IMPLEMENT-DESIGN에는 같은 기대값을 반영한다. |
| T2 승인 출처 | TECH.approval.source를 T2-ORIGINAL로 정정하고 실제 원문·영수증 위치를 anchor로 사용한다. 승인된 제안 SHA는 그대로다. TECHNOLOGY 앵커는 실제 JSON 키로 정정한다. |
| T2 진입 동작 | TECHNOLOGY 및 IMPLEMENT-TECHNOLOGY에 승인된 제안의 proposed_change와 preserved를 같은 값으로 연결한다. development_constraints는 바꾸지 않는다. |

## 보존할 기존 사용자 원문

- [플랫폼·지원 범위 원문](approved-support-source.md), SHA-256 `73a43236d4a381c6dddc053ade7a2c3e6a402cfd328248115361d09723fcc595`.
- [T2 승인 원문](approved-t2-source.md), SHA-256 `fd3498dda7e88b60140e6089eedf9a25793fc7ecb994cc1c61643718f4729b29`.
- 기존 decisions.md, design-choice.md, 승인된 T2 제안 및 native 승인·과거 QA/실행 증거는 수정하지 않는다. 새 원문 파일은 실제 native record의 복사와 맥락 위치를 담으며 새 사용자 정책을 작성하지 않는다.
- sources에 SUPPORT-ORIGINAL과 T2-ORIGINAL을 USER_ORIGINAL로 추가한다. 이 정정안은 DERIVED-REPAIR / AGENT_DERIVED로 추가해 아래 파생 기대값의 위치를 제공한다. 이 정정안 자체를 사용자 권한으로 분류하지 않는다.

## PLATFORMS

기존 targets/common_logic/common_ui/server와 아래 지원 범위를 함께 보존한다. PLATFORMS → IMPLEMENT-PLATFORMS의 expected는 아래와 같다. 파생 source는 DERIVED-REPAIR, anchor는 PLATFORMS다.

```json
{
  "targets": [
    "android",
    "ios",
    "web"
  ],
  "common_logic": "KMP",
  "common_ui": "Compose Multiplatform",
  "server": "Ktor",
  "support_scope": {
    "android_min_api": 26,
    "ios_min_major": 16,
    "web_desktop": "current Chrome",
    "web_mobile": "current Chrome"
  }
}
```

원본 source는 SUPPORT-ORIGINAL, anchor는 `플랫폼 원문; 지원 범위 확정 원문; MEMO-SUPPORT-SCOPE-V049`다. 최소 OS 확정과 실제 OS 실행 PASS는 구별한다.

## DESIGN

[기존 design.md](design.md#크기접근성탐색)의 동작을 명시적으로 연결한다. DESIGN → IMPLEMENT-DESIGN의 expected는 아래와 같다. 원본 source는 DESIGN-ORIGINAL을 유지하고 anchor는 `목록 가독성 지적; A 방향 선택`으로 정정한다. 파생 source는 DERIVED-REPAIR, anchor는 DESIGN이다.

```json
{
  "direction": "A",
  "list_role": "find and select",
  "detail_role": "read full content and edit",
  "expand_full_body_in_list": false,
  "list_feedback": {
    "title_wrap_without_ellipsis": true,
    "wrap_unbroken_titles": true,
    "body_preview_max_lines": 2,
    "independent_list_editor_scroll": true,
    "search_and_count_outside_scroll": true,
    "initial_visible_count": 20,
    "load_more_count": 20,
    "search_all_stored_notes": true,
    "search_change_resets_visible_count": 20,
    "distinguish_result_and_visible_counts": true,
    "preserve_list_scroll_when_possible": true,
    "new_note_scrolls_list_top": true
  }
}
```

## TECHNOLOGY

TECH.approval.source는 T2-ORIGINAL, anchor는 `T2 선택 원문; 기존 승인과 제안의 연결; MEMO-WEB-ENTRY-T2`, approved_sha256은 `7a596227686de5cbfea1a190d92347cde9a57d640e70c8785c80aee319c33a81`이다.

TECHNOLOGY의 source TECH는 승인된 제안으로 유지한다. IMPLEMENT-TECHNOLOGY의 source는 DERIVED-REPAIR, anchor는 TECHNOLOGY로 연결해 아래 실제 파생 기대값을 가리킨다. 동일 제안을 승인 원본과 에이전트 파생으로 이중 분류하던 DERIVED-T2 항목은 이 실제 파생 문서로 대체한다. 원본 제안 파일과 그 승인 값은 유지한다. development_constraints는 기존 계보와 같은 값이며, 아래는 proposed_change와 preserved까지 반영한 전체 expected다.

```json
{
  "development_constraints": {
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
          "ComposeViewport",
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
  },
  "proposed_change": {
    "web_source_rule": {
      "glob": "composeApp/src/jsMain/kotlin/com/yeobaek/memo/main.kt",
      "required_patterns": [
        "ComposeViewport",
        "App\\("
      ],
      "forbidden_patterns": [
        "iframe"
      ]
    },
    "main_kotlin": "Keep the JS target and onWasmReady initialization. Call the actual ComposeViewport on an attached HTMLElement containing App(dependencies). Remove the legacy deprecation suppression.",
    "index_html": "Replace the existing ComposeTarget canvas with a ComposeTarget div, preserving its full-viewport sizing and existing local service worker.",
    "authority": "Publish this minimal entry-point revision through the official technical contract/approval path before applying it. No installed harness or approval ledger edits."
  },
  "preserved": [
    "Android API26+, iOS16+, latest Chrome",
    "KMP shared models and Compose common UI",
    "Existing A list/detail design and memo features",
    "JS target (no Wasm target migration)",
    "SQLite/SQLDelight and IndexedDB/Web Locks persistence",
    "Ktor/PostgreSQL/Exposed/Flyway/token workspace",
    "Existing command argv, code ownership, old approvals and QA evidence",
    "No public deployment or global installation"
  ]
}
```

## 적용과 검증

sources의 정확한 파일 해시, 요구/파생 기대값과 결정 목록은 approval_subject에 함께 묶인다. 기존 서명 subject를 수정하거나 과거 답변을 새 subject 승인으로 가장하지 않는다. 현재 root에 저장한 수정본의 정확한 입력을 연결하고 유효한 승인을 확인한 다음, 새 요구사항 QA 및 담당 planning 검토에서 실제 해소를 확인한다. 확인 전 제품 코드 실행 권한이나 QA 통과를 주장하지 않는다.

원본 REQUEST/POLICY/HARNESS의 값과 기존 A 방향·CRUD·DB·토큰·지원 범위·코드 소유·명령 argv는 유지한다. 앱 코드와 설치된 에이전트/가드/원장은 직접 수정하지 않는다. canonical 수정본의 저장을 유효 승인·QA PASS·제품 완료로 표시하지 않는다.
