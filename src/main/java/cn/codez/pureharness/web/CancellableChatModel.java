package cn.codez.pureharness.web;

import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.LlmException;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 在模型调用前检查当前 run 是否被取消。
 * <p>
 * JDK 的 HttpClient 无法可靠中断一个正在等待响应的请求，所以这里做的是"软取消"：
 * 当前这次模型调用返回后，下一次调用之前退出循环。对长任务来说，这比 UI 上的停止按钮
 * 完全没反应要好，也不会粗暴地打断网络流。
 */
final class CancellableChatModel implements ChatModel {

    private final ChatModel delegate;

    CancellableChatModel(ChatModel delegate) {
        this.delegate = delegate;
    }

    @Override
    public String modelName() {
        return delegate.modelName();
    }

    @Override
    public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
        checkCancelled();
        return delegate.chat(messages, tools);
    }

    @Override
    public ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                   Consumer<String> onDelta, Consumer<String> onReasoningDelta) {
        checkCancelled();
        return delegate.chatStream(messages, tools, onDelta, onReasoningDelta);
    }

    private void checkCancelled() {
        RunContext context = WebApprover.CURRENT.get();
        if (context != null && context.cancelled()) {
            throw new LlmException(-2, null, "已停止");
        }
    }
}
