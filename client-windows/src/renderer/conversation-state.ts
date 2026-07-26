import type {
  AgentItemView,
  ModelDeltaView,
  TurnView
} from "../shared/protocol";
import { appendDelta, mergeItem } from "./item-buffer";

const MAXIMUM_STREAM_CHARACTERS = 200_000;

/**
 * 保存一个模型尝试中单个文本分区的临时投影。
 */
export interface StreamProjection extends ModelDeltaView {
  text: string;
  lastSequence: number;
}

/**
 * 保存当前 Thread 的权威 Item 与可丢弃流式投影。
 */
export interface ConversationState {
  threadId?: string;
  turns: TurnView[];
  items: AgentItemView[];
  streams: Record<string, StreamProjection>;
  currentAttemptByStep: Record<string, number>;
  completedSteps: Record<string, true>;
  terminalTurns: Record<string, true>;
}

/**
 * 描述会话 Reducer 支持的明确状态变更。
 */
export type ConversationAction =
  | {
      type: "RESET_THREAD";
      threadId?: string;
      turns?: TurnView[];
      items?: AgentItemView[];
    }
  | {
      type: "REPLACE_TURNS";
      threadId: string;
      turns: TurnView[];
    }
  | {
      type: "ACCEPT_DELTA";
      delta: ModelDeltaView;
    }
  | {
      type: "ACCEPT_ITEM";
      item: AgentItemView;
      maximumItems: number;
    };

/**
 * 创建不携带任何历史投影的初始状态。
 */
export function initialConversationState(): ConversationState {
  return {
    turns: [],
    items: [],
    streams: {},
    currentAttemptByStep: {},
    completedSteps: {},
    terminalTurns: {}
  };
}

/**
 * 以纯函数方式更新当前会话。
 *
 * <p>持久化 Item 是权威事实；delta 只属于一次模型尝试。更高 attempt 出现后，
 * 旧 attempt 会被立即废弃，晚到数据不会重新进入页面。</p>
 */
export function conversationReducer(
  state: ConversationState,
  action: ConversationAction
): ConversationState {
  switch (action.type) {
    case "RESET_THREAD":
      return {
        threadId: action.threadId,
        turns: action.turns ?? [],
        items: action.items ?? [],
        streams: {},
        currentAttemptByStep: {},
        completedSteps: completedStepFences(action.items ?? []),
        terminalTurns: terminalTurnFences(action.items ?? [])
      };
    case "REPLACE_TURNS":
      return action.threadId === state.threadId
        ? { ...state, turns: action.turns }
        : state;
    case "ACCEPT_DELTA":
      return acceptDelta(state, action.delta);
    case "ACCEPT_ITEM":
      return acceptItem(state, action.item, action.maximumItems);
  }
}

/**
 * 返回当前尝试中按供应商内容分区排序的临时回复。
 */
export function selectStreamingReplies(state: ConversationState): StreamProjection[] {
  return Object.values(state.streams).sort((left, right) =>
    left.turnId.localeCompare(right.turnId)
      || left.stepId.localeCompare(right.stepId)
      || left.outputIndex - right.outputIndex
      || left.contentIndex - right.contentIndex
  );
}

/**
 * 合并一次流式文本事件，并执行 Thread、Attempt 与 sequence 围栏。
 */
function acceptDelta(
  state: ConversationState,
  delta: ModelDeltaView
): ConversationState {
  if (!state.threadId || delta.threadId !== state.threadId) {
    return state;
  }
  const stepKey = stepIdentity(delta);
  if (state.completedSteps[stepKey] || state.terminalTurns[delta.turnId]) {
    // 最终 Item 已经裁决该 Step 或 Turn 后，任意晚到 delta 都不能重新创建临时回复。
    return state;
  }
  const currentAttempt = state.currentAttemptByStep[stepKey] ?? 0;
  if (delta.modelAttempt < currentAttempt) {
    return state;
  }

  let streams = state.streams;
  if (delta.modelAttempt > currentAttempt) {
    // 一次供应商请求失败后，旧尝试的部分正文不能继续显示或被晚到 delta 恢复。
    streams = removeStepStreams(streams, stepKey);
  }
  const key = streamIdentity(delta);
  const existing = streams[key];
  if (existing && delta.sequence <= existing.lastSequence) {
    // 重复或倒序事件都不追加；序号缺口不会用猜测文本补齐，最终 Item 会裁决正文。
    return state;
  }
  const text = appendDelta(
    existing?.text ?? "",
    delta.delta,
    MAXIMUM_STREAM_CHARACTERS
  );
  return {
    ...state,
    streams: {
      ...streams,
      [key]: {
        ...delta,
        text,
        lastSequence: delta.sequence
      }
    },
    currentAttemptByStep: {
      ...state.currentAttemptByStep,
      [stepKey]: delta.modelAttempt
    }
  };
}

/**
 * 合并权威 Item，并在完成、重试或失败边界清理相应临时投影。
 */
function acceptItem(
  state: ConversationState,
  item: AgentItemView,
  maximumItems: number
): ConversationState {
  if (!state.threadId || item.threadId !== state.threadId) {
    return state;
  }
  const items = mergeItem(state.items, item, maximumItems);
  let streams = state.streams;
  let completedSteps = state.completedSteps;
  let terminalTurns = state.terminalTurns;
  if (item.stepId && item.type === "MODEL_TEXT") {
    streams = removeStepStreams(streams, itemStepIdentity(item));
    completedSteps = {
      ...completedSteps,
      [itemStepIdentity(item)]: true
    };
  } else if (item.stepId && item.type === "MODEL_RETRY") {
    streams = removeStepStreams(streams, itemStepIdentity(item));
  } else if (isTerminalItem(item.type)) {
    streams = removeTurnStreams(streams, item.turnId);
    terminalTurns = {
      ...terminalTurns,
      [item.turnId]: true
    };
  }
  return { ...state, items, streams, completedSteps, terminalTurns };
}

/** 构造不含 attempt 的 Step 围栏。 */
function stepIdentity(value: {
  threadId: string;
  turnId: string;
  taskId: string;
  stepId: string;
}): string {
  return [
    value.threadId,
    value.turnId,
    value.taskId,
    value.stepId
  ].join(":");
}

/** 构造完整流式文本分区身份。 */
function streamIdentity(delta: ModelDeltaView): string {
  return [
    stepIdentity(delta),
    delta.modelAttempt,
    delta.outputIndex,
    delta.contentIndex
  ].join(":");
}

/** 从 Item 构造 Step 围栏。 */
function itemStepIdentity(item: AgentItemView): string {
  return [
    item.threadId,
    item.turnId,
    item.taskId ?? "",
    item.stepId ?? ""
  ].join(":");
}

/** 删除指定 Step 的全部尝试和文本分区。 */
function removeStepStreams(
  streams: Record<string, StreamProjection>,
  stepKey: string
): Record<string, StreamProjection> {
  return Object.fromEntries(
    Object.entries(streams).filter(([key]) => !key.startsWith(`${stepKey}:`))
  );
}

/** 删除指定 Turn 的全部临时文本。 */
function removeTurnStreams(
  streams: Record<string, StreamProjection>,
  turnId: string
): Record<string, StreamProjection> {
  return Object.fromEntries(
    Object.entries(streams).filter(([, value]) => value.turnId !== turnId)
  );
}

/** 判断持久化 Item 是否已经关闭整个 Turn 的流式展示边界。 */
function isTerminalItem(type: string): boolean {
  return type === "ERROR"
    || type === "TURN_INTERRUPTED"
    || type === "TURN_COMPLETED"
    || type === "TASK_REJECTED"
    || type === "RECOVERY_BLOCKED";
}

/** 从页面重载得到的权威 Item 恢复已经完成的 Step 围栏。 */
function completedStepFences(items: AgentItemView[]): Record<string, true> {
  return Object.fromEntries(items
    .filter((item) => item.type === "MODEL_TEXT" && item.taskId && item.stepId)
    .map((item) => [itemStepIdentity(item), true] as const));
}

/** 从页面重载得到的权威 Item 恢复终态 Turn 围栏。 */
function terminalTurnFences(items: AgentItemView[]): Record<string, true> {
  return Object.fromEntries(items
    .filter((item) => isTerminalItem(item.type))
    .map((item) => [item.turnId, true] as const));
}
