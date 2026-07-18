package dev.infinityagent.workspace.path;

/**
 * 枚举工作区安全边界拒绝文件访问的稳定原因。
 */
public enum WorkspaceAccessFailure {
    /**
     * 工作区标识没有在控制面登记。
     */
    UNKNOWN_WORKSPACE,
    /**
     * 模型传入了绝对路径。
     */
    ABSOLUTE_PATH_DENIED,
    /**
     * 路径包含父目录跳转片段。
     */
    PARENT_TRAVERSAL_DENIED,
    /**
     * 规范化或真实路径超出工作区根目录。
     */
    PATH_OUTSIDE_WORKSPACE,
    /**
     * 路径经过或指向符号链接。
     */
    SYMBOLIC_LINK_DENIED,
    /**
     * 路径命中敏感目录或凭证文件规则。
     */
    SENSITIVE_PATH_DENIED,
    /**
     * 目标路径不存在。
     */
    PATH_NOT_FOUND,
    /**
     * 目标不是普通文件。
     */
    NOT_A_FILE,
    /**
     * 目标不是目录。
     */
    NOT_A_DIRECTORY,
    /**
     * 文件被识别为二进制或非 UTF-8 文本。
     */
    BINARY_FILE_DENIED,
    /**
     * 文件系统访问发生输入输出错误。
     */
    IO_ERROR
}
