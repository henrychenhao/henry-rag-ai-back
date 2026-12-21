package com.henry.rag.rag;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.access.AccessControlService;
import com.henry.rag.access.AccessScope;
import com.henry.rag.access.AuditService;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.structured.StructuredDataService;
import com.henry.rag.structured.StructuredQueryResult;
import com.henry.rag.structured.StructuredQueryService;
import com.henry.rag.structured.StructuredTableMeta;
import com.henry.rag.utils.DocLifecyclePolicy;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.PromptChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * RAG 问答编排器：把一次提问按路由分派到三条执行链路。
 *
 * <ul>
 *   <li><b>限定范围向量检索</b>：按 sources（显式勾选或自动定位）生成 Milvus 元数据过滤，
 *       只在该范围内的分片里做 Top-K 召回，解决「勾了文档却仍答到别的文档」的问题；</li>
 *   <li><b>结构化查询（Text-to-SQL）</b>：由 LLM 基于登记表结构生成只读 SQL，
 *       经 {@link com.henry.rag.structured.SqlGuard} 校验后精确统计，失败自动降级向量检索；</li>
 *   <li><b>Map-Reduce 总结</b>：取范围内全部（或尽可能多）分片，按字符预算分批并行提炼要点，
 *       再把要点汇总为流式回答，解决 Top-K 覆盖不全导致的漏项、数错人数的问题；</li>
 *   <li><b>Tool Calling 兜底</b>：规则路由置信度不足（低置信度数据查询、向量零召回、规则化 SQL 失败）时，
 *       把 {@code queryStructuredData} / {@code searchKnowledgeBase} 工具交给大模型自主选择并执行，
 *       再由工具结果生成最终回答。</li>
 * </ul>
 *
 * <p>所有模式统一以 SSE 输出：先发一条 {@code event: meta}（路由模式、范围、召回数、SQL 等），
 * 再逐 token 发 {@code event: message}。</p>
 */
@Slf4j
@Service
public class RagOrchestrator {

    /** 向量召回候选数：先多召回交给混合融合与精排筛选，不在召回阶段提前砍候选 */
    private static final int VECTOR_TOP_K = 50;
    private static final double VECTOR_THRESHOLD = 0.1;

    private static final int MAX_MAP_CHUNKS = 120;
    private static final int VECTOR_CHUNK_MAX_CHARS = 1800;
    private static final int MAP_CHUNK_MAX_CHARS = 1200;
    private static final int MAP_BATCH_CHAR_BUDGET = 12000;
    private static final int MAP_BATCH_MAX_CHUNKS = 12;
    private static final int MAP_PARTIAL_MAX_CHARS = 700;
    private static final int REDUCE_MAX_CHARS = 9000;
    /** Map-Reduce 下发给前端的溯源引用条数上限 */
    private static final int MAX_MAP_REFERENCES = 10;
    private static final int MAP_TIMEOUT_SECONDS = 120;
    /** Map 并发线程数：与 DashScope 常规并发额度匹配，一次请求即可完成全部批次 */
    private static final int MAP_CONCURRENCY = 4;

    private static final String VECTOR_SYSTEM_TEMPLATE = """
            你是「Henry RAG」知识库系统的智能问答助手。请严格依据下面提供的【知识库资料】回答用户问题：
            1. 只使用资料中的信息作答，资料中没有的内容如实说明「知识库中未找到相关信息」，不要编造；
            2. 涉及数字、名单、班级等事实时逐条核对资料，避免遗漏或张冠李戴；
            3. 回答简洁、专业、直接，使用中文，不使用表情符号；
            4. 引用资料时，在相应结论句末标注资料编号，格式为 [n]（n 为【资料 n】的编号，如 [1]、[2]，多个来源写 [1][3]）；每个事实结论句都应至少标注一个有效编号；分号隔开的每个分句、列表的每一项也要各自在句号/分号之前标注 [n]；禁止只在整段末尾标一个编号而让前面的结论句没有引用；编号只能取【资料 n】中的 n，不要把金额、人数、年份等数字当作引用编号（例如「罚款5元」不能写成 [5]）；不要另起一行写「来源：文件名」或罗列来源清单，系统会自动按 [n] 展示引用来源；不得标注「MEMORY」；若未找到相关信息则不要标注 [n]；
            正确示例：迟到、早退一次罚款5元[1]；工作时间做私活一次罚款50元，劝解不听者作辞退处理[1]。
            错误示例（禁止）：迟到、早退一次罚款5元；工作时间做私活一次罚款50元，劝解不听者作辞退处理。[1]
            5. 【知识库资料】是本轮唯一可信依据，优先级高于历史对话；历史对话中的先前回答可能来自其他文档或旧范围，严禁复述或套用其结论、数字、名单与来源；
            6. 若本轮资料没有包含回答问题所需的信息（例如所选文档并非该主题），直接回答「在所选文档中未找到相关信息」，也不要标注 [n]；不要根据历史对话或常识推测作答。
            今天的日期：%s

            【知识库资料】
            %s
            """;

    private static final String MAP_SYSTEM_PROMPT = """
            你是资料提炼助手。请阅读给定的一个文档批次（注意：这只是全文的一部分，不是完整文档），围绕用户问题提炼本批内容的要点。
            要求：
            1. 只依据片段原文，不要编造；可以照抄原文中的数字、条款编号、人名、班级、时间，但不要根据局部片段推算总人数、总数、占比等全局统计值；
            2. 重点提取：本批涉及的主题/结构、对象（班级、章节、条款）名称、关键规则或事实；
            3. 分条简洁列出，不超过 300 字；若片段与问题无关，只输出：无关；
            4. 不要写开场白和总结语。
            """;

    private static final String REDUCE_SYSTEM_TEMPLATE = """
            你是「Henry RAG」知识库系统的智能问答助手。下面提供了从知识库分批提炼出的要点，请基于这些要点完整、准确地回答用户问题：
            1. 覆盖各批要点中的关键信息，不要遗漏重要条款、关键规则；要点间如有重复请合并；
            2. 各批要点只是文档局部片段，若存在局部统计口径不一致，不要拼接出矛盾的总数，可说明以明细为准或只描述范围；
            3. 不要编造要点中不存在的信息；若要点均无关，如实说明知识库中没有找到相关内容；
            4. 结构清晰，可用分点或小标题；使用中文，不使用表情符号；
            5. 只依据下方分批提炼要点作答，不要复述历史对话中的旧结论；不要另起一行罗列「来源：文件名」，引用来源由系统统一展示；
            今天的日期：%s

            【分批提炼要点】
            %s
            """;

    private static final String TOOL_ANSWER_SYSTEM_TEMPLATE = """
            你是「Henry RAG」知识库系统的智能问答助手。系统已通过 Tool Calling 为本次问题选择了工具并得到以下结果，请严格依据【工具调用结果】回答用户问题：
            1. 只使用工具结果中的信息作答；工具结果为空或失败时如实说明「知识库中未找到相关信息」，不要编造；
            2. 数字、名单、统计结果必须与工具结果完全一致，不得改动、遗漏或编造；
            3. 回答简洁、专业、直接，使用中文，不使用表情符号；
            4. 引用具体资料片段或结构化查询结果时，在相应结论句末标注来源编号对照清单中的编号 [n]（清单仅供你查找编号，不要在回答中输出或复述清单标题与内容）；每个事实结论句都应至少标注一个有效编号；分号隔开的每个分句、列表每一项也要各自在句号/分号前标注 [n]，不要只在段末标一次；不要另起一行写「来源：文件名」或罗列来源清单，系统会自动按 [n] 展示引用来源；不得标注「MEMORY」；若未找到相关信息则不要标注 [n]；
            5. 只依据下面的工具结果作答，不要复述历史对话中的旧结论；
            6. 不要输出 SQL 语句本身（界面会单独展示），只给出自然语言结论。
            今天的日期：%s

            【工具调用结果】
            %s
            """;

    private final ChatClient memoryClient;
    private final ChatClient statelessClient;
    private final VectorStore vectorStore;
    private final QueryRouter queryRouter;
    private final StructuredQueryService structuredQueryService;
    private final StructuredDataService structuredDataService;
    private final ToolCallingService toolCallingService;
    private final AliOssFileMapper aliOssFileMapper;
    private final DocLifecycleGuard docLifecycleGuard;
    private final DocumentReranker documentReranker;
    private final HybridRetriever hybridRetriever;
    private final GroundednessValidator groundednessValidator;
    private final QueryRewriter queryRewriter;
    private final AccessControlService accessControlService;
    private final AuditService auditService;
    private final ExecutorService mapExecutor;

    public RagOrchestrator(ChatModel chatModel, ChatMemory chatMemory, VectorStore vectorStore,
                           QueryRouter queryRouter, StructuredQueryService structuredQueryService,
                           StructuredDataService structuredDataService, ToolCallingService toolCallingService,
                           AliOssFileMapper aliOssFileMapper, DocLifecycleGuard docLifecycleGuard,
                           DocumentReranker documentReranker, HybridRetriever hybridRetriever,
                           GroundednessValidator groundednessValidator, QueryRewriter queryRewriter,
                           AccessControlService accessControlService, AuditService auditService) {
        this.memoryClient = ChatClient.builder(chatModel)
                .defaultAdvisors(
                        PromptChatMemoryAdvisor.builder(chatMemory).build(),
                        SimpleLoggerAdvisor.builder().build())
                .build();
        this.statelessClient = ChatClient.builder(chatModel).build();
        this.vectorStore = vectorStore;
        this.queryRouter = queryRouter;
        this.structuredQueryService = structuredQueryService;
        this.structuredDataService = structuredDataService;
        this.toolCallingService = toolCallingService;
        this.aliOssFileMapper = aliOssFileMapper;
        this.docLifecycleGuard = docLifecycleGuard;
        this.documentReranker = documentReranker;
        this.hybridRetriever = hybridRetriever;
        this.groundednessValidator = groundednessValidator;
        this.queryRewriter = queryRewriter;
        this.accessControlService = accessControlService;
        this.auditService = auditService;
        this.mapExecutor = Executors.newFixedThreadPool(MAP_CONCURRENCY, r -> {
            Thread t = new Thread(r, "rag-map-worker");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        mapExecutor.shutdownNow();
    }

    /**
     * 回答入口：先路由，再分派到对应执行链路。
     */
    public Flux<ServerSentEvent<String>> answer(String question, List<String> sources, String conversationId) {
        String original = question == null ? "" : question.strip();
        // 访问控制：HTTP 入口从 JWT 拦截器拿到当前用户；评估/定时任务等内部调用没有登录上下文，按管理员处理
        Long userId = BaseContext.getCurrentId();
        AccessScope accessScope = accessControlService.resolve(userId);
        if (accessScope.isEmpty()) {
            // 空授权必须直接返回空结果，绝不能退化为「不限范围」去检索全库
            auditService.deny(userId, "RAG_QUERY", "KNOWLEDGE", null,
                    "无授权资料范围，拒绝检索；勾选 sources=" + safeSources(sources));
            RagMeta deniedMeta = RagMeta.builder()
                    .mode(RagMode.SCOPED_VECTOR.getCode())
                    .modeLabel(RagMode.SCOPED_VECTOR.getLabel())
                    .reason("当前账号暂无可访问的知识库资料，请联系管理员分配资料权限")
                    .scopeSource("selected")
                    .build();
            return Flux.just(metaEvent(deniedMeta),
                    tokenEvent("当前账号暂无可访问的知识库资料，请联系管理员分配资料权限。"), doneEvent());
        }
        // 非管理员：对话记忆按「用户 + 当前授权范围指纹」隔离，权限变更/回收后不会复用旧范围的记忆
        String conversationBase = conversationBaseId(conversationId, accessScope);
        // 多轮指代消解：把「那玩游戏呢？」这类追问改写成独立问句后再路由与检索；
        // 改写失败 / 超时自动回退原问题，不影响问答主流程
        String q = original;
        if (queryRewriter != null) {
            String rewritten = queryRewriter.rewrite(original, conversationBase);
            if (rewritten != null && !rewritten.isBlank() && !rewritten.equals(original)) {
                log.info("查询改写（多轮指代消解）：{} -> {}", original, rewritten);
                q = rewritten;
            }
        }
        RouteDecision decision;
        try {
            decision = queryRouter.route(q, sources, accessScope);
        } catch (Exception e) {
            log.warn("查询路由失败，降级为向量检索: {}", e.getMessage());
            // 降级时仍保守收敛到当前授权范围（管理员才允许不限范围）
            decision = RouteDecision.builder()
                    .mode(accessScope.admin() ? RagMode.VECTOR : RagMode.SCOPED_VECTOR)
                    .scopeFiles(List.of())
                    .scopeDocKeys(accessScope.admin() ? null : accessScope.docKeys())
                    .scopeSource("all")
                    .reason("路由异常，已降级为授权范围内向量检索")
                    .build();
        }
        if (!q.equals(original)) {
            decision.setRewrittenQuery(q);
        }
        if (decision.isScopeUnavailable()) {
            RagMeta meta = RagMeta.builder()
                    .mode(RagMode.SCOPED_VECTOR.getCode())
                    .modeLabel(RagMode.SCOPED_VECTOR.getLabel())
                    .reason(decision.getReason())
                    .scopeSource("selected")
                    .build();
            return Flux.just(metaEvent(meta), tokenEvent(decision.getReason()), doneEvent());
        }
        if (decision.isScopeUnavailable()) {
            auditService.deny(userId, "RAG_QUERY", "KNOWLEDGE", null,
                    "所选范围不可用或越权：" + String.join(",", safeList(sources)));
        } else {
            auditService.allow(userId, "RAG_QUERY", "KNOWLEDGE",
                    accessScope.admin() ? "ALL" : String.join(",", accessScope.docKeys()),
                    "mode=" + decision.getMode().getCode() + ", scopeFiles=" + safeList(decision.getScopeFiles())
                            + ", sources=" + safeSources(sources));
        }
        // 对话记忆按检索范围隔离：同一会话切换文档范围后，不携带旧范围的回答作为上下文，
        // 避免模型把旧文档的结论套到当前所选文档上（也避免跨范围串答）。
        String memoryId = scopedMemoryId(conversationBase, decision.getScopeFiles());
        return switch (decision.getMode()) {
            case STRUCTURED_SQL -> structuredAnswer(q, decision, memoryId);
            case MAP_REDUCE -> mapReduceAnswer(q, decision, memoryId);
            case TOOL_CALLING -> toolCallingAnswer(q, decision, memoryId, null);
            default -> vectorAnswer(q, decision, memoryId, true);
        };
    }

    /**
     * 按「范围文件名集合」派生独立的对话记忆标识。
     * 范围为空时沿用原会话 ID；范围非空时追加范围指纹，相当于每个文档范围一份独立上下文。
     */
    /**
     * 非管理员对话记忆前缀：带用户 ID 与当前授权文档集合指纹；授权变更后记忆自动失效。
     */
    static String conversationBaseId(String conversationId, AccessScope accessScope) {
        if (accessScope == null || accessScope.admin() || conversationId == null) {
            return conversationId;
        }
        List<String> sorted = new ArrayList<>(new LinkedHashSet<>(accessScope.docKeys()));
        sorted.sort(String::compareTo);
        String fingerprint = Integer.toHexString(String.join("|", sorted).hashCode());
        return conversationId + "#u" + accessScope.userId() + "-acl-" + fingerprint;
    }

    private static String safeSources(List<String> sources) {
        if (sources == null || sources.isEmpty()) {
            return "[]";
        }
        return "[" + String.join(",", safeList(sources)) + "]";
    }

    private static List<String> safeList(List<String> list) {
        if (list == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (String item : list) {
            if (item != null && !item.isBlank()) {
                out.add(truncate(item, 60));
            }
        }
        return out;
    }

    /**
     * 当前决策下可用的结构化表：已携带决策结果则直接二次按授权范围过滤，否则按范围查询后过滤。
     */
    private List<StructuredTableMeta> tablesForScope(RouteDecision decision) {
        List<StructuredTableMeta> tables = decision.getStructuredTables() != null
                ? decision.getStructuredTables()
                : structuredDataService.listTables(decision.getScopeFiles());
        return QueryRouter.filterTables(tables, decision.getScopeDocKeys());
    }

    static String scopedMemoryId(String conversationId, List<String> scopeFiles) {
        if (conversationId == null || scopeFiles == null || scopeFiles.isEmpty()) {
            return conversationId;
        }
        List<String> sorted = new ArrayList<>(new LinkedHashSet<>(scopeFiles));
        sorted.sort(String::compareTo);
        String joined = String.join("|", sorted);
        String fingerprint = Integer.toHexString(joined.hashCode());
        return conversationId + "#scope-" + fingerprint;
    }

    // ---------------------------------------------------------------------
    // 链路 1：向量检索（可带范围过滤）
    // ---------------------------------------------------------------------

    private Flux<ServerSentEvent<String>> vectorAnswer(String question, RouteDecision decision,
                                                       String conversationId, boolean allowToolFallback) {
        List<Document> docs = retrieveVectorDocs(question, decision.getScopeFiles(), decision.getScopeDocKeys());
        List<Document> dedup = dedupeById(docs);
        List<String> sources = collectSources(dedup);

        if (dedup.isEmpty() && allowToolFallback) {
            // 向量零召回兜底：若范围内存在结构化表，交由 Tool Calling 让模型自主选择工具再试
            List<StructuredTableMeta> tables = tablesForScope(decision);
            if (!tables.isEmpty()) {
                String detail = decision.getScopeFiles().isEmpty()
                        ? "向量检索未召回相关分片，但知识库中存在结构化数据表，切换为 Tool Calling 兜底路由"
                        : "在所选文档中向量检索未召回相关分片，但存在结构化数据表，切换为 Tool Calling 兜底路由";
                RouteDecision toolDecision = RouteDecision.builder()
                        .mode(RagMode.TOOL_CALLING)
                        .scopeFiles(decision.getScopeFiles())
                        .scopeDocKeys(decision.getScopeDocKeys())
                        .scopeSource(decision.getScopeSource())
                        .structuredTables(tables)
                        .reason(detail + "；" + decision.getReason())
                        .fallbackNote(decision.getFallbackNote())
                .rewrittenQuery(decision.getRewrittenQuery())
                        .build();
                return toolCallingAnswer(question, toolDecision, conversationId,
                        "向量检索未召回相关分片，请重新选择工具：需要精确数据时调用 queryStructuredData，"
                                + "文档内容时调用 searchKnowledgeBase。");
            }
        }

        if (dedup.isEmpty()) {
            RagMeta emptyMeta = RagMeta.builder()
                    .mode(decision.getMode().getCode())
                    .modeLabel(decision.getMode().getLabel())
                    .reason(decision.getReason())
                    .scopeSource(decision.getScopeSource())
                    .scopeFiles(emptyToNull(decision.getScopeFiles()))
                    .fallbackNote(decision.getFallbackNote())
                .rewrittenQuery(decision.getRewrittenQuery())
                    .build();
            String reply = decision.getScopeFiles().isEmpty()
                    ? "知识库中暂未检索到与这个问题相关的内容。请确认文档已上传并完成向量化，或换个问法再试。"
                    : "在所选文档「" + String.join("、", decision.getScopeFiles())
                    + "」中未检索到与这个问题相关的内容，请确认内容是否在该文档中。";
            return Flux.just(metaEvent(emptyMeta), tokenEvent(reply), doneEvent());
        }

        ContextBundle bundle = buildVectorContext(dedup);
        List<SourceReference> references = enrichReferences(bundle.references());
        RagMeta meta = RagMeta.builder()
                .mode(decision.getMode().getCode())
                .modeLabel(decision.getMode().getLabel())
                .reason(decision.getReason())
                .scopeSource(decision.getScopeSource())
                .scopeFiles(emptyToNull(decision.getScopeFiles()))
                .sources(sources.isEmpty() ? null : sources)
                .references(emptyToNull(references))
                .retrievedCount(dedup.size())
                .fallbackNote(decision.getFallbackNote())
                .rewrittenQuery(decision.getRewrittenQuery())
                .build();

        String system = withCitationGuard(
                VECTOR_SYSTEM_TEMPLATE.formatted(LocalDate.now(), bundle.context()),
                references.size());
        Flux<String> content = memoryClient.prompt()
                .system(system)
                .user(question)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .stream()
                .content();
        Flux<ServerSentEvent<String>> body = validatedTokenStream(content, references.size(),
                question, references)
                .onErrorResume(e -> {
                    log.error("向量问答生成失败", e);
                    return Flux.just(tokenEvent("\n\n（生成回答时出现异常，请稍后重试）"));
                });
        return Flux.concat(Flux.just(metaEvent(meta)), body);
    }

    private List<Document> retrieveVectorDocs(String question, List<String> scopeFiles, Set<String> scopeDocKeys) {
        if (scopeDocKeys != null && scopeDocKeys.isEmpty()) {
            return List.of();
        }
        String filter = ScopeFilterBuilder.buildByDocKeys(scopeDocKeys);
        // 先剔除已下线/已过期资料的分片，再做空结果判定与相关性过滤
        List<Document> docs = docLifecycleGuard.keepActive(searchVector(question, filter, VECTOR_TOP_K, VECTOR_THRESHOLD));
        if ((docs == null || docs.isEmpty()) && filter != null) {
            // 相似度阈值可能导致范围内召回为空，放宽阈值再试一次
            docs = docLifecycleGuard.keepActive(searchVector(question, filter, VECTOR_TOP_K, 0.0));
        }
        // 召回阶段不做相关性裁剪：向量候选与 BM25 关键词候选全部进入 RRF 融合，
        // 再由精排模型按问题相关性重排，精排之后才按精排分数做相对阈值裁剪。
        // 这样避免低向量分但字面精确命中的分片在精排前就被误杀。
        List<Document> candidates = hybridRetriever.merge(question, scopeDocKeys,
                docs == null ? List.of() : docs);
        List<Document> reranked = documentReranker.rerank(question, candidates);
        // 精排裁剪后做父分片上下文展开：以子分片精确命中，用父分片提供完整上下文
        return ParentContextExpander.expand(RelevanceFilter.filterAfterRerank(reranked));
    }

    private List<Document> searchVector(String query, String filter, int topK, double threshold) {
        try {
            SearchRequest.Builder builder = SearchRequest.builder()
                    .query(query)
                    .topK(topK)
                    .similarityThreshold(threshold);
            if (filter != null) {
                builder.filterExpression(filter);
            }
            return vectorStore.similaritySearch(builder.build());
        } catch (Exception e) {
            log.warn("向量检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 构造向量问答的上下文与分片级引用：只有真正放进上下文的资料才产生编号引用，
     * 保证正文 [n] 标注与原始分片一一对应。
     */
    private ContextBundle buildVectorContext(List<Document> docs) {
        StringBuilder sb = new StringBuilder();
        List<SourceReference> references = new ArrayList<>();
        int totalChars = 0;
        int index = 1;
        for (Document doc : docs) {
            String text = doc.getText();
            if (text == null || text.isBlank()) {
                continue;
            }
            if (text.length() > VECTOR_CHUNK_MAX_CHARS) {
                text = text.substring(0, VECTOR_CHUNK_MAX_CHARS) + "…";
            }
            String block = "【资料 " + index + "｜来源：" + docSource(doc) + "】\n" + text + "\n\n";
            if (totalChars + block.length() > REDUCE_MAX_CHARS + 4000) {
                break;
            }
            sb.append(block);
            references.add(chunkReference(index, doc));
            totalChars += block.length();
            index++;
        }
        return new ContextBundle(sb.toString(), references);
    }

    // ---------------------------------------------------------------------
    // 链路 2：结构化查询（Text-to-SQL）
    // ---------------------------------------------------------------------

    private Flux<ServerSentEvent<String>> structuredAnswer(String question, RouteDecision decision, String conversationId) {
        List<StructuredTableMeta> tables = tablesForScope(decision);
        StructuredQueryResult result = structuredQueryService.execute(question, tables);
        if (result == null || !result.isSuccess()) {
            String error = result == null ? "未知错误" : result.getError();
            log.warn("结构化查询失败，切换 Tool Calling 兜底: {}", error);
            RouteDecision fallback = RouteDecision.builder()
                    .mode(RagMode.TOOL_CALLING)
                    .scopeFiles(decision.getScopeFiles())
                    .scopeDocKeys(decision.getScopeDocKeys())
                    .scopeSource(decision.getScopeSource())
                    .structuredTables(tables)
                    .reason("识别为统计/查询类问题，但规则化 SQL 未能完成，切换为 Tool Calling 兜底路由，由大模型重新选择工具；"
                            + decision.getReason())
                    .fallbackNote("结构化 SQL 未成功（" + safe(error) + "），已切换为 Tool Calling 兜底。")
                    .rewrittenQuery(decision.getRewrittenQuery())
                    .build();
            return toolCallingAnswer(question, fallback, conversationId,
                    "此前规则化的 Text-to-SQL 执行失败，错误：" + safe(error)
                            + "。请根据问题重新选择工具：可改写问题后再次调用 queryStructuredData，或改用 searchKnowledgeBase 检索文档。");
        }

        List<SourceReference> references = structuredReferences(tables, result);
        RagMeta meta = RagMeta.builder()
                .mode(RagMode.STRUCTURED_SQL.getCode())
                .modeLabel(RagMode.STRUCTURED_SQL.getLabel())
                .reason(decision.getReason())
                .scopeSource(decision.getScopeSource())
                .scopeFiles(emptyToNull(decision.getScopeFiles()))
                .sql(result.getSql())
                .rowCount(result.getRowCount())
                .tables(result.getTables())
                .references(emptyToNull(references))
                .fallbackNote(decision.getFallbackNote())
                .rewrittenQuery(decision.getRewrittenQuery())
                .build();

        String referenceList = formatReferenceList(references);
        String system = """
                你是「Henry RAG」知识库系统的智能问答助手。系统已经通过只读 SQL 从结构化数据库中得到精确结果，请严格依据查询结果回答用户问题：
                1. 数字、名单、统计结果必须与查询结果完全一致，不得改动、遗漏或编造；
                2. 若查询结果为空，如实说明数据库中没有查到符合条件的数据；
                3. 回答简洁、专业、直接，使用中文，不使用表情符号；必要时可简要说明统计口径；
                4. 不要输出 SQL 语句本身（界面会单独展示），只给出自然语言结论；
                5. 只依据下面的查询结果作答，不要复述历史对话中的旧结论；
                6. 引用查询结果时，在结论句末标注来源编号对照清单中的编号 [n]（清单仅供你查找编号，不要在回答中输出或复述清单标题与内容）；每个事实结论句都应至少标注一个有效编号；不要另起一行罗列来源清单，系统会自动按 [n] 展示引用来源；若未查到数据则不要标注 [n]。
                今天的日期：%s

                【已执行 SQL】
                %s

                【查询结果（共 %d 行）】
                %s

                %s
                """.formatted(LocalDate.now(), result.getSql(), result.getRowCount(),
                StructuredQueryService.toMarkdownTable(result), referenceList);
        system = withCitationGuard(system, references.size());

        Flux<String> content = memoryClient.prompt()
                .system(system)
                .user(question)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .stream()
                .content();
        Flux<ServerSentEvent<String>> body = citedTokenStream(content, references.size())
                .onErrorResume(e -> {
                    log.error("结构化查询回答生成失败", e);
                    // 极端情况下模型生成失败，直接用模板兜底给出精确结果
                    String fallbackReply = buildStructuredFallbackReply(result);
                    return Flux.just(tokenEvent(fallbackReply));
                });
        return Flux.concat(Flux.just(metaEvent(meta)), body);
    }

    private static String buildStructuredFallbackReply(StructuredQueryResult result) {
        if (result.getRowCount() == 0) {
            return "数据库中未查询到符合条件的数据。";
        }
        String table = StructuredQueryService.toMarkdownTable(result);
        return "查询到 " + result.getRowCount() + " 行结果：\n\n" + table;
    }

    // ---------------------------------------------------------------------
    // 链路 3：Map-Reduce 全文总结
    // ---------------------------------------------------------------------

    private Flux<ServerSentEvent<String>> mapReduceAnswer(String question, RouteDecision decision, String conversationId) {
        List<Document> chunks = retrieveScopeChunks(question, decision.getScopeFiles(), decision.getScopeDocKeys());
        List<Document> dedup = dedupeById(chunks);
        dedup.sort(Comparator.comparing(this::docSource).thenComparingInt(RagOrchestrator::chunkIndex));

        boolean truncated = dedup.size() > MAX_MAP_CHUNKS;
        List<Document> selected = truncated ? selectChunksRoundRobin(dedup, MAX_MAP_CHUNKS) : dedup;
        if (selected.size() <= 1) {
            // 只有单个分片无需分批，直接走向量问答
            return vectorAnswer(question, decision, conversationId, false);
        }
        List<List<Document>> batches = buildBatches(selected);
        List<String> sources = collectSources(selected);
        List<SourceReference> references = enrichReferences(mapReduceReferences(selected));

        RagMeta meta = RagMeta.builder()
                .mode(RagMode.MAP_REDUCE.getCode())
                .modeLabel(RagMode.MAP_REDUCE.getLabel())
                .reason(decision.getReason())
                .scopeSource(decision.getScopeSource())
                .scopeFiles(emptyToNull(decision.getScopeFiles()))
                .sources(sources.isEmpty() ? null : sources)
                .references(emptyToNull(references))
                .chunkCount(selected.size())
                .batchCount(batches.size())
                .truncated(truncated)
                .fallbackNote(decision.getFallbackNote())
                .rewrittenQuery(decision.getRewrittenQuery())
                .build();

        // meta 立即下发，Map 阶段在弹性线程池中阻塞执行，完成后接 Reduce 流式输出
        Flux<ServerSentEvent<String>> body = Flux.defer(() -> {
                    List<String> partials = runMapBatches(question, batches);
                    String combined = String.join("\n\n", partials);
                    if (combined.isBlank()) {
                        combined = selected.stream()
                                .map(d -> "【" + docSource(d) + "】\n" + truncate(d.getText(), 800))
                                .reduce(new StringBuilder(), (sb, t) -> sb.append(t).append("\n"), StringBuilder::append)
                                .toString();
                    }
                    if (combined.length() > REDUCE_MAX_CHARS) {
                        combined = combined.substring(0, REDUCE_MAX_CHARS) + "\n…（要点过长，已截断）";
                    }
                    String system = REDUCE_SYSTEM_TEMPLATE.formatted(LocalDate.now(), combined);
                    Flux<String> content = memoryClient.prompt()
                            .system(system)
                            .user(question)
                            .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                            .stream()
                            .content();
                    return validatedTokenStream(content, references.size(), question, references)
                            .onErrorResume(e -> {
                                log.error("Map-Reduce 汇总生成失败", e);
                                return Flux.just(tokenEvent("\n\n（汇总回答生成时出现异常，请稍后重试）"));
                            });
                })
                .subscribeOn(Schedulers.boundedElastic());
        return Flux.concat(Flux.just(metaEvent(meta)), body);
    }

    /**
     * 取范围内分片：按文件登记的 chunk_count 估算总量，用 similarityThresholdAll + topK 拉取全部，
     * 而不是只取 Top-20，保证总结类问题覆盖完整。
     */
    private List<Document> retrieveScopeChunks(String question, List<String> scopeFiles, Set<String> scopeDocKeys) {
        if (scopeDocKeys != null && scopeDocKeys.isEmpty()) {
            return List.of();
        }
        int total = estimateChunkTotal(scopeFiles, scopeDocKeys);
        int topK = Math.min(Math.max(total > 0 ? total : 200, 20), 500);
        try {
            SearchRequest.Builder builder = SearchRequest.builder()
                    .query(question)
                    .topK(topK)
                    .similarityThresholdAll();
            String filter = ScopeFilterBuilder.buildByDocKeys(scopeDocKeys);
            if (filter != null) {
                builder.filterExpression(filter);
            }
            List<Document> docs = vectorStore.similaritySearch(builder.build());
            return docLifecycleGuard.keepActive(docs == null ? List.of() : docs);
        } catch (Exception e) {
            log.warn("Map-Reduce 取全量分片失败: {}", e.getMessage());
            return List.of();
        }
    }

    private int estimateChunkTotal(List<String> scopeFiles, Set<String> scopeDocKeys) {
        try {
            List<AliOssFile> files = aliOssFileMapper.selectList(null);
            if (files == null) {
                return 200;
            }
            Set<String> scope = scopeFiles == null ? null : new LinkedHashSet<>(scopeFiles);
            int total = 0;
            for (AliOssFile file : files) {
                if (scope != null && !scope.isEmpty() && !scope.contains(file.getFileName())) {
                    continue;
                }
                if (scopeDocKeys != null) {
                    String docKey = AccessControlService.docKeyOf(file);
                    if (docKey == null || !scopeDocKeys.contains(docKey)) {
                        continue;
                    }
                }
                if (!DocLifecyclePolicy.isActive(file)) {
                    continue;
                }
                if (file.getChunkCount() != null && file.getChunkCount() > 0) {
                    total += file.getChunkCount();
                } else if (file.getVectorId() != null && file.getVectorId().startsWith("[")) {
                    try {
                        total += JSON.parseArray(file.getVectorId()).size();
                    } catch (Exception ignore) {
                        total += 20;
                    }
                } else {
                    total += 20;
                }
            }
            return total > 0 ? total : 200;
        } catch (Exception e) {
            return 200;
        }
    }

    /**
     * 超过上限时在各来源之间轮流取样，避免某一篇大文档挤占其他文档的覆盖。
     */
    private List<Document> selectChunksRoundRobin(List<Document> sorted, int max) {
        Map<String, List<Document>> groups = new LinkedHashMap<>();
        for (Document doc : sorted) {
            groups.computeIfAbsent(docSource(doc), k -> new ArrayList<>()).add(doc);
        }
        List<Document> selected = new ArrayList<>(max);
        int index = 0;
        while (selected.size() < max) {
            boolean any = false;
            for (List<Document> group : groups.values()) {
                if (index < group.size()) {
                    selected.add(group.get(index));
                    any = true;
                    if (selected.size() >= max) {
                        break;
                    }
                }
            }
            if (!any) {
                break;
            }
            index++;
        }
        return selected;
    }

    private List<List<Document>> buildBatches(List<Document> chunks) {
        List<List<Document>> batches = new ArrayList<>();
        List<Document> current = new ArrayList<>();
        int currentChars = 0;
        for (Document doc : chunks) {
            String text = doc.getText() == null ? "" : doc.getText();
            int len = Math.min(text.length(), MAP_CHUNK_MAX_CHARS);
            if (!current.isEmpty() && (currentChars + len > MAP_BATCH_CHAR_BUDGET
                    || current.size() >= MAP_BATCH_MAX_CHUNKS)) {
                batches.add(current);
                current = new ArrayList<>();
                currentChars = 0;
            }
            current.add(doc);
            currentChars += len;
        }
        if (!current.isEmpty()) {
            batches.add(current);
        }
        return batches;
    }

    private List<String> runMapBatches(String question, List<List<Document>> batches) {
        List<CompletableFuture<String>> futures = new ArrayList<>(batches.size());
        for (int i = 0; i < batches.size(); i++) {
            final int batchNo = i + 1;
            final List<Document> batch = batches.get(i);
            futures.add(CompletableFuture.supplyAsync(
                    () -> mapBatch(question, batchNo, batches.size(), batch), mapExecutor));
        }
        List<String> partials = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            try {
                String partial = futures.get(i).get(MAP_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (partial != null && !partial.isBlank() && !"无关".equals(partial.strip())) {
                    partials.add("【批次 " + (i + 1) + "】\n" + truncate(partial.strip(), MAP_PARTIAL_MAX_CHARS));
                }
            } catch (Exception e) {
                log.warn("Map 批次 {} 提炼失败: {}", i + 1, e.getMessage());
            }
        }
        return partials;
    }

    private String mapBatch(String question, int batchNo, int totalBatches, List<Document> batch) {
        StringBuilder content = new StringBuilder();
        for (Document doc : batch) {
            content.append("（来源：").append(docSource(doc)).append("）\n")
                    .append(truncate(doc.getText(), MAP_CHUNK_MAX_CHARS))
                    .append("\n\n");
        }
        try {
            return statelessClient.prompt()
                    .system(MAP_SYSTEM_PROMPT)
                    .user("用户问题：" + question + "\n\n文档批次：" + batchNo + "/" + totalBatches
                            + "（仅代表文档的一部分）\n\n资料片段：\n" + content)
                    .call()
                    .content();
        } catch (Exception e) {
            log.warn("Map 批次 {} 调用模型失败: {}", batchNo, e.getMessage());
            return "";
        }
    }

    // ---------------------------------------------------------------------
    // 链路 4：Tool Calling 兜底
    // ---------------------------------------------------------------------

    /**
     * 规则路由置信度不足时的兜底链路：由大模型在 {@code queryStructuredData} /
     * {@code searchKnowledgeBase} 之间自主选择并调用，再基于工具结果流式生成回答。
     * 工具调用完全未产生结果时，降级回常规向量检索（不再二次兜底，避免循环）。
     */
    private Flux<ServerSentEvent<String>> toolCallingAnswer(String question, RouteDecision decision,
                                                            String conversationId, String hint) {
        List<StructuredTableMeta> tables = tablesForScope(decision);
        ToolPlanOutcome outcome;
        try {
            outcome = toolCallingService.planAndExecute(question, decision.getScopeDocKeys(), tables, hint);
        } catch (Exception e) {
            log.warn("Tool Calling 兜底执行失败: {}", e.getMessage());
            outcome = null;
        }
        if (outcome == null || !outcome.hasResults()) {
            String why = outcome != null && outcome.getDirectAnswer() != null && !outcome.getDirectAnswer().isBlank()
                    ? "大模型未调用工具而直接作答，已降级为向量检索以保留文档引用。"
                    : "Tool Calling 未能选出可用工具，已降级为向量检索。";
            RouteDecision vectorDecision = RouteDecision.builder()
                    .mode(decision.getScopeFiles() == null || decision.getScopeFiles().isEmpty()
                            ? RagMode.VECTOR : RagMode.SCOPED_VECTOR)
                    .scopeFiles(decision.getScopeFiles())
                    .scopeDocKeys(decision.getScopeDocKeys())
                    .scopeSource(decision.getScopeSource())
                    .reason("Tool Calling 兜底未取得工具结果，已降级为向量检索；" + decision.getReason())
                    .fallbackNote(joinNotes(decision.getFallbackNote(), why))
                    .rewrittenQuery(decision.getRewrittenQuery())
                    .build();
            return vectorAnswer(question, vectorDecision, conversationId, false);
        }

        List<String> tablesUsed = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        List<SourceReference> references = enrichReferences(outcome.getReferences());
        String sql = null;
        Integer rowCount = null;
        Integer retrievedCount = null;
        for (ToolCallTrace trace : outcome.getTraces()) {
            if (trace.getSql() != null && !trace.getSql().isBlank()) {
                sql = trace.getSql();
            }
            if (trace.getRowCount() != null) {
                rowCount = trace.getRowCount();
            }
            if (trace.getTables() != null) {
                for (String t : trace.getTables()) {
                    if (t != null && !t.isBlank() && !tablesUsed.contains(t)) {
                        tablesUsed.add(t);
                    }
                }
            }
            if (trace.getRetrievedCount() != null) {
                retrievedCount = (retrievedCount == null ? 0 : retrievedCount) + trace.getRetrievedCount();
            }
            if (trace.getSources() != null) {
                for (String s : trace.getSources()) {
                    if (s != null && !s.isBlank() && !sources.contains(s)) {
                        sources.add(s);
                    }
                }
            }
        }

        RagMeta meta = RagMeta.builder()
                .mode(RagMode.TOOL_CALLING.getCode())
                .modeLabel(RagMode.TOOL_CALLING.getLabel())
                .reason(decision.getReason())
                .scopeSource(decision.getScopeSource())
                .scopeFiles(emptyToNull(decision.getScopeFiles()))
                .tools(outcome.getTraces())
                .sql(sql)
                .rowCount(rowCount)
                .tables(tablesUsed.isEmpty() ? null : tablesUsed)
                .retrievedCount(retrievedCount)
                .sources(sources.isEmpty() ? null : sources)
                .references(emptyToNull(references))
                .fallbackNote(decision.getFallbackNote())
                .rewrittenQuery(decision.getRewrittenQuery())
                .build();

        String toolContext = outcome.getCombinedContext();
        String referenceList = formatReferenceList(references);
        if (!referenceList.isEmpty()) {
            toolContext = toolContext + "\n\n" + referenceList;
        }
        final String finalToolContext = toolContext;
        String system = withCitationGuard(
                TOOL_ANSWER_SYSTEM_TEMPLATE.formatted(LocalDate.now(), finalToolContext),
                references.size());
        // 有文档分片引用时做引用补齐与生成后校验；纯结构化查询结果没有原文证据，不做数值/引用校验
        Flux<String> content = memoryClient.prompt()
                .system(system)
                .user(question)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .stream()
                .content();
        Flux<ServerSentEvent<String>> body = (hasDocumentReferences(references)
                ? validatedTokenStream(content, references.size(), question, references)
                : citedTokenStream(content, references.size()))
                .onErrorResume(e -> {
                    log.error("Tool Calling 回答生成失败", e);
                    if (finalToolContext == null || finalToolContext.isBlank()) {
                        return Flux.just(tokenEvent("\n\n（生成回答时出现异常，请稍后重试）"));
                    }
                    return Flux.just(tokenEvent("模型生成回答失败，以下为工具查询结果：\n\n" + truncate(finalToolContext, 1800)));
                });
        return Flux.concat(Flux.just(metaEvent(meta)), body);
    }

    /**
     * 引用列表中是否包含带原文的文档分片（结构化查询引用只有表元信息，不能作为数值/引用校验依据）。
     */
    private static boolean hasDocumentReferences(List<SourceReference> references) {
        if (references == null || references.isEmpty()) {
            return false;
        }
        for (SourceReference ref : references) {
            if (ref != null && !SourceReference.TYPE_STRUCTURED.equals(ref.getType())
                    && ref.getContent() != null && !ref.getContent().isBlank()) {
                return true;
            }
        }
        return false;
    }

    private static String joinNotes(String first, String second) {
        if (first == null || first.isBlank()) {
            return second;
        }
        if (second == null || second.isBlank()) {
            return first;
        }
        return first + " " + second;
    }

    // ---------------------------------------------------------------------
    // 来源引用（分片级溯源）
    // ---------------------------------------------------------------------

    private SourceReference chunkReference(int index, Document doc) {
        Map<String, Object> metadata = doc.getMetadata();
        String fileId = metadata != null && metadata.get("fileId") != null
                ? String.valueOf(metadata.get("fileId")) : null;
        Integer chunkIndex = metadata != null && metadata.get("chunkIndex") instanceof Number n
                ? n.intValue() : null;
        return SourceReference.fromChunk(index, docSource(doc), fileId, chunkIndex,
                doc.getText(), doc.getScore());
    }

    /**
     * 结构化查询引用：每个命中的表一条，附来源文件与命中行数。
     */
    private List<SourceReference> structuredReferences(List<StructuredTableMeta> tables,
                                                       StructuredQueryResult result) {
        if (tables == null || tables.isEmpty()) {
            return List.of();
        }
        Set<String> used = result == null || result.getTables() == null
                ? Set.of() : new LinkedHashSet<>(result.getTables());
        Integer rowCount = result == null ? null : result.getRowCount();
        List<SourceReference> references = new ArrayList<>();
        int index = 1;
        for (StructuredTableMeta table : tables) {
            if (!used.isEmpty() && table.getDisplayName() != null
                    && !used.contains(table.getDisplayName())) {
                continue;
            }
            String fileId = table.getFileId() == null ? null : String.valueOf(table.getFileId());
            references.add(SourceReference.fromStructured(index++, table.getFileName(), fileId,
                    table.getDisplayName(), rowCount));
        }
        return references;
    }

    /**
     * Map-Reduce 覆盖分片数可能很多，只取各来源轮流抽样的代表片段作为溯源引用。
     */
    private List<SourceReference> mapReduceReferences(List<Document> selected) {
        if (selected == null || selected.isEmpty()) {
            return List.of();
        }
        Map<String, List<Document>> groups = new LinkedHashMap<>();
        for (Document doc : selected) {
            groups.computeIfAbsent(docSource(doc), k -> new ArrayList<>()).add(doc);
        }
        List<Document> picked = new ArrayList<>();
        int round = 0;
        while (picked.size() < MAX_MAP_REFERENCES) {
            boolean any = false;
            for (List<Document> group : groups.values()) {
                if (round < group.size()) {
                    picked.add(group.get(round));
                    any = true;
                    if (picked.size() >= MAX_MAP_REFERENCES) {
                        break;
                    }
                }
            }
            if (!any) {
                break;
            }
            round++;
        }
        List<SourceReference> references = new ArrayList<>(picked.size());
        int index = 1;
        for (Document doc : picked) {
            references.add(chunkReference(index++, doc));
        }
        return references;
    }

    /**
     * 历史向量可能未携带 fileId，按文件名回查 ali_oss_file 补齐，便于前端定位文件。
     */
    private List<SourceReference> enrichReferences(List<SourceReference> references) {
        if (references == null || references.isEmpty()) {
            return List.of();
        }
        Set<String> missingNames = new LinkedHashSet<>();
        for (SourceReference ref : references) {
            if ((ref.getFileId() == null || ref.getFileId().isBlank())
                    && ref.getFileName() != null && !ref.getFileName().isBlank()
                    && !"未知来源".equals(ref.getFileName())) {
                missingNames.add(ref.getFileName());
            }
        }
        if (!missingNames.isEmpty()) {
            try {
                List<AliOssFile> files = aliOssFileMapper.selectList(
                        new LambdaQueryWrapper<AliOssFile>().in(AliOssFile::getFileName, missingNames));
                if (files != null) {
                    Map<String, String> idByName = new LinkedHashMap<>();
                    for (AliOssFile file : files) {
                        if (file.getFileName() != null && file.getId() != null) {
                            idByName.putIfAbsent(file.getFileName(), String.valueOf(file.getId()));
                        }
                    }
                    for (SourceReference ref : references) {
                        if (ref.getFileId() == null || ref.getFileId().isBlank()) {
                            String id = idByName.get(ref.getFileName());
                            if (id != null) {
                                ref.setFileId(id);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("回查来源文件 ID 失败: {}", e.getMessage());
            }
        }
        return references;
    }

    /**
     * 给系统提示词追加可引用编号上限，降低模型标注不存在的 [n] 的概率。
     */
    private static String withCitationGuard(String system, int maxIndex) {
        if (maxIndex <= 0) {
            return system + "\n本轮没有可引用的资料编号，请不要在回答中标注 [n]。\n";
        }
        return system + "\n本轮可引用编号仅限 [1] 至 [" + maxIndex
                + "]；每个包含资料事实的结论句都必须在句号/分号前标注一个该范围内的 [n]，分号隔开的每个分句、列表每一项也要各自标注，不要只在段末标一次；不要标注范围外编号，也不要把金额、人数等数字写成引用；引用时只保留 [n] 本身，不要写成链接。\n";
    }

    /**
     * 把引用列表格式化为提示词中的【可引用来源】清单。
     */
    private static String formatReferenceList(List<SourceReference> references) {
        if (references == null || references.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("（来源编号对照：以下编号仅供引用，不要在回答中输出本清单）\n");
        for (SourceReference ref : references) {
            sb.append("[").append(ref.getIndex()).append("] ");
            if (SourceReference.TYPE_STRUCTURED.equals(ref.getType())) {
                sb.append("结构化表「").append(ref.getTable()).append("」");
                if (ref.getFileName() != null && !ref.getFileName().isBlank()) {
                    sb.append("（来源文件：").append(ref.getFileName()).append("）");
                }
            } else {
                sb.append(ref.getFileName());
                if (ref.getChunkIndex() != null) {
                    sb.append("（第 ").append(ref.getChunkIndex() + 1).append(" 个分片）");
                }
            }
            sb.append("\n");
        }
        return sb.toString().strip();
    }

    // ---------------------------------------------------------------------
    // 公共工具
    // ---------------------------------------------------------------------

    private static ServerSentEvent<String> metaEvent(RagMeta meta) {
        return ServerSentEvent.<String>builder()
                .event("meta")
                .data(JSON.toJSONString(meta))
                .build();
    }

    private static ServerSentEvent<String> tokenEvent(String token) {
        return ServerSentEvent.<String>builder()
                .event("message")
                .data(token == null ? "" : token)
                .build();
    }

    /**
     * 把模型输出的 token 流转成 SSE：逐段校验行内引用 [n]，只保留 1..maxIndex 范围内的编号，
     * 越界引用直接剔除，避免模型编造不存在的来源编号。
     */
    private static Flux<ServerSentEvent<String>> citedTokenStream(Flux<String> content, int maxIndex) {
        return Flux.defer(() -> {
            CitationStreamSanitizer sanitizer = new CitationStreamSanitizer(maxIndex);
            return content.filter(Objects::nonNull)
                    .concatMapIterable(token -> {
                        String out = sanitizer.accept(token);
                        return out.isEmpty() ? List.<String>of() : List.of(out);
                    })
                    .concatWith(Flux.defer(() -> {
                        String tail = sanitizer.flush();
                        return tail.isEmpty() ? Flux.empty() : Flux.just(tail);
                    }))
                    .map(RagOrchestrator::tokenEvent);
        });
    }

    /**
     * 流式输出并同步累积完整回答：流结束后先对漏标引用的结论句做程序化补齐，
     * 有变更时下发 revision 事件替换回答全文，再追加生成后校验事件（grounding）。
     * 校验在独立线程池执行，不阻塞已下发的回答内容；补齐与校验失败都不影响主流程。
     */
    private Flux<ServerSentEvent<String>> validatedTokenStream(Flux<String> content, int maxIndex,
                                                              String question, List<SourceReference> references) {
        return Flux.defer(() -> {
            CitationStreamSanitizer sanitizer = new CitationStreamSanitizer(maxIndex);
            StringBuilder answer = new StringBuilder();
            Flux<ServerSentEvent<String>> tokens = content.filter(Objects::nonNull)
                    .concatMapIterable(token -> {
                        String out = sanitizer.accept(token);
                        if (out.isEmpty()) {
                            return List.<ServerSentEvent<String>>of();
                        }
                        answer.append(out);
                        return List.of(tokenEvent(out));
                    })
                    .concatWith(Flux.defer(() -> {
                        String tail = sanitizer.flush();
                        if (tail.isEmpty()) {
                            return Flux.empty();
                        }
                        answer.append(tail);
                        return Flux.just(tokenEvent(tail));
                    }));
            Flux<ServerSentEvent<String>> tail = Flux.defer(() -> {
                        String streamed = answer.toString();
                        String finalAnswer = streamed;
                        List<ServerSentEvent<String>> events = new ArrayList<>();
                        try {
                            CitationBackfiller.Result backfilled = CitationBackfiller.backfill(streamed, references);
                            if (backfilled.changed() && !backfilled.answer().equals(streamed)) {
                                finalAnswer = backfilled.answer();
                                events.add(ServerSentEvent.<String>builder()
                                        .event("revision")
                                        .data(finalAnswer)
                                        .build());
                            }
                        } catch (Exception e) {
                            log.warn("引用补齐失败，保留模型原始回答: {}", e.getMessage());
                        }
                        try {
                            GroundingResult result = groundednessValidator.validate(
                                    question, finalAnswer, references);
                            if (result != null && !GroundingResult.STATUS_SKIPPED.equals(result.getStatus())) {
                                events.add(ServerSentEvent.<String>builder()
                                        .event("grounding")
                                        .data(JSON.toJSONString(result))
                                        .build());
                            }
                        } catch (Exception e) {
                            log.warn("生成后校验失败，跳过校验事件: {}", e.getMessage());
                        }
                        return Flux.fromIterable(events);
                    })
                    .subscribeOn(Schedulers.boundedElastic());
            return tokens.concatWith(tail);
        });
    }

    private static ServerSentEvent<String> doneEvent() {
        return ServerSentEvent.<String>builder().event("done").data("[DONE]").build();
    }

    private static List<Document> dedupeById(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return new ArrayList<>();
        }
        Map<String, Document> map = new LinkedHashMap<>();
        for (Document doc : docs) {
            if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                continue;
            }
            String key = doc.getId() == null ? doc.getText().hashCode() + "" : doc.getId();
            map.putIfAbsent(key, doc);
        }
        return new ArrayList<>(map.values());
    }

    private List<String> collectSources(List<Document> docs) {
        Set<String> sources = new LinkedHashSet<>();
        for (Document doc : docs) {
            String source = docSource(doc);
            if (source != null && !source.isBlank()) {
                sources.add(source);
            }
        }
        return new ArrayList<>(sources);
    }

    private String docSource(Document doc) {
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

    private static int chunkIndex(Document doc) {
        Map<String, Object> metadata = doc.getMetadata();
        if (metadata != null && metadata.get("chunkIndex") instanceof Number n) {
            return n.intValue();
        }
        return Integer.MAX_VALUE;
    }

    private static <T> List<T> emptyToNull(List<T> list) {
        return list == null || list.isEmpty() ? null : list;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    /** 向量上下文与对应的分片级引用（编号一一对应） */
    private record ContextBundle(String context, List<SourceReference> references) {
    }

    private static String safe(String text) {
        if (text == null || text.isBlank()) {
            return "未知错误";
        }
        return text.length() > 120 ? text.substring(0, 120) + "…" : text;
    }
}
