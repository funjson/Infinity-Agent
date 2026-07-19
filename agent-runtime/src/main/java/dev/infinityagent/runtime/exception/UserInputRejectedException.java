package dev.infinityagent.runtime.exception;

/**
 * 表示用户输入在进入 Submission Loop 前被稳定规则拒绝。
 *
 * <p>异常只保存错误码和字符数量，不保存输入正文。Start 与 Steer 共用同一个
 * {@code RunTurnCommand} 边界，因此拒绝发生时不会创建 Turn、Task、Transcript 或收件箱记录。</p>
 */
public final class UserInputRejectedException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    /** Codex app-server 对超大输入使用的稳定错误码。 */
    public static final String INPUT_TOO_LARGE = "input_too_large";
    /** Infinity 对纯空白文本使用的工程适配错误码；Codex 未公开对应错误。 */
    public static final String INPUT_REQUIRED = "input_required";

    private final String errorCode;
    private final int actualCharacters;
    private final int maximumCharacters;

    /**
     * 创建不包含用户正文的输入拒绝异常。
     *
     * @param errorCode 稳定错误码
     * @param actualCharacters Unicode code point 数量
     * @param maximumCharacters 最大允许字符数
     * @param message 可安全返回给调用方的固定说明
     */
    private UserInputRejectedException(
            String errorCode,
            int actualCharacters,
            int maximumCharacters,
            String message
    ) {
        super(message);
        this.errorCode = errorCode;
        this.actualCharacters = actualCharacters;
        this.maximumCharacters = maximumCharacters;
    }

    /** 创建纯空白输入错误。 */
    public static UserInputRejectedException blank(int maximumCharacters) {
        return new UserInputRejectedException(
                INPUT_REQUIRED,
                0,
                maximumCharacters,
                "用户输入不能为空白"
        );
    }

    /** 创建超过 Codex 文本字符上限的错误。 */
    public static UserInputRejectedException tooLarge(
            int actualCharacters,
            int maximumCharacters
    ) {
        return new UserInputRejectedException(
                INPUT_TOO_LARGE,
                actualCharacters,
                maximumCharacters,
                "用户输入超过最大字符数限制"
        );
    }

    /** 返回稳定错误码。 */
    public String errorCode() {
        return errorCode;
    }

    /** 返回输入的 Unicode code point 数量。 */
    public int actualCharacters() {
        return actualCharacters;
    }

    /** 返回允许的最大字符数。 */
    public int maximumCharacters() {
        return maximumCharacters;
    }
}
