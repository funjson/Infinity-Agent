import { describe, expect, it } from "vitest";
import type { AgentItemView } from "../shared/protocol";
import { appendDelta, mergeItem } from "./item-buffer";

describe("Renderer 有界缓冲", () => {
  it("按 sequence 去重并保留最近 Item", () => {
    const first = item(1);
    const second = item(2);
    const third = item(3);

    const merged = mergeItem([second, first], third, 2);

    expect(merged.map((value) => value.sequence)).toEqual([2, 3]);
    expect(mergeItem(merged, third, 2)).toBe(merged);
  });

  it("限制流式文本驻留字符数", () => {
    expect(appendDelta("1234", "5678", 5)).toBe("45678");
  });
});

/** 创建只包含测试关联字段的 Item。 */
function item(sequence: number): AgentItemView {
  return {
    sequence,
    itemId: `item-${sequence}`,
    threadId: "thread",
    turnId: "turn",
    type: "MODEL_TEXT",
    payload: "{}",
    createdAt: "2026-07-26T00:00:00Z"
  };
}
