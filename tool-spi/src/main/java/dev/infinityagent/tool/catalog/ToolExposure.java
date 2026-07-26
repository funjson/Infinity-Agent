package dev.infinityagent.tool.catalog;

/**
 * 定义工具在模型目录中的暴露方式。
 */
public enum ToolExposure {
    /** 每个 Step 都直接向模型公开完整工具定义。 */
    DIRECT,
    /** 初始只参与工具搜索，命中并激活后才公开完整定义。 */
    DEFERRED,
    /** 仅供 Runtime 或宿主调用，永不向模型公开。 */
    HIDDEN
}
