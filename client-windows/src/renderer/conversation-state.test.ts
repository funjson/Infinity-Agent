import { describe, expect, it } from "vitest";
import type { AgentItemView, ModelDeltaView } from "../shared/protocol";
import {
  conversationReducer,
  initialConversationState,
  selectStreamingReplies
} from "./conversation-state";

const THREAD = "00000000-0000-0000-0000-000000000001";
const TURN = "00000000-0000-0000-0000-000000000002";
const TASK = "00000000-0000-0000-0000-000000000003";
const STEP = "00000000-0000-0000-0000-000000000004";

describe("conversationReducer", () => {
  it("三次失败尝试后只保留第四次尝试并由最终Item替换", () => {
    let state = conversationReducer(initialConversationState(), {
      type: "RESET_THREAD",
      threadId: THREAD
    });
    for (let attempt = 1; attempt <= 4; attempt += 1) {
      state = conversationReducer(state, {
        type: "ACCEPT_DELTA",
        delta: delta(attempt, 1, `尝试${attempt}`)
      });
      if (attempt < 4) {
        state = conversationReducer(state, {
          type: "ACCEPT_ITEM",
          item: item(attempt, "MODEL_RETRY"),
          maximumItems: 2_000
        });
      }
    }
    expect(selectStreamingReplies(state).map((value) => value.text)).toEqual(["尝试4"]);

    state = conversationReducer(state, {
      type: "ACCEPT_ITEM",
      item: item(10, "MODEL_TEXT", "{\"text\":\"最终回复\"}"),
      maximumItems: 2_000
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(4, 99, "最终事实后的晚到文本")
    });
    expect(selectStreamingReplies(state)).toEqual([]);
    expect(state.items.filter((value) => value.type === "MODEL_TEXT")).toHaveLength(1);
  });

  it("重试耗尽后不保留幽灵回复", () => {
    let state = conversationReducer(initialConversationState(), {
      type: "RESET_THREAD",
      threadId: THREAD
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(1, 1, "部分文本")
    });
    state = conversationReducer(state, {
      type: "ACCEPT_ITEM",
      item: item(2, "ERROR"),
      maximumItems: 2_000
    });
    expect(selectStreamingReplies(state)).toEqual([]);
  });

  it("拒绝重复倒序与旧attempt的晚到增量", () => {
    let state = conversationReducer(initialConversationState(), {
      type: "RESET_THREAD",
      threadId: THREAD
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(1, 2, "A")
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(1, 2, "重复")
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(2, 1, "B")
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(1, 3, "晚到")
    });
    expect(selectStreamingReplies(state).map((value) => value.text)).toEqual(["B"]);
  });

  it("切换Thread和页面重建会清理旧临时状态", () => {
    let state = conversationReducer(initialConversationState(), {
      type: "RESET_THREAD",
      threadId: THREAD
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(1, 1, "旧会话")
    });
    state = conversationReducer(state, {
      type: "RESET_THREAD",
      threadId: "00000000-0000-0000-0000-000000000099",
      items: [item(1, "MODEL_TEXT")]
    });
    expect(selectStreamingReplies(state)).toEqual([]);
    expect(state.items).toHaveLength(1);
  });

  it("页面重载和重新订阅不会重复最终消息或恢复晚到delta", () => {
    const finalItem = item(10, "MODEL_TEXT", "{\"text\":\"最终回复\"}");
    let state = conversationReducer(initialConversationState(), {
      type: "RESET_THREAD",
      threadId: THREAD,
      items: [finalItem]
    });
    state = conversationReducer(state, {
      type: "ACCEPT_ITEM",
      item: finalItem,
      maximumItems: 2_000
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: delta(1, 99, "重连后的晚到文本")
    });

    expect(state.items).toHaveLength(1);
    expect(selectStreamingReplies(state)).toEqual([]);
  });

  it("中文文本和内容分区完整保留", () => {
    let state = conversationReducer(initialConversationState(), {
      type: "RESET_THREAD",
      threadId: THREAD
    });
    state = conversationReducer(state, {
      type: "ACCEPT_DELTA",
      delta: { ...delta(1, 1, "你好，世界"), outputIndex: 2, contentIndex: 3 }
    });
    const value = selectStreamingReplies(state)[0];
    expect(value.text).toBe("你好，世界");
    expect(value.outputIndex).toBe(2);
    expect(value.contentIndex).toBe(3);
  });
});

/** 构造确定性模型增量。 */
function delta(attempt: number, sequence: number, text: string): ModelDeltaView {
  return {
    threadId: THREAD,
    turnId: TURN,
    taskId: TASK,
    stepId: STEP,
    modelAttempt: attempt,
    sequence,
    outputIndex: 0,
    contentIndex: 0,
    delta: text
  };
}

/** 构造确定性持久化 Item。 */
function item(sequence: number, type: string, payload = "{}"): AgentItemView {
  return {
    sequence,
    itemId: `00000000-0000-0000-0000-${sequence.toString().padStart(12, "0")}`,
    threadId: THREAD,
    turnId: TURN,
    taskId: TASK,
    stepId: STEP,
    type,
    payload,
    createdAt: "2026-07-26T00:00:00Z"
  };
}
