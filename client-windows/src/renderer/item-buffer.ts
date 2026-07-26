import type { AgentItemView } from "../shared/protocol";

/**
 * 合并一个持久化 Item，并按 sequence 去重、排序和裁剪。
 */
export function mergeItem(
  current: AgentItemView[],
  item: AgentItemView,
  maximumItems: number
): AgentItemView[] {
  if (maximumItems < 1) {
    throw new Error("maximumItems 必须为正数");
  }
  if (current.some((existing) => existing.sequence === item.sequence)) {
    return current;
  }
  return [...current, item]
    .sort((left, right) => left.sequence - right.sequence)
    .slice(-maximumItems);
}

/**
 * 追加模型文本 delta，并只保留最近的有界字符。
 */
export function appendDelta(
  current: string,
  delta: string,
  maximumCharacters: number
): string {
  if (maximumCharacters < 1) {
    throw new Error("maximumCharacters 必须为正数");
  }
  return (current + delta).slice(-maximumCharacters);
}
