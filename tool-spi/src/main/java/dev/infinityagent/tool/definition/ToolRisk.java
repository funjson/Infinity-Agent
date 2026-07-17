package dev.infinityagent.tool.definition;

/**
 * 定义工具进入策略评审前的基础风险等级。
 */
public enum ToolRisk {
    /** 只读或可完全撤销的低风险操作。 */ LOW,
    /** 会修改受控工作区但影响范围有限。 */ MEDIUM,
    /** 可能删除数据、访问网络或产生较大副作用。 */ HIGH,
    /** 涉及生产系统、凭证或不可逆外部写入。 */ CRITICAL
}
