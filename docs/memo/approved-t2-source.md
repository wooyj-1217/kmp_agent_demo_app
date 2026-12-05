# T2 웹 진입점 변경의 사용자 승인 원문

기존 native 사용자 record를 보존한 출처다. 새 제품 정책이나 새 승인 영수증이 아니다.

## T2 선택 원문

native session `01a1cf7e-dc60-7ed0-8ef1-cd630e51dade`, 파일 ordinal 9500, 물리 행 9501:

```json
{
  "timestamp": "2026-11-19T09:28:35.900Z",
  "ordinal": 9500,
  "type": "response_item",
  "payload": {
    "type": "message",
    "id": "msg_01a1f322-f13c-7182-8ec1-027e0b5a7d4b",
    "role": "user",
    "content": [
      {
        "type": "input_text",
        "text": "<send_user_message_question_reply>\n[{\"answer\":\"T2 웹 진입점 변경 승인하고 계속\",\"question\":\"웹 입력을 막는 T1의 CanvasBasedWindow 고정만 ComposeViewport로 바꾸는 T2를 승인할까요? KMP·공통 UI·JS 타깃·저장/동기화·A 디자인은 유지합니다. 변경안: docs/guard-inputs/memo-web-entry-t2-proposal.json  Approval scope: {\\\"artifacts\\\":{\\\"docs/guard-inputs/memo-web-entry-t2-proposal.json\\\":\\\"7a596227686de5cbfea1a190d92347cde9a57d640e70c8785c80aee319c33a81\\\",\\\"docs/memo/decisions.md\\\":\\\"17eb8941ddf716bdc9d2650c5a75a08a360fad848be94b3b61057f916940f2bd\\\",\\\"docs/memo/design-choice.\",\"questionItemId\":\"[\\\"request_user_input_async\\\",\\\"call_403d84c4b338410fb0e30b911cf83e9d\\\",0]\"}]\n</send_user_message_question_reply>"
      }
    ],
    "internal_chat_message_metadata_passthrough": {
      "turn_id": "01a1f31e-5c54-76b2-869a-cc61eabd8a99",
      "create_time": 1795080515.900351,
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
        "message_id": "msg_01a1f322-f13c-7182-8ec1-027e0b5a7d4b",
        "turn_id": "01a1f31e-5c54-76b2-869a-cc61eabd8a99",
        "role": "user"
      },
      "revision": "retained_01a1f322-f13c-7182-8ec1-029d011340d4",
      "complete": true
    },
    "client_authored": false,
    "user_input_order": 393,
    "mcp_attribution": {
      "status": "complete",
      "sources": [
        {
          "server_name": "headroom",
          "tool_name": "headroom_retrieve",
          "first_turn_id": "01a1cf7f-4154-74d3-bfda-8444ee34ff34"
        },
        {
          "server_name": "codex_tui",
          "tool_name": "list_threads",
          "first_turn_id": "01a1ee0c-29f3-7fe1-b0c3-bd8ed8ac9365"
        }
      ]
    }
  }
}
```

## 기존 승인과 제안의 연결

질문은 `MEMO-WEB-ENTRY-T2`, 선택은 approve / “T2 웹 진입점 변경 승인하고 계속”다. `.harness/tasks/tasks.yaml`의 `required_questions["MEMO-WEB-ENTRY-T2"].answer`와 decision_contract를 대조한다. 기존 승인 발행 시각은 2026-11-19T09:30:11.969450+00:00, answer.validation.contract_sha256은 58bd5a31a7205bc6009937f717803ca83b655644fc674c9bdf0d131cbbb9e1a9다.

[승인된 제안](../guard-inputs/memo-web-entry-t2-proposal.json)의 SHA-256은 7a596227686de5cbfea1a190d92347cde9a57d640e70c8785c80aee319c33a81이다. 실제 위치는 proposed_change, development_constraints, preserved다. 제안의 PROPOSED_NOT_APPROVED는 승인 전 원본 표현이다.

[기존 structured answer](../guard-inputs/memo-web-entry-t2-structured-answer.json)는 record_ordinal 9502/payload_sha256 565c6830cc2380c2389c9f178ffdec6980eaa6ebfc842521631c7bddc27639bd, user_input_record_ordinal 9501/user_input_payload_sha256 e91f9d0a4de12efc30123993b4a90b69b4211eb9f61c064bd78d1b6c103aa6b1을 보존한다. 물리 행과 파일 내부 ordinal의 1 차이를 구분한다. 실제 입력·승인 범위를 영수증 검증 없이 이 문서만으로 확장하지 않는다.
