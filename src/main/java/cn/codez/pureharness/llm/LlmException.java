package cn.codez.pureharness.llm;

/**
 * SDK 里所有失败的统一出口。
 * <p>
 * 为什么不直接抛 IOException：上层需要区分「网络不通」和「401 / 429 / 500」。
 * 前者重试没用，后者可能要换 key 或者退避等待。所以把状态码和响应体一起带出去。
 * <p>
 * statusCode < 0 表示压根没拿到 HTTP 响应（连不上、超时、被中断）。
 *
 * @author Wangzzz
 * @version 1.0
 * @data 2026/12/8 23:46
 */
public class LlmException extends RuntimeException {


    private final int statusCode;
    private final String responseBody;

    public LlmException(int statusCode, String responseBody) {
        this(statusCode, responseBody, "模型接口返回 " + statusCode, null);
    }


    public LlmException(int statusCode, String responseBody, String message) {
        this(statusCode, responseBody, message, null);
    }

    public LlmException(int statusCode, String responseBody, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.responseBody = responseBody;
    }

    /**
     * HTTP 状态码；负数表示网络层就失败了，没收到响应。
     */
    public int statusCode() {
        return statusCode;
    }

    /**
     * 服务端返回的原始响应体。排查 400 的时候，报错原文比什么都值钱。
     */
    public String responseBody() {
        return responseBody;
    }

    public boolean isNetworkError() {
        return statusCode < 0;
    }

    public boolean isRateLimited() {
        return statusCode == 429;
    }

    @Override
    public String getMessage() {
        String base = super.getMessage();
        if (responseBody == null || responseBody.isBlank()) {
            return base;
        }
        String body = responseBody.length() > 500 ? responseBody.substring(0, 500) + "…" : responseBody;
        return base + " → " + body;
    }

}
