package com.henry.rag.rag;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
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
import java.util.regex.Pattern;

/**
 * 查询改写（多轮指代消解）：把依赖上文的追问改写成独立完整的问句，再用于路由与检索。
 *
 * <p>典型场景：「迟到罚款多少？」→「那上班玩游戏呢？」。原句直接拿去检索会丢失上文主语，
 * 召回质量明显下降；改写后变成「上班玩游戏罚款多少？」，向量 / BM25 / 精排都能正常命中。</p>
 *
 * <ol>
 *   <li>只在存在对话历史且问题短小或含指代词时才调用模型，独立完整的问题零延迟直接返回；</li>
 *   <li>改写只做指代消解与省略补全，不回答问题、不扩写、不引入新事实；</li>
 *   <li>超时、异常或模型输出异常时一律回退原问题，改写失败不影响问答主流程。</li>
 * </ol>
 */
@Slf4j
@Component
public class QueryRewriter {

    private static final String REWRITE_SYSTEM_PROMPT = """
            你是知识库问答系统的查询改写器。请根据最近几轮对话，把用户的最新问题改写成一句不依赖上下文、语义完整的独立问句，用于后续检索。
            规则：
            1. 只做指代消解与省略补全（例如上文问「迟到罚款多少」，最新问题是「那玩游戏呢」，可改写为「上班玩游戏罚款多少」），不要回答问题；
            2. 如果最新问题本身已经完整、不依赖上文，原样输出；
            3. 保留原问题中的关键实体、数字与限定词，不要把「呢」类追问补成原文没有的内容，也不要添加推测；
            4. 不要改变原问题的提问意图（问处罚就问处罚，问金额就问金额）；
            5. 只输出改写后的问句本身，不要输出解释、引号、「改写为：」等前缀；
            6. 长度控制在 60 字以内。
            """;

    /** 含指代 / 承接 / 省略特征的追问句：命中后即使较长也做改写 */
    private static final Pattern REFERENCE_MARKERS = Pattern.compile(
            "(那|这|它|他|她|其|该|此|上述|上面|前面|刚才|之前|同样|还有|另外|然后|呢|这种|那种|"
                    + "这个|那个|这些|那些|同样情况|对应的|分别)");

    /** 短问题大概率省略了主语或对象，只要存在历史就尝试改写 */
    private static final int SHORT_QUESTION_CHARS = 12;

    /** 改写结果允许的最大长度（超过视为模型跑题，回退原问题） */
    private static final int MAX_REWRITE_CHARS = 80;

    /** 单条历史消息在提示词中的最大字符数 */
    private static final int MAX_HISTORY_MESSAGE_CHARS = 180;

    private static final String SCOPE_MEMORY_MARK = "#scope-";

    private final ChatClient chatClient;
    private final ChatMemoryRepository memoryRepository;
    private final boolean enabled;
    private final long timeoutMs;
    private final int maxHistoryMessages;
    private final ExecutorService rewriteExecutor;

    public QueryRewriter(ChatModel chatModel,
                         ChatMemoryRepository memoryRepository,
                         @Value("${kb.rag.rewrite.enabled:true}") boolean enabled,
                         @Value("${kb.rag.rewrite.timeout-ms:3000}") long timeoutMs,
                         @Value("${kb.rag.rewrite.max-history-messages:6}") int maxHistoryMessages) {
        this.chatClient = chatModel == null ? null : ChatClient.builder(chatModel).build();
        this.memoryRepository = memoryRepository;
        this.enabled = enabled;
        this.timeoutMs = Math.max(500, timeoutMs);
        this.maxHistoryMessages = Math.max(2, maxHistoryMessages);
        this.rewriteExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "rag-query-rewrite");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        rewriteExecutor.shutdownNow();
    }

    /**
     * 把最新问题改写为独立问句；不需要改写或改写失败时返回原问题。
     *
     * @param question       用户最新提问
     * @param conversationId 当前会话对应的对话记忆 ID（可能带范围后缀，内部按前缀聚合）
     */
    public String rewrite(String question, String conversationId) {
        if (question == null || question.isBlank()) {
            return question;
        }
        String q = question.strip();
        if (!enabled || chatClient == null || memoryRepository == null
                || conversationId == null || conversationId.isBlank()) {
            return q;
        }
        try {
            List<String> history = recentHistory(conversationId);
            if (history.isEmpty() || !needsRewrite(q, history)) {
                return q;
            }
            String raw = callModel(q, history);
            String rewritten = cleanRewrite(raw);
            if (rewritten == null || rewritten.equals(q)) {
                return q;
            }
            return rewritten;
        } catch (Exception e) {
            log.debug("查询改写失败，回退原问题: {}", e.getMessage());
            return q;
        }
    }

    /**
     * 是否需要改写：必须有历史对话，且问题短小（大概率省略）或含指代词。
     */
    static boolean needsRewrite(String question, List<String> history) {
        if (question == null || question.isBlank() || history == null || history.isEmpty()) {
            return false;
        }
        String q = question.strip();
        if (q.length() <= SHORT_QUESTION_CHARS) {
            return true;
        }
        return REFERENCE_MARKERS.matcher(q).find();
    }

    /**
     * 清洗模型输出：去掉围栏、引号、「改写为：」类前缀，取首句；不可用时返回 null。
     */
    static String cleanRewrite(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.replaceAll("(?m)^\\s*```[^\\n]*$", " ");
        String chosen = null;
        for (String line : text.split("\\r?\\n")) {
            if (line == null) {
                continue;
            }
            String candidate = line.strip();
            if (candidate.isEmpty()) {
                continue;
            }
            candidate = candidate.replaceFirst("^(改写(后|成|为)?(的)?(问句|问题|查询)?[:：]\\s*)", "");
            candidate = candidate.replaceFirst("^(用户问题|最新问题|问句|答案)[:：]\\s*", "");
            candidate = candidate.replaceAll("^[\"“”「」『』'`]+|[\"“”「」『』'`]+$", "").strip();
            if (!candidate.isEmpty()) {
                chosen = candidate;
                break;
            }
        }
        if (chosen == null || chosen.length() > MAX_REWRITE_CHARS) {
            return null;
        }
        if (chosen.contains("无法改写") || chosen.contains("无法确定")) {
            return null;
        }
        return chosen;
    }

    /**
     * 组装改写提示词里的对话上下文：只保留最近若干条用户 / 助手消息。
     */
    static String buildUserPrompt(String question, List<String> historyLines) {
        StringBuilder sb = new StringBuilder("【最近对话】\n");
        if (historyLines != null) {
            for (String line : historyLines) {
                if (line != null && !line.isBlank()) {
                    sb.append(line).append('\n');
                }
            }
        }
        sb.append("\n【最新问题】").append(question).append('\n');
        sb.append("请输出改写后的独立问句：");
        return sb.toString();
    }

    private String callModel(String question, List<String> history) throws Exception {
        String userPrompt = buildUserPrompt(question, history);
        Future<String> future = rewriteExecutor.submit(() -> chatClient.prompt()
                .system(REWRITE_SYSTEM_PROMPT)
                .user(userPrompt)
                .call()
                .content());
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            log.debug("查询改写超时（{}ms），回退原问题", timeoutMs);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return null;
        } catch (ExecutionException e) {
            log.debug("查询改写模型调用失败，回退原问题: {}", e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
            return null;
        }
    }

    /**
     * 读取会话最近的历史消息：优先精确匹配会话 ID 的记忆，没有则找带同会话前缀的范围记忆
     * （按范围隔离的记忆 ID 形如 {conversationId}#scope-xxxx），取消息数最多的一份。
     */
    private List<String> recentHistory(String conversationId) {
        try {
            List<Message> exact = safeFind(conversationId);
            List<Message> picked = exact;
            if (picked.isEmpty()) {
                String prefix = conversationId + SCOPE_MEMORY_MARK;
                List<String> ids = memoryRepository.findConversationIds();
                String bestId = null;
                List<Message> best = List.of();
                if (ids != null) {
                    for (String id : ids) {
                        if (id == null || !id.startsWith(prefix)) {
                            continue;
                        }
                        List<Message> candidate = safeFind(id);
                        if (candidate.size() > best.size()) {
                            best = candidate;
                            bestId = id;
                        }
                    }
                }
                if (bestId != null) {
                    picked = best;
                }
            }
            List<String> lines = new ArrayList<>();
            int from = Math.max(0, picked.size() - maxHistoryMessages);
            for (Message message : picked.subList(from, picked.size())) {
                if (message == null || message.getText() == null || message.getText().isBlank()) {
                    continue;
                }
                MessageType type = message.getMessageType();
                String role;
                if (MessageType.USER.equals(type)) {
                    role = "用户";
                } else if (MessageType.ASSISTANT.equals(type)) {
                    role = "助手";
                } else {
                    continue;
                }
                lines.add(role + "：" + compact(message.getText()));
            }
            return lines;
        } catch (Exception e) {
            log.debug("读取对话历史失败，跳过查询改写: {}", e.getMessage());
            return List.of();
        }
    }

    private List<Message> safeFind(String conversationId) {
        try {
            List<Message> messages = memoryRepository.findByConversationId(conversationId);
            return messages == null ? List.of() : messages;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String compact(String text) {
        String s = text.replaceAll("\\s+", " ").strip();
        return s.length() <= MAX_HISTORY_MESSAGE_CHARS ? s : s.substring(0, MAX_HISTORY_MESSAGE_CHARS) + "…";
    }
}
