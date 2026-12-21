package com.henry.rag.rag;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.henry.rag.structured.StructuredColumn;
import com.henry.rag.structured.StructuredQueryResult;
import com.henry.rag.structured.StructuredQueryService;
import com.henry.rag.structured.StructuredTableMeta;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Tool Calling 兜底路由服务。
 *
 * <p>当规则路由无法确定最佳执行方式（低置信度数据查询、向量检索零召回、规则化 SQL 失败）时，
 * 把工具交给大模型自主选择并调用，由模型驱动多轮工具执行：</p>
 *
 * <ol>
 *   <li>调用模型并下发工具定义（{@code queryStructuredData} / {@code searchKnowledgeBase}），
 *       关闭框架内置工具执行（{@code internalToolExecutionEnabled=false}）以接管执行过程；</li>
 *   <li>解析模型返回的 {@code tool_calls}，按工具名执行对应回调，记录每次调用的轨迹
 *       （入参、SQL、命中行数、召回分片、来源、错误）；</li>
 *   <li>把工具结果以 {@code ToolResponseMessage} 回传给模型，最多两轮，让模型在工具失败/为空时
 *       可以换用另一个工具重试；</li>
 *   <li>返回工具轨迹与汇总后的工具结果上下文，由 {@link RagOrchestrator} 生成最终流式回答。</li>
 * </ol>
 */
@Slf4j
@Service
public class ToolCallingService {

    public static final String TOOL_STRUCTURED = "queryStructuredData";
    public static final String TOOL_SEARCH = "searchKnowledgeBase";

    static final String LABEL_STRUCTURED = "结构化查询";
    static final String LABEL_SEARCH = "知识库检索";

    /** 最多规划轮数：第 1 轮选工具，第 2 轮可基于工具结果换工具重试 */
    private static final int MAX_PLAN_ROUNDS = 2;
    /** 单次请求最多执行的工具调用次数，防止模型循环调用 */
    private static final int MAX_TOTAL_TOOL_CALLS = 4;

    private static final int SEARCH_TOP_K = 20;
    private static final double SEARCH_THRESHOLD = 0.1;
    private static final int SEARCH_CHUNK_MAX_CHARS = 1200;
    private static final int SEARCH_CONTEXT_MAX_CHARS = 6000;
    private static final int TOOL_OUTPUT_MAX_CHARS = 6000;
    private static final int COMBINED_CONTEXT_MAX_CHARS = 9000;

    private final ChatModel chatModel;
    private final StructuredQueryService structuredQueryService;
    private final VectorStore vectorStore;
    private final DocLifecycleGuard docLifecycleGuard;
    private final DocumentReranker documentReranker;
    private final HybridRetriever hybridRetriever;

    public ToolCallingService(ChatModel chatModel, StructuredQueryService structuredQueryService,
                              VectorStore vectorStore, DocLifecycleGuard docLifecycleGuard,
                              DocumentReranker documentReranker, HybridRetriever hybridRetriever) {
        this.chatModel = chatModel;
        this.structuredQueryService = structuredQueryService;
        this.vectorStore = vectorStore;
        this.docLifecycleGuard = docLifecycleGuard;
        this.documentReranker = documentReranker;
        this.hybridRetriever = hybridRetriever;
    }

    /**
     * 规划并执行工具调用。
     *
     * @param question   用户问题
     * @param scopeDocKeys 生效的文档 doc_key 范围（null 表示不限制，空集合表示无授权范围）
     * @param tables       范围内可用的结构化表
     * @param extraHint    补充说明（如 SQL 失败原因、零召回提示），可为空
     */
    public ToolPlanOutcome planAndExecute(String question, Set<String> scopeDocKeys,
                                          List<StructuredTableMeta> tables, String extraHint) {
        String q = question == null ? "" : question.strip();
        List<StructuredTableMeta> safeTables = tables == null ? List.of() : tables;
        Set<String> safeScope = scopeDocKeys;

        List<ToolCallTrace> traces = Collections.synchronizedList(new ArrayList<>());
        List<ExecutionRecord> records = Collections.synchronizedList(new ArrayList<>());
        List<SourceReference> references = Collections.synchronizedList(new ArrayList<>());
        Map<String, ToolCallback> callbacks = new LinkedHashMap<>();

        if (!safeTables.isEmpty()) {
            callbacks.put(TOOL_STRUCTURED, buildStringTool(
                    TOOL_STRUCTURED,
                    "对知识库中已抽取的结构化数据表执行只读 SQL 查询。适用于计数、求和、平均、最大最小、排名、"
                            + "按条件筛选、按姓名/班级/字段值精确查找记录等需要精确计算或精确匹配的问题。",
                    "question",
                    "用自然语言完整描述要查询的内容（保留人名、班级、条件等关键信息）",
                    args -> runStructuredTool(args, safeTables, traces, records, references)));
        }
        callbacks.put(TOOL_SEARCH, buildStringTool(
                TOOL_SEARCH,
                "在知识库文档分片中按语义相似度检索原文片段。适用于规章制度、流程、要求、说明、条款等文本类问题，"
                        + "或需要引用文档原文的场景。",
                "query",
                "语义检索的问题或关键词",
                args -> runSearchTool(args, safeScope, traces, records, references)));

        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(buildPlannerSystem(safeTables, extraHint)));
        messages.add(new UserMessage(q));

        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(new ArrayList<>(callbacks.values()))
                .internalToolExecutionEnabled(false)
                .temperature(0.0)
                .build();

        Set<String> executedKeys = new LinkedHashSet<>();
        int executed = 0;
        String directAnswer = null;

        for (int round = 1; round <= MAX_PLAN_ROUNDS; round++) {
            ChatResponse response;
            try {
                response = chatModel.call(new Prompt(new ArrayList<>(messages), options));
            } catch (Exception e) {
                log.warn("Tool Calling 规划第 {} 轮调用失败: {}", round, e.getMessage());
                break;
            }
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                break;
            }
            AssistantMessage output = response.getResult().getOutput();
            List<AssistantMessage.ToolCall> toolCalls = output.getToolCalls();
            if (toolCalls == null || toolCalls.isEmpty()) {
                // 模型未选择工具，仅记录其直接文本，交由编排器降级向量检索
                if (output.getText() != null && !output.getText().isBlank()) {
                    directAnswer = output.getText().strip();
                }
                break;
            }

            // 把带 tool_calls 的助手消息追加进上下文，再追加工具结果消息
            messages.add(output);
            List<ToolResponseMessage.ToolResponse> toolResponses = new ArrayList<>();
            for (AssistantMessage.ToolCall call : toolCalls) {
                String name = call.name() == null ? "" : call.name();
                String rawArgs = call.arguments() == null ? "" : call.arguments();
                String key = name + "|" + rawArgs;
                String toolResult;
                if (executed >= MAX_TOTAL_TOOL_CALLS || !executedKeys.add(key)) {
                    toolResult = "已跳过：重复调用或超过单次请求工具调用上限。";
                } else {
                    ToolCallback callback = callbacks.get(name);
                    if (callback == null) {
                        toolResult = "未知工具：" + name + "，可用工具：" + String.join("、", callbacks.keySet());
                        traces.add(ToolCallTrace.builder()
                                .name(name).label(name).args(rawArgs).success(false).error("未知工具").build());
                    } else {
                        try {
                            toolResult = callback.call(rawArgs.isBlank() ? "{}" : rawArgs);
                        } catch (Exception e) {
                            log.warn("工具 {} 执行异常: {}", name, e.getMessage());
                            String err = safeMessage(e.getMessage());
                            toolResult = "工具执行异常：" + err;
                            traces.add(ToolCallTrace.builder()
                                    .name(name).label(labelOf(name)).args(rawArgs).success(false).error(err).build());
                        }
                    }
                    executed++;
                }
                toolResponses.add(new ToolResponseMessage.ToolResponse(
                        call.id(), name, toolResult == null ? "" : toolResult));
            }
            messages.add(new ToolResponseMessage(toolResponses));
        }

        return new ToolPlanOutcome(new ArrayList<>(traces),
                buildCombinedContext(new ArrayList<>(records), directAnswer),
                directAnswer, new ArrayList<>(references));
    }

    // ---------------------------------------------------------------------
    // 工具实现
    // ---------------------------------------------------------------------

    private String runStructuredTool(String arg, List<StructuredTableMeta> tables,
                                     List<ToolCallTrace> traces, List<ExecutionRecord> records,
                                     List<SourceReference> references) {
        String input = arg == null ? "" : arg.strip();
        List<String> tableLabels = tables.stream()
                .map(StructuredTableMeta::getDisplayName).distinct().toList();
        if (input.isBlank()) {
            String err = "缺少查询问题参数";
            return failTool(TOOL_STRUCTURED, input, tableLabels, err, traces, records,
                    "结构化查询失败：" + err + "。请提供完整的查询问题。");
        }
        StructuredQueryResult result;
        try {
            result = structuredQueryService.execute(input, tables);
        } catch (Exception e) {
            String err = safeMessage(e.getMessage());
            log.warn("结构化查询工具执行异常: {}", err);
            return failTool(TOOL_STRUCTURED, input, tableLabels, err, traces, records,
                    "结构化查询失败：" + err + "。可以改写问题后再次调用 queryStructuredData，或改用 searchKnowledgeBase 检索文档。");
        }
        if (result == null || !result.isSuccess()) {
            String err = safeMessage(result == null ? "未知错误" : result.getError());
            return failTool(TOOL_STRUCTURED, input, tableLabels, err, traces, records,
                    "结构化查询失败：" + err + "。可以改写问题后再次调用 queryStructuredData，或改用 searchKnowledgeBase 检索文档。");
        }
        String markdown = StructuredQueryService.toMarkdownTable(result);
        List<String> usedTables = result.getTables() == null || result.getTables().isEmpty()
                ? tableLabels : result.getTables();
        ToolCallTrace trace = ToolCallTrace.builder()
                .name(TOOL_STRUCTURED).label(LABEL_STRUCTURED).args(input).success(true)
                .sql(result.getSql()).rowCount(result.getRowCount()).tables(usedTables)
                .build();
        List<String> sourceFiles = tables.stream()
                .map(StructuredTableMeta::getFileName)
                .filter(f -> f != null && !f.isBlank())
                .distinct().toList();
        // 结构化查询也产出可引用来源：按命中表登记，附来源文件与命中行数
        Set<String> usedNames = new LinkedHashSet<>(usedTables);
        for (StructuredTableMeta table : tables) {
            if (!usedNames.isEmpty() && table.getDisplayName() != null
                    && !usedNames.contains(table.getDisplayName())) {
                continue;
            }
            int refIndex = references.size() + 1;
            String fileId = table.getFileId() == null ? null : String.valueOf(table.getFileId());
            references.add(SourceReference.fromStructured(refIndex, table.getFileName(), fileId,
                    table.getDisplayName(), result.getRowCount()));
        }
        String output = "数据来源：结构化表「" + String.join("、", usedTables) + "」"
                + (sourceFiles.isEmpty() ? "" : "；来源文件：" + String.join("、", sourceFiles))
                + "\n生成的只读 SQL：\n" + result.getSql()
                + "\n\n共命中 " + result.getRowCount() + " 行，查询结果：\n" + markdown;
        String clipped = truncate(output, TOOL_OUTPUT_MAX_CHARS);
        addRecord(traces, records, trace, clipped);
        return clipped;
    }

    private String failTool(String name, String args, List<String> tables, String error,
                            List<ToolCallTrace> traces, List<ExecutionRecord> records, String returnText) {
        ToolCallTrace trace = ToolCallTrace.builder()
                .name(name).label(LABEL_STRUCTURED).args(args).success(false)
                .tables(tables).error(error).build();
        String clipped = truncate("错误：" + error, TOOL_OUTPUT_MAX_CHARS);
        addRecord(traces, records, trace, clipped);
        return returnText;
    }

    private String runSearchTool(String arg, Set<String> scopeDocKeys,
                                 List<ToolCallTrace> traces, List<ExecutionRecord> records,
                                 List<SourceReference> references) {
        String query = arg == null ? "" : arg.strip();
        if (query.isBlank()) {
            String err = "缺少检索问题参数";
            ToolCallTrace trace = ToolCallTrace.builder()
                    .name(TOOL_SEARCH).label(LABEL_SEARCH).args(query).success(false)
                    .error(err).build();
            addRecord(traces, records, trace, "错误：" + err);
            return "知识库检索失败：" + err + "。请提供检索问题或关键词。";
        }
        List<Document> docs = searchVector(query, scopeDocKeys);
        List<String> sources = collectSources(docs);
        String context = formatContext(docs, references);
        ToolCallTrace trace = ToolCallTrace.builder()
                .name(TOOL_SEARCH).label(LABEL_SEARCH).args(query).success(true)
                .retrievedCount(docs.size())
                .sources(sources.isEmpty() ? null : sources)
                .build();
        String output = docs.isEmpty()
                ? "在知识库中未检索到与「" + query + "」相关的文档片段。"
                : "共召回 " + docs.size() + " 个文档分片：\n" + context;
        String clipped = truncate(output, TOOL_OUTPUT_MAX_CHARS);
        addRecord(traces, records, trace, clipped);
        return clipped;
    }

    private List<Document> searchVector(String query, Set<String> scopeDocKeys) {
        if (scopeDocKeys != null && scopeDocKeys.isEmpty()) {
            return List.of();
        }
        String filter = ScopeFilterBuilder.buildByDocKeys(scopeDocKeys);
        // 剔除已下线/已过期资料的分片，再做空结果判定，避免旧版或过期资料进入工具结果
        List<Document> docs = docLifecycleGuard.keepActive(doSearch(query, filter, SEARCH_THRESHOLD));
        if (docs.isEmpty() && filter != null) {
            // 限定范围内相似度阈值可能过高，放宽阈值再试一次
            docs = docLifecycleGuard.keepActive(doSearch(query, filter, 0.0));
        }
        // 与向量问答一致：召回候选全部进入混合融合与精排，精排后再按精排分数裁剪
        List<Document> merged = hybridRetriever.merge(query, scopeDocKeys, dedupe(docs));
        // 与向量问答一致：精排裁剪后展开为父分片上下文
        return ParentContextExpander.expand(
                RelevanceFilter.filterAfterRerank(documentReranker.rerank(query, merged)));
    }

    private List<Document> doSearch(String query, String filter, double threshold) {
        try {
            SearchRequest.Builder builder = SearchRequest.builder()
                    .query(query)
                    .topK(SEARCH_TOP_K)
                    .similarityThreshold(threshold);
            if (filter != null) {
                builder.filterExpression(filter);
            }
            List<Document> docs = vectorStore.similaritySearch(builder.build());
            return docs == null ? List.of() : docs;
        } catch (Exception e) {
            log.warn("Tool Calling 知识库检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 拼装检索上下文，同时登记与【资料 n】编号一致的分片级引用；
     * 多次检索时编号顺延，避免同一个 [n] 指向两段不同原文。
     */
    private String formatContext(List<Document> docs, List<SourceReference> references) {
        StringBuilder sb = new StringBuilder();
        int localChars = 0;
        for (Document doc : docs) {
            String text = doc.getText();
            if (text == null || text.isBlank()) {
                continue;
            }
            int index = references.size() + 1;
            String block = "【资料 " + index + "｜来源：" + docSource(doc) + "】\n"
                    + truncate(text, SEARCH_CHUNK_MAX_CHARS) + "\n\n";
            if (localChars + block.length() > SEARCH_CONTEXT_MAX_CHARS) {
                break;
            }
            sb.append(block);
            localChars += block.length();
            Map<String, Object> metadata = doc.getMetadata();
            String fileId = metadata != null && metadata.get("fileId") != null
                    ? String.valueOf(metadata.get("fileId")) : null;
            Integer chunkIndex = metadata != null && metadata.get("chunkIndex") instanceof Number n
                    ? n.intValue() : null;
            references.add(SourceReference.fromChunk(index, docSource(doc), fileId, chunkIndex,
                    doc.getText(), doc.getScore()));
        }
        return sb.toString();
    }

    private static List<Document> dedupe(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return new ArrayList<>();
        }
        Map<String, Document> map = new LinkedHashMap<>();
        for (Document doc : docs) {
            if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                continue;
            }
            String key = doc.getId() == null ? String.valueOf(doc.getText().hashCode()) : doc.getId();
            map.putIfAbsent(key, doc);
        }
        return new ArrayList<>(map.values());
    }

    private static List<String> collectSources(List<Document> docs) {
        Set<String> sources = new LinkedHashSet<>();
        for (Document doc : docs) {
            String source = docSource(doc);
            if (source != null && !source.isBlank()) {
                sources.add(source);
            }
        }
        return new ArrayList<>(sources);
    }

    private static String docSource(Document doc) {
        Map<String, Object> metadata = doc.getMetadata();
        if (metadata != null) {
            Object fileName = metadata.get("fileName");
            if (fileName != null && !String.valueOf(fileName).isBlank()) {
                return String.valueOf(fileName);
            }
            Object source = metadata.get("source");
            if (source != null && !String.valueOf(source).isBlank()) {
                return String.valueOf(source);
            }
        }
        return "未知来源";
    }

    // ---------------------------------------------------------------------
    // 工具回调构造：单字符串入参，容错解析模型生成的 JSON 参数
    // ---------------------------------------------------------------------

    private static ToolCallback buildStringTool(String name, String description, String paramName,
                                                String paramDescription, Function<String, String> executor) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", "string");
        property.put("description", paramDescription);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(paramName, property);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of(paramName));
        ToolDefinition definition = DefaultToolDefinition.builder()
                .name(name)
                .description(description)
                .inputSchema(JSON.toJSONString(schema))
                .build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                return executor.apply(extractArgument(toolInput, paramName));
            }
        };
    }

    /**
     * 从模型生成的工具参数 JSON 中提取字符串入参；对非标准输出做容错，
     * 例如带换行的原始文本、缺少参数名、多余包裹引号等。
     */
    static String extractArgument(String argumentsJson, String paramName) {
        if (argumentsJson == null) {
            return "";
        }
        String raw = argumentsJson.strip();
        if (raw.isEmpty()) {
            return "";
        }
        try {
            JSONObject obj = JSON.parseObject(raw);
            if (obj != null && !obj.isEmpty()) {
                Object value = obj.get(paramName);
                if (value == null) {
                    for (Object candidate : obj.values()) {
                        if (candidate instanceof String s && !s.isBlank()) {
                            value = s;
                            break;
                        }
                    }
                }
                if (value == null) {
                    value = obj.values().iterator().next();
                }
                if (value != null) {
                    String text = String.valueOf(value).strip();
                    if (!text.isEmpty()) {
                        return text;
                    }
                }
            }
        } catch (Exception ignore) {
            // 非 JSON 参数：按原始文本处理
        }
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw = raw.substring(1, raw.length() - 1);
        }
        return raw.strip();
    }

    // ---------------------------------------------------------------------
    // 提示词与上下文构造
    // ---------------------------------------------------------------------

    private static String buildPlannerSystem(List<StructuredTableMeta> tables, String extraHint) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                你是「Henry RAG」知识库系统的工具路由规划器。规则路由未能确定该问题的最佳执行方式，请你根据用户问题选择工具获取事实依据。
                要求：
                1. 必须调用至少一个工具，不要凭空直接回答；必要时可以同时调用多个工具；
                2. 涉及具体人名、班级、字段值，或需要计数、求和、平均、排名、筛选、排序等精确计算时，优先调用 queryStructuredData；
                3. 涉及制度、规定、流程、说明、条款、职责等文本内容时，调用 searchKnowledgeBase；
                4. 工具入参必须完整、独立地复述用户问题，保留人名、班级、条件等关键信息，不要遗漏限定条件；
                5. 若某个工具返回失败或没有结果，可换用另一个工具再试；
                6. 不要向用户解释你的选择过程。
                """);
        if (extraHint != null && !extraHint.isBlank()) {
            sb.append("\n【补充说明】").append(extraHint).append("\n");
        }
        if (tables.isEmpty()) {
            sb.append("\n当前范围内没有可用的结构化数据表，请使用 searchKnowledgeBase 工具。\n");
        } else {
            sb.append("\n【可用的结构化数据表】\n").append(describeTables(tables));
        }
        return sb.toString();
    }

    private static String describeTables(List<StructuredTableMeta> tables) {
        StringBuilder sb = new StringBuilder();
        for (StructuredTableMeta table : tables) {
            sb.append("- 表：").append(table.getDisplayName())
                    .append("（").append(table.getTableName()).append("）");
            if (table.getFileName() != null && !table.getFileName().isBlank()) {
                sb.append("，来源文件：").append(table.getFileName());
            }
            if (table.getRowCount() != null) {
                sb.append("，共 ").append(table.getRowCount()).append(" 行");
            }
            sb.append("\n  字段：");
            if (table.getColumns() != null) {
                List<String> cols = new ArrayList<>();
                for (StructuredColumn col : table.getColumns()) {
                    StringBuilder c = new StringBuilder(col.getName());
                    if (col.getDescription() != null && !col.getDescription().isBlank()) {
                        c.append("(").append(abbreviate(col.getDescription(), 30)).append(")");
                    }
                    if (col.getSamples() != null && !col.getSamples().isEmpty()) {
                        List<String> samples = col.getSamples().stream()
                                .filter(s -> s != null && !s.isBlank()).limit(4).toList();
                        if (!samples.isEmpty()) {
                            c.append(" 示例:").append(String.join("/", samples));
                        }
                    }
                    cols.add(c.toString());
                }
                sb.append(String.join("，", cols));
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    private static String buildCombinedContext(List<ExecutionRecord> records, String directAnswer) {
        if (records.isEmpty()) {
            return directAnswer == null ? "" : directAnswer;
        }
        StringBuilder sb = new StringBuilder();
        int index = 1;
        for (ExecutionRecord record : records) {
            ToolCallTrace trace = record.trace;
            sb.append("【工具 ").append(index++).append("：").append(trace.getName())
                    .append("（").append(trace.getLabel()).append("）｜入参：")
                    .append(abbreviate(trace.getArgs(), 200)).append("｜状态：")
                    .append(Boolean.TRUE.equals(trace.getSuccess()) ? "成功" : "失败").append("】\n");
            if (!Boolean.TRUE.equals(trace.getSuccess()) && trace.getError() != null) {
                sb.append("错误：").append(trace.getError()).append("\n");
            }
            if (record.resultText != null && !record.resultText.isBlank()) {
                sb.append(record.resultText.strip()).append("\n");
            }
            sb.append("\n");
            if (sb.length() > COMBINED_CONTEXT_MAX_CHARS) {
                break;
            }
        }
        String context = sb.toString();
        if (context.length() > COMBINED_CONTEXT_MAX_CHARS) {
            context = context.substring(0, COMBINED_CONTEXT_MAX_CHARS) + "\n…（工具结果过长，已截断）";
        }
        return context;
    }

    private static void addRecord(List<ToolCallTrace> traces, List<ExecutionRecord> records,
                                  ToolCallTrace trace, String resultText) {
        traces.add(trace);
        records.add(new ExecutionRecord(trace, resultText));
    }

    private static String labelOf(String toolName) {
        if (TOOL_STRUCTURED.equals(toolName)) {
            return LABEL_STRUCTURED;
        }
        if (TOOL_SEARCH.equals(toolName)) {
            return LABEL_SEARCH;
        }
        return toolName;
    }

    private static String safeMessage(String message) {
        if (message == null || message.isBlank()) {
            return "未知错误";
        }
        return message.length() > 160 ? message.substring(0, 160) + "…" : message;
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    /** 单次工具调用的内部记录：轨迹 + 供最终回答使用的文本结果 */
    private static final class ExecutionRecord {
        private final ToolCallTrace trace;
        private final String resultText;

        private ExecutionRecord(ToolCallTrace trace, String resultText) {
            this.trace = trace;
            this.resultText = resultText;
        }
    }
}
