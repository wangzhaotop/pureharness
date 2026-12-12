package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 上下文拆解：把“下一次请求”的 token 拆成六类资产。
 * <p>
 * 注意它算的不是“历史多大”，而是<b>下一次请求会发出去什么</b>：
 * <ul>
 *   <li>system：基础提示 + 技能 L1 + 压缩摘要（摘要作为 system 的子项）</li>
 *   <li>tools：工具 schema（请求的独立字段，不在 messages 里）</li>
 *   <li>skills：L1 清单 + skill_view / skill_read 加载回来的正文/附件</li>
 *   <li>toolResults：其它工具返回</li>
 *   <li>conversation：user + assistant 正文 + tool_calls 参数</li>
 *   <li>remaining：窗口容量减去已用，是补集，不算进已用</li>
 * </ul>
 * 一个 token 只能进一个桶；否则总数会虚高，报表就失去意义。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class ContextReport {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SUMMARY_MARKER = "【更早对话的摘要】";
    private static final String SKILL_MARKER = "可用技能（先看描述";

    public record Part(String key, String label, long tokens, int count) {
    }

    public record RoundPart(int round, long tokens, int messages) {
    }

    public record ToolPart(String name, long schemaTokens, long resultTokens,
                           long argumentTokens, int calls) {
    }

    private final long windowTokens;
    private final long compactThreshold;
    private final long usedTokens;
    private final long remainingTokens;
    private final double usedPercent;
    private final long summaryTokens;
    private final long skillL1Tokens;
    private final long skillLoadedTokens;
    private final long promptTokens;
    private final long cachedTokens;
    private final long newTokens;
    private final boolean cacheReported;
    private final double cacheHitRate;
    private final int turns;
    private final long averageRequestTokens;
    private final long estimatedRequestsLeft;
    private final List<Part> parts;
    private final List<RoundPart> rounds;
    private final List<ToolPart> tools;

    private ContextReport(long windowTokens, long compactThreshold, long usedTokens,
                          long summaryTokens, long skillL1Tokens, long skillLoadedTokens,
                          long promptTokens, long cachedTokens, int turns,
                          long averageRequestTokens, List<Part> parts,
                          List<RoundPart> rounds, List<ToolPart> tools) {
        this.windowTokens = Math.max(0, windowTokens);
        this.compactThreshold = Math.max(0, compactThreshold);
        this.usedTokens = usedTokens;
        this.remainingTokens = Math.max(0, this.windowTokens - usedTokens);
        this.usedPercent = this.windowTokens <= 0 ? 0 : usedTokens * 100.0 / this.windowTokens;
        this.summaryTokens = summaryTokens;
        this.skillL1Tokens = skillL1Tokens;
        this.skillLoadedTokens = skillLoadedTokens;
        this.promptTokens = promptTokens;
        this.cachedTokens = cachedTokens;
        this.newTokens = Math.max(0, promptTokens - cachedTokens);
        this.cacheReported = promptTokens > 0 && cachedTokens > 0;
        this.cacheHitRate = promptTokens <= 0 ? 0 : Math.min(1.0,
                (double) cachedTokens / promptTokens);
        this.turns = turns;
        this.averageRequestTokens = averageRequestTokens;
        this.estimatedRequestsLeft = averageRequestTokens <= 0
                ? 0 : this.remainingTokens / averageRequestTokens;
        this.parts = List.copyOf(parts);
        this.rounds = List.copyOf(rounds);
        this.tools = List.copyOf(tools);
    }

    /**
     * @param history         当前会话历史
     * @param toolSchemas     {@code ToolRegistry.schemas()} 的结果
     * @param skillSection    {@code SkillRegistry.promptSection()}；没技能传空串
     * @param lastUsage       上一次 AgentLoop 的真实用量；没有传 {@link Usage#ZERO}
     * @param windowTokens    模型上下文窗口容量
     * @param compactThreshold 主动压缩阈值
     */
    public static ContextReport of(List<Message> history,
                                   List<Map<String, Object>> toolSchemas,
                                   String skillSection,
                                   Usage lastUsage,
                                   int windowTokens,
                                   int compactThreshold) {
        List<Message> messages = history == null ? List.of() : history;

        // ===== system：拆基础提示 / 技能 L1 / 摘要 =====
        Message system = messages.stream()
                .filter(message -> Message.SYSTEM.equals(message.role()))
                .findFirst()
                .orElse(null);
        String systemText = system == null ? "" : system.content();
        String beforeSummary = systemText;
        String summaryText = "";
        int summaryIndex = systemText.indexOf(SUMMARY_MARKER);
        if (summaryIndex >= 0) {
            summaryText = systemText.substring(summaryIndex);
            beforeSummary = systemText.substring(0, summaryIndex);
        }
        String skillText = "";
        String beforeSkill = beforeSummary;
        if (skillSection != null && !skillSection.isBlank()) {
            int index = beforeSummary.indexOf(skillSection);
            if (index >= 0) {
                skillText = skillSection;
                beforeSkill = beforeSummary.substring(0, index)
                        + beforeSummary.substring(index + skillSection.length());
            }
        }
        if (skillText.isBlank()) {
            int index = beforeSummary.indexOf(SKILL_MARKER);
            if (index >= 0) {
                skillText = beforeSummary.substring(index);
                beforeSkill = beforeSummary.substring(0, index);
            }
        }

        long systemTotal = system == null ? 0 : TokenEstimator.estimate(system);
        long skillL1 = TokenEstimator.estimate(skillText);
        long summary = TokenEstimator.estimate(summaryText);
        long baseSystem = Math.max(0, systemTotal - skillL1 - summary);

        // 可能还有额外的 system 消息（正常只有一个），并入基础提示
        for (Message message : messages) {
            if (Message.SYSTEM.equals(message.role()) && message != system) {
                baseSystem += TokenEstimator.estimate(message);
            }
        }

        // ===== 工具 schema：请求的独立字段 =====
        long toolSchemaTotal = 0;
        Map<String, Long> schemaByTool = new LinkedHashMap<>();
        if (toolSchemas != null) {
            for (Map<String, Object> schema : toolSchemas) {
                long tokens = TokenEstimator.estimate(writeJson(schema));
                toolSchemaTotal += tokens;
                schemaByTool.merge(schemaName(schema), tokens, Long::sum);
            }
        }

        // ===== messages：会话内容 / 工具结果 / 技能加载 =====
        long conversation = 0;
        long toolResults = 0;
        long skillLoaded = 0;
        int userCount = 0;
        int assistantCount = 0;
        int toolResultCount = 0;
        int round = 0;
        Map<String, String> callNames = new LinkedHashMap<>();
        Map<String, Long> resultByTool = new LinkedHashMap<>();
        Map<String, Long> argumentByTool = new LinkedHashMap<>();
        Map<String, Integer> callCountByTool = new LinkedHashMap<>();
        Map<Integer, Long> roundTokens = new LinkedHashMap<>();
        Map<Integer, Integer> roundMessages = new LinkedHashMap<>();

        for (Message message : messages) {
            if (Message.SYSTEM.equals(message.role())) {
                continue;
            }
            if (Message.USER.equals(message.role())) {
                userCount++;
                round++;
                int tokens = TokenEstimator.estimate(message);
                conversation += tokens;
                roundTokens.merge(round, (long) tokens, Long::sum);
                roundMessages.merge(round, 1, Integer::sum);
                continue;
            }
            if (Message.ASSISTANT.equals(message.role())) {
                assistantCount++;
                int tokens = TokenEstimator.estimate(message);
                conversation += tokens;
                if (round > 0) {
                    roundTokens.merge(round, (long) tokens, Long::sum);
                    roundMessages.merge(round, 1, Integer::sum);
                }
                for (ToolCall call : message.toolCalls()) {
                    callNames.put(call.id(), call.name());
                    callCountByTool.merge(call.name(), 1, Integer::sum);
                    argumentByTool.merge(call.name(),
                            (long) TokenEstimator.estimate(call.arguments()), Long::sum);
                }
                continue;
            }
            if (Message.TOOL.equals(message.role())) {
                String name = callNames.getOrDefault(message.toolCallId(), "unknown");
                long tokens = TokenEstimator.estimate(message);
                resultByTool.merge(name, tokens, Long::sum);
                if (isSkillTool(name)) {
                    skillLoaded += tokens;
                } else {
                    toolResults += tokens;
                    toolResultCount++;
                }
            }
        }

        // ===== 六类资产 =====
        long skills = skillL1 + skillLoaded;
        List<Part> parts = new ArrayList<>();
        parts.add(new Part("system", "系统提示词", baseSystem + summary,
                system == null ? 0 : 1));
        parts.add(new Part("tools", "工具", toolSchemaTotal,
                toolSchemas == null ? 0 : toolSchemas.size()));
        parts.add(new Part("skills", "技能", skills, skills > 0 ? 1 : 0));
        parts.add(new Part("toolResults", "工具结果", toolResults, toolResultCount));
        parts.add(new Part("conversation", "会话内容", conversation,
                userCount + assistantCount));
        long used = parts.stream().mapToLong(Part::tokens).sum();

        // ===== 按轮次 / 按工具 =====
        List<RoundPart> roundParts = roundTokens.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new RoundPart(entry.getKey(), entry.getValue(),
                        roundMessages.getOrDefault(entry.getKey(), 0)))
                .toList();
        List<String> toolNames = new ArrayList<>(schemaByTool.keySet());
        for (String name : resultByTool.keySet()) {
            if (!toolNames.contains(name)) {
                toolNames.add(name);
            }
        }
        for (String name : argumentByTool.keySet()) {
            if (!toolNames.contains(name)) {
                toolNames.add(name);
            }
        }
        List<ToolPart> toolParts = toolNames.stream()
                .map(name -> new ToolPart(name,
                        schemaByTool.getOrDefault(name, 0L),
                        resultByTool.getOrDefault(name, 0L),
                        argumentByTool.getOrDefault(name, 0L),
                        callCountByTool.getOrDefault(name, 0)))
                .sorted(Comparator.comparingLong(
                        (ToolPart tool) -> tool.resultTokens() + tool.argumentTokens()).reversed())
                .toList();

        Usage usage = lastUsage == null ? Usage.ZERO : lastUsage;
        long prompt = usage.isPresent() ? usage.promptTokens() : 0;
        long cached = usage.isPresent() ? usage.cachedTokens() : 0;
        long average = prompt > 0 ? prompt : used;
        return new ContextReport(windowTokens, compactThreshold, used,
                summary, skillL1, skillLoaded, prompt, cached, userCount,
                average, parts, roundParts, toolParts);
    }

    public long usedTokens() {
        return usedTokens;
    }

    public long windowTokens() {
        return windowTokens;
    }

    public long remainingTokens() {
        return remainingTokens;
    }

    public long summaryTokens() {
        return summaryTokens;
    }

    public long skillL1Tokens() {
        return skillL1Tokens;
    }

    public long skillLoadedTokens() {
        return skillLoadedTokens;
    }

    public boolean cacheReported() {
        return cacheReported;
    }

    public double cacheHitRate() {
        return cacheHitRate;
    }

    public int turns() {
        return turns;
    }

    public List<Part> parts() {
        return parts;
    }

    public List<RoundPart> rounds() {
        return rounds;
    }

    public List<ToolPart> tools() {
        return tools;
    }

    /** Web /api/context 的 JSON。 */
    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("windowTokens", windowTokens);
        out.put("compactThreshold", compactThreshold);
        out.put("usedTokens", usedTokens);
        out.put("remainingTokens", remainingTokens);
        out.put("usedPercent", round(usedPercent));
        out.put("summaryTokens", summaryTokens);
        out.put("skillL1Tokens", skillL1Tokens);
        out.put("skillLoadedTokens", skillLoadedTokens);
        out.put("promptTokens", promptTokens);
        out.put("cachedTokens", cachedTokens);
        out.put("newTokens", newTokens);
        out.put("cacheReported", cacheReported);
        out.put("cacheHitRate", round(cacheHitRate * 100));
        out.put("turns", turns);
        out.put("averageRequestTokens", averageRequestTokens);
        out.put("estimatedRequestsLeft", estimatedRequestsLeft);
        out.put("parts", parts);
        out.put("rounds", rounds);
        out.put("tools", tools);
        return out;
    }

    /** CLI /context 的文本版。 */
    public String render() {
        StringBuilder out = new StringBuilder("上下文拆解（估算）\n");
        for (Part part : parts) {
            out.append(String.format("  %-10s %9s  %5.1f%%%n",
                    part.label(), number(part.tokens()), percent(part.tokens())));
            if ("system".equals(part.key()) && summaryTokens > 0) {
                out.append(String.format("    └ 其中摘要 %9s%n", number(summaryTokens)));
            }
            if ("skills".equals(part.key()) && skillLoadedTokens > 0) {
                out.append(String.format("    └ 其中正文/附件 %7s%n", number(skillLoadedTokens)));
            }
        }
        out.append("  ----------------------------------------\n");
        out.append(String.format("  %-10s %9s  %5.1f%% / %s%n",
                "已用", number(usedTokens),
                windowTokens <= 0 ? 0 : usedPercent, number(windowTokens)));
        out.append(String.format("  %-10s %9s  %s%n",
                "剩余", number(remainingTokens),
                windowTokens <= 0 ? "窗口未配置"
                        : String.format("%.1f%%", percentOfWindow(remainingTokens))));
        if (compactThreshold > 0) {
            out.append(String.format("  压缩阈值 %s（已用阈值的 %.1f%%）%n",
                    number(compactThreshold),
                    compactThreshold <= 0 ? 0 : usedTokens * 100.0 / compactThreshold));
        }
        if (promptTokens > 0) {
            out.append(String.format("  上次 API prompt %s：缓存 %s / 新增 %s（命中 %.1f%%）%n",
                    number(promptTokens), number(cachedTokens), number(newTokens),
                    cacheHitRate * 100));
        } else {
            out.append("  上次 API usage：未上报（Mock 模式或网关未返回）\n");
        }
        if (estimatedRequestsLeft > 0) {
            out.append(String.format("  约还能容纳 %s 个请求（按上次 prompt 估算）%n",
                    number(estimatedRequestsLeft)));
        }
        if (!rounds.isEmpty()) {
            out.append("  轮次：");
            for (int i = 0; i < rounds.size(); i++) {
                if (i > 0) {
                    out.append(" · ");
                }
                RoundPart round = rounds.get(i);
                out.append("第").append(round.round()).append("轮 ")
                        .append(shortNumber(round.tokens()));
            }
            out.append('\n');
        }
        if (!tools.isEmpty()) {
            out.append("  工具 Top：");
            for (int i = 0; i < Math.min(5, tools.size()); i++) {
                if (i > 0) {
                    out.append(" · ");
                }
                ToolPart tool = tools.get(i);
                out.append(tool.name()).append(' ')
                        .append(shortNumber(tool.schemaTokens()
                                + tool.resultTokens() + tool.argumentTokens()));
            }
            out.append('\n');
        }
        return out.toString();
    }

    private double percent(long tokens) {
        return usedTokens <= 0 ? 0 : tokens * 100.0 / usedTokens;
    }

    private double percentOfWindow(long tokens) {
        return windowTokens <= 0 ? 0 : tokens * 100.0 / windowTokens;
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String number(long value) {
        return String.format("%,d", value);
    }

    private static String shortNumber(long value) {
        if (value >= 1_000_000) {
            return String.format("%.1fM", value / 1_000_000.0);
        }
        if (value >= 1_000) {
            return String.format("%.1fK", value / 1_000.0);
        }
        return String.valueOf(value);
    }

    private static String writeJson(Map<String, Object> value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private static String schemaName(Map<String, Object> schema) {
        Object function = schema == null ? null : schema.get("function");
        if (function instanceof Map<?, ?> map) {
            Object name = map.get("name");
            if (name != null) {
                return String.valueOf(name);
            }
        }
        return "unknown";
    }

    private static boolean isSkillTool(String name) {
        return "skills_list".equals(name) || "skill_view".equals(name)
                || "skill_read".equals(name);
    }
}
