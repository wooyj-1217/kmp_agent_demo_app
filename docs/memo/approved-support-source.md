# 플랫폼 및 지원 범위의 사용자 원문

기존 사용자 원문과 질문 맥락을 보존한 출처다. 새 정책·새 승인 영수증을 작성하는 문서가 아니다.

## 플랫폼 원문

[기존 원문 발췌](decisions.md#플랫폼저장-범위-선택)에 보존된 질문과 사용자 선택:

> 메모 앱의 대상 플랫폼과 저장 범위를 선택해 주세요. KMP 공통 로직·Compose 공통 UI를 기준으로 준비합니다.

> Android·iOS·웹, Ktor 서버 동기화

## 지원 범위 확정 원문

아래는 native session `01a1cf7e-dc60-7ed0-8ef1-cd630e51dade`의 실제 사용자 record를 보존한 것이다. 파일 ordinal은 4318이고 물리 행은 4319이다.

```json
{
  "timestamp": "2026-11-16T14:28:18.098Z",
  "ordinal": 4318,
  "type": "response_item",
  "payload": {
    "type": "message",
    "id": "msg_01a1e4c2-4032-7f41-9993-c18643d60f57",
    "role": "user",
    "content": [
      {
        "type": "input_text",
        "text": "이 지원 범위로 확정하고 계속"
      }
    ],
    "internal_chat_message_metadata_passthrough": {
      "turn_id": "01a1e4c2-3e6f-7f43-9c62-f53a3122f009",
      "create_time": 1794839298.098384,
      "content_item_kinds": [
        "user.text"
      ],
      "content_item_metadata": [
        {
          "provenance": {
            "type": "user"
          }
        }
      ]
    }
  },
  "metadata": {
    "retained_source": {
      "id": {
        "message_id": "msg_01a1e4c2-4032-7f41-9993-c18643d60f57",
        "turn_id": "01a1e4c2-3e6f-7f43-9c62-f53a3122f009",
        "role": "user"
      },
      "revision": "retained_01a1e4c2-4032-7f41-9993-c1a67273abf4",
      "complete": true
    },
    "client_authored": false,
    "user_input_order": 161,
    "mcp_attribution": {
      "status": "complete",
      "sources": [
        {
          "server_name": "headroom",
          "tool_name": "headroom_retrieve",
          "first_turn_id": "01a1cf7f-4154-74d3-bfda-8444ee34ff34"
        }
      ]
    }
  }
}
```

## 선택한 질문의 범위와 검증 위치

`MEMO-SUPPORT-SCOPE-V049`의 질문·답변은 `.harness/tasks/tasks.yaml`의 `required_questions["MEMO-SUPPORT-SCOPE-V049"]`에서 확인한다. 선택한 범위는 Android API26+, iOS16+, 최신 데스크톱·모바일 Chrome이다. 이는 [현재 설정](../../project-settings.json)의 `support_scope`에 연결된다. 선택 원문은 위 코드블록이고 이 문단은 질문 맥락의 위치 설명이다.

원문 연결은 [기존 structured answer](../guard-inputs/memo-support-answer-v049.json)에 보존돼 있다: record_ordinal 4320, payload_sha256 0ae7b82dd04678f06e766ba6626f93e0cb2c09520b4fdd2b3d30a6c5268f1eae; user_input_record_ordinal 4319, user_input_payload_sha256 52ad99d68e6562ae0e6c7e8742bb0ba41c98a34c7160ab56cf64b7f0bed9b1d4. 물리 행과 파일 내부 ordinal의 1 차이를 구분한다. 실제 최소 OS·실기기 검증 PASS를 뜻하지 않는다.
