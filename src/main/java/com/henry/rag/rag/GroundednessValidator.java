package com.henry.rag.rag;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 生成后回答忠实度校验：
 * <ol>
 *   <li>确定性规则（{@link GroundingRules}）：数字一致性 + 引用覆盖，零延迟；</li>
 *   <li>大模型语义核查：把回答与引用资料交给模型逐条判断结论是否有资料支撑，识别「资料没提但说得很像」的软幻觉；</li>
 *   <li>任何一步失败都不影响回答本身，仅降级为规则校验结果。</li>
 * </ol>
 */
@Slf4j
@Component
public class GroundednessValidator {

    private static final int MAX_ANSWER_CHARS = 3500;
    private static final int MAX_EVIDENCE_CHARS = 6000;
    private static final int PER_SOURCE_CHARS = 1200;
    private static final int MAX_LLM_ISSUES = 5;
    private static final int MAX_TOTAL_ISSUES = 8;

    private static final String JUDGE_SYSTEM_PROMPT = """
            你是严格的知识库回答事实核查员。请逐条核对【回答】中的事实性结论是否被【资料】支持。
            核查规则：
            1. 只核查事实性结论（数字、金额、比例、时间、人名、班级、规则条款、结论），忽略开场白、过渡语、格式标记与建议；
            2. 对「有支撑」从宽认定：只要结论能在资料原文中直接找到，或可由原文同义转述得到，就视为有支撑；不要因为用词、错别字、语序差异或表述繁简而列入 unsupported；
            3. 只有明确属于以下三种情况才列入 unsupported：a) 资料完全未提及；b) 与资料内容矛盾；c) 超出资料范围的外部知识或主观推断。reason 必须以「资料未提及」「与资料矛盾」「超出资料范围」三者之一开头；
            4. claim 原样摘录回答中的问题句（最多 80 字）；sources 填相关来源编号数组，没有则为空数组；
            5. 最多列 5 条；如果每条结论都有资料依据，必须输出 {"unsupported":[]}；
            6. 只输出严格 JSON，不要输出 Markdown 代码块或任何额外文字。
            输出格式：{"unsupported":[{"claim":"...","reason":"...","sources":[]}]}
            """;

    /** 只接受明确属于三类依据缺失的核查理由，过滤模型自相矛盾或吹毛求疵的误报 */
    private static final String[] VALID_REASON_PREFIXES = {
            "资料未提及", "资料中未提及", "资料没有提及", "资料中没有", "资料未覆盖",
            "与资料矛盾", "与资料不一致", "超出资料范围", "缺乏资料依据", "无资料依据", "资料无法支持"
    };

    private final ChatClient chatClient;
    private final boolean enabled;
    private final boolean llmEnabled;
    private final long timeoutMs;
    private final ExecutorService judgeExecutor;

    public GroundednessValidator(ChatModel chatModel,
                                 @Value("${kb.guard.grounding.enabled:true}") boolean enabled,
                                 @Value("${kb.guard.grounding.llm-enabled:true}") boolean llmEnabled,
                                 @Value("${kb.guard.grounding.timeout-ms:12000}") long timeoutMs) {
        this.chatClient = chatModel == null ? null : ChatClient.builder(chatModel).build();
        this.enabled = enabled;
        this.llmEnabled = llmEnabled;
        this.timeoutMs = Math.max(500, timeoutMs);
        this.judgeExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "rag-grounding-judge");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        judgeExecutor.shutdownNow();
    }

    /**
     * 校验一条完整回答。
     *
     * @param question   用户问题
     * @param answer     已清洗过引用的完整回答
     * @param references 本轮实际提供给模型的引用资料
     */
    public GroundingResult validate(String question, String answer, List<SourceReference> references) {
        return validate(question, answer, references, true);
    }

    /**
     * 校验一条完整回答，可关闭引用覆盖检查（如以数据表为主的回答）。
     */
    public GroundingResult validate(String question, String answer, List<SourceReference> references,
                                    boolean requireCitations) {
        if (!enabled) {
            return GroundingResult.skipped();
        }
        List<SourceReference> refs = references == null ? List.of() : references;
        if (answer == null || answer.isBlank() || refs.isEmpty()) {
            return GroundingResult.skipped();
        }

        List<GroundingIssue> issues = new ArrayList<>(GroundingRules.check(answer, refs, requireCitations));
        boolean llmChecked = false;
        // 纯拒答回答不含事实结论，跳过语义核查：模型偶尔把拒答话术或资料片段当成「无依据结论」误报
        boolean pureRefusal = pureRefusal(answer);
        if (!pureRefusal && llmEnabled && chatClient != null) {
            LlmOutcome outcome = verifyClaims(question, answer, refs);
            llmChecked = outcome.checked();
            for (GroundingIssue issue : outcome.issues()) {
                // 模型偶尔把用户原问题当成「无依据结论」摘录出来，属于误报，直接丢弃
                if (GroundingIssue.TYPE_CLAIM.equals(issue.getType())
                        && isQuestionEcho(issue.getSentence(), question)) {
                    continue;
                }
                issues.add(issue);
            }
        }

        int numericCount = 0;
        int uncitedCount = 0;
        int claimCount = 0;
        for (GroundingIssue issue : issues) {
            if (GroundingIssue.TYPE_NUMBER.equals(issue.getType())) {
                numericCount++;
            } else if (GroundingIssue.TYPE_CITATION.equals(issue.getType())) {
                uncitedCount++;
            } else if (GroundingIssue.TYPE_CLAIM.equals(issue.getType())) {
                claimCount++;
            }
        }
        String status = issues.isEmpty() ? GroundingResult.STATUS_PASS : GroundingResult.STATUS_WARN;
        String summary = buildSummary(status, numericCount, uncitedCount, claimCount, llmChecked,
                !pureRefusal && llmEnabled && !llmChecked);
        List<GroundingIssue> capped = issues.size() > MAX_TOTAL_ISSUES
                ? new ArrayList<>(issues.subList(0, MAX_TOTAL_ISSUES)) : issues;
        return GroundingResult.builder()
                .enabled(true)
                .llmChecked(llmChecked)
                .status(status)
                .summary(summary)
                .numericIssueCount(numericCount)
                .uncitedIssueCount(uncitedCount)
                .claimIssueCount(claimCount)
                .issues(capped)
                .build();
    }

    /** 回答的每一句是否都是拒答 / 无信息话术（此时没有可核查的事实结论）。 */
    static boolean pureRefusal(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        List<String> sentences = GroundingRules.splitSentences(answer);
        if (sentences.isEmpty()) {
            return false;
        }
        for (String sentence : sentences) {
            if (!sentence.isBlank() && !GroundingRules.isRefusal(sentence)) {
                return false;
            }
        }
        return true;
    }

    private LlmOutcome verifyClaims(String question, String answer, List<SourceReference> references) {
        try {
            String evidence = buildEvidence(references);
            if (evidence.isBlank()) {
                return new LlmOutcome(false, List.of());
            }
            String user = "【用户问题】\n" + truncate(question, 500)
                    + "\n\n【回答】\n" + truncate(answer, MAX_ANSWER_CHARS)
                    + "\n\n【资料】\n" + evidence;
            // 语义核查是增强项：限制等待时间，避免模型接口重试把回答收尾拖到几十秒
            Future<String> future = judgeExecutor.submit(() -> chatClient.prompt()
                    .system(JUDGE_SYSTEM_PROMPT)
                    .user(user)
                    .call()
                    .content());
            String raw;
            try {
                raw = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
                log.warn("回答语义核查超时（{}ms），仅保留规则校验结果", timeoutMs);
                return new LlmOutcome(false, List.of());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new LlmOutcome(false, List.of());
            } catch (ExecutionException e) {
                throw new IllegalStateException(e.getCause() == null ? "语义核查执行失败" : e.getCause().getMessage(), e.getCause());
            }
            return new LlmOutcome(true, parseLlmIssues(raw));
        } catch (Exception e) {
            log.warn("回答语义核查失败，仅保留规则校验结果: {}", e.getMessage());
            return new LlmOutcome(false, List.of());
        }
    }

    private static String buildEvidence(List<SourceReference> references) {
        StringBuilder sb = new StringBuilder();
        for (SourceReference ref : references) {
            if (ref == null || ref.getIndex() == null) {
                continue;
            }
            String content = ref.getContent();
            if (content == null || content.isBlank()) {
                content = ref.getSnippet();
            }
            if (content == null || content.isBlank()) {
                continue;
            }
            String block = "[" + ref.getIndex() + "] "
                    + (ref.getFileName() == null ? "未知来源" : ref.getFileName()) + "\n"
                    + truncate(content, PER_SOURCE_CHARS) + "\n\n";
            if (sb.length() + block.length() > MAX_EVIDENCE_CHARS) {
                break;
            }
            sb.append(block);
        }
        return sb.toString().strip();
    }

    /**
     * 解析语义核查返回的 JSON；兼容模型偶尔包裹 ```json 代码块。
     */
    static List<GroundingIssue> parseLlmIssues(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("语义核查返回为空");
        }
        String cleaned = raw.replaceAll("(?s)```(?:json)?", "").strip();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("语义核查返回不是 JSON");
        }
        JSONObject obj = JSON.parseObject(cleaned.substring(start, end + 1));
        JSONArray array = obj == null ? null : obj.getJSONArray("unsupported");
        List<GroundingIssue> issues = new ArrayList<>();
        if (array == null) {
            return issues;
        }
        for (int i = 0; i < array.size() && issues.size() < MAX_LLM_ISSUES; i++) {
            JSONObject item = array.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String claim = item.getString("claim");
            if (claim == null || claim.isBlank()) {
                continue;
            }
            if (GroundingRules.isRefusal(claim)) {
                // 「未找到相关信息」这类拒答话术本身不含资料事实，模型将其标为「资料未提及」属于误报
                continue;
            }
            String reason = item.getString("reason");
            if (!hasValidGapReason(reason)) {
                // 理由不符合「资料未提及/矛盾/超出范围」三类，视为模型误报，不展示给用户
                continue;
            }
            List<Integer> sources = new ArrayList<>();
            JSONArray src = item.getJSONArray("sources");
            if (src != null) {
                for (int j = 0; j < src.size(); j++) {
                    Integer n = src.getInteger(j);
                    if (n != null && !sources.contains(n)) {
                        sources.add(n);
                    }
                }
            }
            issues.add(GroundingIssue.builder()
                    .type(GroundingIssue.TYPE_CLAIM)
                    .sentence(truncate(claim, 100))
                    .detail(reason == null || reason.isBlank() ? "资料中未找到依据" : truncate(reason, 80))
                    .sources(sources)
                    .build());
        }
        return issues;
    }

    /**
     * 语义核查摘录的「无依据结论」是否只是用户原问题的回声（模型把问题当成结论摘录的误报）。
     */
    static boolean isQuestionEcho(String claim, String question) {
        if (claim == null || claim.isBlank() || question == null || question.isBlank()) {
            return false;
        }
        String c = claim.replaceAll("[\\s\\p{P}\\p{S}]", "");
        String q = question.replaceAll("[\\s\\p{P}\\p{S}]", "");
        if (c.length() < 4 || q.length() < 4) {
            return false;
        }
        return q.contains(c) || c.contains(q);
    }

    private static boolean hasValidGapReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return false;
        }
        String trimmed = reason.strip();
        for (String prefix : VALID_REASON_PREFIXES) {
            if (trimmed.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String buildSummary(String status, int numericCount, int uncitedCount,
                                       int claimCount, boolean llmChecked, boolean llmUnavailable) {
        if (GroundingResult.STATUS_PASS.equals(status)) {
            if (llmChecked) {
                return "未发现无依据内容，已逐条核对引用资料";
            }
            if (llmUnavailable) {
                return "数字与引用规则校验通过（语义核查暂不可用）";
            }
            return "数字与引用规则校验通过";
        }
        List<String> parts = new ArrayList<>();
        if (numericCount > 0) {
            parts.add(numericCount + " 处数字未在资料中找到依据");
        }
        if (uncitedCount > 0) {
            parts.add(uncitedCount + " 个结论句未标注引用");
        }
        if (claimCount > 0) {
            parts.add(claimCount + " 条结论缺少资料支撑");
        }
        String summary = String.join("；", parts);
        if (llmUnavailable) {
            summary += "（语义核查暂不可用）";
        }
        return summary;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String s = text.strip();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private record LlmOutcome(boolean checked, List<GroundingIssue> issues) {
    }
}
