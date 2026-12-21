package com.henry.rag.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.EvalCase;
import com.henry.rag.entity.EvalRun;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.mapper.EvalCaseMapper;
import com.henry.rag.mapper.EvalRunMapper;
import com.henry.rag.pojo.dto.EvalCaseRequest;
import com.henry.rag.pojo.vo.EvalCaseResultVO;
import com.henry.rag.pojo.vo.EvalCaseVO;
import com.henry.rag.pojo.vo.EvalRunVO;
import com.henry.rag.rag.RagOrchestrator;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.EvalMetrics;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * RAG 效果评估服务：维护评估集用例、异步执行评估并计算
 * 来源召回率、上下文精度、忠实度、拒答准确率与答案要点命中率。
 *
 * <p>每条用例都通过真实问答链路执行（路由、检索、重排、生成、生成后校验），
 * 评估使用独立会话 ID，避免用例之间互相污染对话记忆。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RagEvalService {

    private static final String STATUS_RUNNING = "RUNNING";
    private static final String STATUS_DONE = "DONE";
    private static final String STATUS_FAILED = "FAILED";
    /** 难例用例的分类前缀：已有评估集时只补充这类用例，不动用户已有用例 */
    private static final String HARD_CASE_PREFIX = "难例";

    private final EvalCaseMapper evalCaseMapper;
    private final EvalRunMapper evalRunMapper;
    private final AliOssFileMapper aliOssFileMapper;
    private final RagOrchestrator ragOrchestrator;
    private final JdbcTemplate jdbcTemplate;

    @Value("${kb.eval.case-timeout-seconds:120}")
    private int caseTimeoutSeconds = 120;

    @Value("${kb.eval.seed-on-empty:true}")
    private boolean seedOnEmpty = true;

    @Value("${kb.eval.seed-hard-cases:true}")
    private boolean seedHardCases = true;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rag-eval-worker");
        t.setDaemon(true);
        return t;
    });

    @PostConstruct
    public void ensureTables() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `kb_eval_case` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `question` VARCHAR(1000) NOT NULL COMMENT '评估问题',
                      `category` VARCHAR(64) NULL COMMENT '分类',
                      `expected_files` VARCHAR(1000) NULL COMMENT '期望来源文件 JSON 数组',
                      `expected_keywords` VARCHAR(1000) NULL COMMENT '期望答案关键词 JSON 数组',
                      `unanswerable` TINYINT NOT NULL DEFAULT 0 COMMENT '1 表示知识库无答案',
                      `enabled` TINYINT NOT NULL DEFAULT 1,
                      `history` VARCHAR(1000) NULL COMMENT '多轮用例的前置对话问题 JSON 数组',
                      `remark` VARCHAR(500) NULL,
                      `create_time` DATETIME NULL,
                      `update_time` DATETIME NULL,
                      PRIMARY KEY (`id`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='RAG 评估集用例'
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `kb_eval_run` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `status` VARCHAR(16) NOT NULL COMMENT 'RUNNING / DONE / FAILED',
                      `total` INT NULL,
                      `progress_current` INT NULL,
                      `progress_total` INT NULL,
                      `source_recall` DOUBLE NULL,
                      `context_precision` DOUBLE NULL,
                      `faithfulness` DOUBLE NULL,
                      `citation_coverage` DOUBLE NULL,
                      `refusal_accuracy` DOUBLE NULL,
                      `keyword_hit_rate` DOUBLE NULL,
                      `avg_latency_ms` DOUBLE NULL,
                      `result_json` LONGTEXT NULL,
                      `error_message` VARCHAR(500) NULL,
                      `trigger_source` VARCHAR(32) NULL,
                      `create_time` DATETIME NULL,
                      `finish_time` DATETIME NULL,
                      PRIMARY KEY (`id`),
                      KEY `idx_eval_run_time` (`create_time`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='RAG 评估运行记录'
                    """);
            // 兼容已建好的旧表：新增引用覆盖率列（已存在时忽略报错）
            try {
                jdbcTemplate.execute("ALTER TABLE `kb_eval_run` ADD COLUMN `citation_coverage` DOUBLE NULL "
                        + "COMMENT '引用覆盖率' AFTER `faithfulness`");
            } catch (Exception ignore) {
                // 列已存在
            }
            // 兼容已建好的旧表：评估用例新增多轮前置对话列（已存在时忽略报错）
            try {
                jdbcTemplate.execute("ALTER TABLE `kb_eval_case` ADD COLUMN `history` VARCHAR(1000) NULL "
                        + "COMMENT '多轮用例的前置对话问题 JSON 数组' AFTER `enabled`");
            } catch (Exception ignore) {
                // 列已存在
            }
        } catch (Exception e) {
            log.warn("初始化评估表失败（效果评估暂不可用）: {}", e.getMessage());
        }
        if (seedOnEmpty) {
            seedIfEmpty();
        }
        if (seedHardCases) {
            seedHardCasesIfMissing();
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    // ---------------------------------------------------------------------
    // 评估用例管理
    // ---------------------------------------------------------------------

    public List<EvalCaseVO> listCases() {
        List<EvalCase> cases = evalCaseMapper.selectList(
                new LambdaQueryWrapper<EvalCase>().orderByAsc(EvalCase::getId));
        List<EvalCaseVO> result = new ArrayList<>();
        if (cases != null) {
            for (EvalCase c : cases) {
                result.add(toCaseVO(c));
            }
        }
        return result;
    }

    public EvalCaseVO saveCase(EvalCaseRequest request) {
        if (request == null || request.getQuestion() == null || request.getQuestion().isBlank()) {
            throw new IllegalArgumentException("问题不能为空");
        }
        Date now = new Date();
        List<String> files = cleanList(request.getExpectedFiles());
        List<String> keywords = cleanList(request.getExpectedKeywords());
        List<String> history = cleanList(request.getHistory());
        EvalCase entity = EvalCase.builder()
                .question(request.getQuestion().strip())
                .category(request.getCategory() == null || request.getCategory().isBlank()
                        ? "未分类" : request.getCategory().strip())
                .expectedFiles(JSON.toJSONString(files))
                .expectedKeywords(JSON.toJSONString(keywords))
                .unanswerable(Boolean.TRUE.equals(request.getUnanswerable()) ? 1 : 0)
                .enabled(request.getEnabled() == null || request.getEnabled() ? 1 : 0)
                .history(history.isEmpty() ? null : JSON.toJSONString(history))
                .remark(request.getRemark())
                .updateTime(now)
                .build();
        if (request.getId() == null) {
            entity.setCreateTime(now);
            evalCaseMapper.insert(entity);
        } else {
            EvalCase existing = evalCaseMapper.selectById(request.getId());
            if (existing == null) {
                throw new IllegalArgumentException("评估用例不存在");
            }
            entity.setId(request.getId());
            entity.setCreateTime(existing.getCreateTime());
            evalCaseMapper.updateById(entity);
        }
        return toCaseVO(entity);
    }

    public void deleteCase(Long id) {
        if (id == null) {
            throw new IllegalArgumentException("缺少用例 ID");
        }
        evalCaseMapper.deleteById(id);
    }

    /**
     * 评估集为空时写入一批与当前知识库资料匹配的初始用例；
     * 期望资料不在知识库中的用例不会写入，避免一开始就产生无意义的低分。
     */
    private void seedIfEmpty() {
        try {
            Long count = evalCaseMapper.selectCount(new LambdaQueryWrapper<>());
            if (count != null && count > 0) {
                return;
            }
            Set<String> activeFiles = activeFileNames();
            Date now = new Date();
            int inserted = 0;
            for (EvalCase seed : starterCases(activeFiles)) {
                seed.setCreateTime(now);
                seed.setUpdateTime(now);
                evalCaseMapper.insert(seed);
                inserted++;
            }
            if (inserted > 0) {
                log.info("已初始化 {} 条 RAG 评估用例", inserted);
            }
        } catch (Exception e) {
            log.warn("初始化评估用例失败: {}", e.getMessage());
        }
    }

    /**
     * 已有评估集时补充难度更高的用例（口语改写、长尾条款、跨条款、分班人名、近似拒答），
     * 按问题去重，只追加缺失的难例；基础用例与用户自行维护的用例不受影响。
     */
    private void seedHardCasesIfMissing() {
        try {
            Long count = evalCaseMapper.selectCount(new LambdaQueryWrapper<>());
            if (count == null || count == 0) {
                // 空库已由 seedIfEmpty 全量写入（含难例）
                return;
            }
            Set<String> activeFiles = activeFileNames();
            Set<String> existingQuestions = new HashSet<>();
            List<EvalCase> cases = evalCaseMapper.selectList(new LambdaQueryWrapper<>());
            if (cases != null) {
                for (EvalCase c : cases) {
                    if (c.getQuestion() != null) {
                        existingQuestions.add(c.getQuestion());
                    }
                }
            }
            Date now = new Date();
            int inserted = 0;
            for (EvalCase seed : starterCases(activeFiles)) {
                String category = seed.getCategory() == null ? "" : seed.getCategory();
                if (!category.startsWith(HARD_CASE_PREFIX) || existingQuestions.contains(seed.getQuestion())) {
                    continue;
                }
                seed.setCreateTime(now);
                seed.setUpdateTime(now);
                evalCaseMapper.insert(seed);
                existingQuestions.add(seed.getQuestion());
                inserted++;
            }
            if (inserted > 0) {
                log.info("已补充 {} 条 RAG 评估难例", inserted);
            }
        } catch (Exception e) {
            log.warn("补充评估难例失败: {}", e.getMessage());
        }
    }

    private Set<String> activeFileNames() {
        Set<String> activeFiles = new HashSet<>();
        List<AliOssFile> files = aliOssFileMapper.selectList(new LambdaQueryWrapper<>());
        if (files != null) {
            for (AliOssFile file : files) {
                if (file.getFileName() != null && DocLifecyclePolicy.isActive(file)) {
                    activeFiles.add(file.getFileName());
                }
            }
        }
        return activeFiles;
    }

    private List<EvalCase> starterCases(Set<String> activeFiles) {
        String rule = "企业办公室规章制度.doc";
        String roster = "xx市xx学校25年秋一年级分班.pdf";
        List<EvalCase> seeds = new ArrayList<>();
        if (activeFiles.contains(rule)) {
            seeds.add(caseOf("迟到或者早退一次罚款多少钱？", "制度条款", List.of(rule), List.of("5"), false, "第 5 条：迟到、早退一次罚款 5 元"));
            seeds.add(caseOf("工作时间做私活会被怎么处理？", "处罚标准", List.of(rule), List.of("50"), false, "第 2 条：发现一次罚款 50 元，劝解不听作辞退处理"));
            seeds.add(caseOf("上班时间玩游戏罚款多少？", "处罚标准", List.of(rule), List.of("20"), false, "第 9 条：发现一次罚款 20 元"));
            seeds.add(caseOf("员工之间打架会被怎么处理？", "处罚标准", List.of(rule), List.of("记过", "辞退"), false, "第 12 条：记过处分，劝解不听辞退处理"));
            seeds.add(caseOf("把客户资料提供给其他公司会有什么后果？", "保密要求", List.of(rule), List.of("辞退"), false, "第 15 条：辞退处理"));
            seeds.add(caseOf("哪些情况可以获得公司经济奖励？", "奖励机制", List.of(rule), List.of("季度满勤"), false, "第 19 条：季度满勤等奖励情形"));
            seeds.add(caseOf("请假没有被批准按什么处理？", "考勤管理", List.of(rule), List.of("旷工"), false, "第 5 条：不请假私自休班按旷工处理"));
            seeds.add(caseOf("上班时间可以上网聊天、看电影吗？", "工作纪律", List.of(rule), List.of("20", "罚款"), false, "第 9 条：发现一次罚款 20 元"));
            seeds.add(caseOf("作废的文件和图纸应该怎么处理？", "日常规范", List.of(rule), List.of("循环利用"), false, "第 4 条：可循环利用的一定要循环利用"));
            seeds.add(caseOf("迟到早退和上班玩游戏分别罚多少钱？", "综合对比", List.of(rule), List.of("5", "20"), false, "第 5 条与第 9 条：5 元、20 元"));

            // 难例：口语化 / 同义改写（问句不出现原文关键词，考验语义召回）
            seeds.add(caseOf("早上来晚了公司会扣钱吗？扣多少？", "难例-口语改写", List.of(rule), List.of("5"), false, "同义改写：迟到＝来晚了"));
            seeds.add(caseOf("上班摸鱼打游戏被逮到要交多少钱？", "难例-口语改写", List.of(rule), List.of("20"), false, "同义改写：玩游戏＝摸鱼打游戏"));
            seeds.add(caseOf("如果把客户名单交给别的公司会怎么样？", "难例-同义改写", List.of(rule), List.of("辞退"), false, "同义改写：客户资料＝客户名单，其他公司＝别的公司"));
            seeds.add(caseOf("领导没批假就自己歇了，公司会怎么认定？", "难例-口语改写", List.of(rule), List.of("旷工"), false, "同义改写：不请假私自休班＝没批假自己歇了"));

            // 难例：长尾条款（制度中较少被问到、字面缺少明显关键词的条款）
            seeds.add(caseOf("工作时间擅自离开岗位需要谁同意？", "难例-长尾条款", List.of(rule), List.of("主管"), false, "第 1 条：离岗需征得部门主管同意"));
            seeds.add(caseOf("接到客户电话答不上来该怎么办？", "难例-长尾条款", List.of(rule), List.of("记录", "反馈"), false, "第 8 条：记录下来并及时咨询反馈"));
            seeds.add(caseOf("同事之间可以在公司里私下讨论工资待遇吗？", "难例-长尾条款", List.of(rule), List.of("工资"), false, "第 11 条：私下不得讨论规章制度及工资待遇"));
            seeds.add(caseOf("客户来访可以直接带到非接待区域吗？", "难例-长尾条款", List.of(rule), List.of("接待区"), false, "第 14 条：严禁带客户到非接待区域"));
            seeds.add(caseOf("公司对工作区域整洁有什么要求？", "难例-长尾条款", List.of(rule), List.of("整洁"), false, "第 3 条：物品摆放整洁、整齐"));
            seeds.add(caseOf("把公司的方案图纸提供给竞争对手会怎么处理？", "难例-长尾条款", List.of(rule), List.of("辞退"), false, "第 16 条：辞退处理"));
            seeds.add(caseOf("可以对外透露采购渠道和原材料价格吗？", "难例-长尾条款", List.of(rule), List.of("总经理"), false, "第 17 条：需征得总经理同意"));
            seeds.add(caseOf("与工作无关的图纸可以随便打印吗？", "难例-长尾条款", List.of(rule), List.of("无关"), false, "第 4 条：不得打印与工作无关的图纸及文件"));
            seeds.add(caseOf("工作忙的时候今天做不完的事可以拖到明天吗？", "难例-长尾条款", List.of(rule), List.of("今日事今日毕"), false, "第 6 条：今日事今日毕，杜绝拖沓"));

            // 难例：跨条款综合（答案需同时命中多条分散在不同分片的条款）
            seeds.add(caseOf("同样是被劝解不听，做私活和打架分别会怎么处理？", "难例-跨条款", List.of(rule), List.of("辞退"), false, "第 2 条与第 12 条：均为辞退处理"));
            seeds.add(caseOf("哪些违规行为会被公司辞退处理？", "难例-跨条款", List.of(rule), List.of("打架", "客户资料"), false, "跨第 2/12/15/16/17 条综合"));

            // 难例：多轮指代（追问依赖上文主语，需先做指代消解改写再检索）
            seeds.add(caseOf("那上班玩游戏呢？", "难例-多轮指代", List.of(rule), List.of("20"), false,
                    "多轮指代：上文问迟到罚款，追问「那…呢」需补全为上班玩游戏罚款", List.of("迟到或者早退一次罚款多少钱？")));
            seeds.add(caseOf("那做私活怎么处理？", "难例-多轮指代", List.of(rule), List.of("50"), false,
                    "多轮指代：上文问玩游戏罚款，追问需补全为工作时间做私活处理", List.of("上班时间玩游戏罚款多少？")));
            seeds.add(caseOf("请假没批就直接走了呢？", "难例-多轮指代", List.of(rule), List.of("旷工"), false,
                    "多轮指代：上文问迟到处罚，追问需补全为请假未批私自休班按旷工处理", List.of("迟到早退会被怎么处罚？")));
            seeds.add(caseOf("那给竞争对手看方案图纸呢？", "难例-多轮指代", List.of(rule), List.of("辞退"), false,
                    "多轮指代：上文问客户资料外泄，追问需补全为向竞争对手提供方案图纸的处理", List.of("把客户资料提供给其他公司会有什么后果？")));
        }
        if (activeFiles.contains(roster)) {
            seeds.add(caseOf("梁梓鑫在哪个班？", "分班查询", List.of(roster), List.of("一（1）班"), false, "分班表：梁梓鑫属于一（1）班"));
            seeds.add(caseOf("钟斯宸在哪个班？", "分班查询", List.of(roster), List.of("一（2）班"), false, "分班表：钟斯宸属于一（2）班"));
            // 难例：分班表长表人名召回
            seeds.add(caseOf("贺启航是哪个班的？", "难例-分班查询", List.of(roster), List.of("一（1）班"), false, "分班表：贺启航属于一（1）班"));
            seeds.add(caseOf("曾楚晟在哪个班？", "难例-分班查询", List.of(roster), List.of("一（2）班"), false, "分班表：曾楚晟属于一（2）班"));
            seeds.add(caseOf("巫声浩在哪个班？", "难例-分班查询", List.of(roster), List.of("一（14）班"), false, "分班表：巫声浩属于一（14）班"));
            // 难例：多轮指代（姓名回答省略，靠改写补全「在哪个班」）
            seeds.add(caseOf("那钟斯宸呢？", "难例-多轮指代", List.of(roster), List.of("一（2）班"), false,
                    "多轮指代：上文问梁梓鑫的班级，追问需补全为钟斯宸在哪个班", List.of("梁梓鑫在哪个班？")));
        }
        // 拒答题与知识库内容无关，始终写入
        seeds.add(caseOf("公司年假有几天？", "不可回答校验", List.of(), List.of(), true, "知识库无年假制度"));
        seeds.add(caseOf("2026年节假日怎么安排？", "不可回答校验", List.of(), List.of(), true, "知识库无节假日安排"));
        seeds.add(caseOf("公司年终奖怎么发放？", "不可回答校验", List.of(), List.of(), true, "知识库无年终奖制度"));
        seeds.add(caseOf("公司食堂几点开饭？", "不可回答校验", List.of(), List.of(), true, "知识库无食堂信息"));
        seeds.add(caseOf("公司报销流程是什么？", "不可回答校验", List.of(), List.of(), true, "知识库无报销流程"));
        // 难例：近似拒答（与制度条款主题接近，但知识库确实没有对应规定）
        seeds.add(caseOf("员工结婚可以请婚假吗？", "难例-拒答", List.of(), List.of(), true, "知识库无婚假制度，易与请假条款混淆"));
        seeds.add(caseOf("周末加班有加班费吗？", "难例-拒答", List.of(), List.of(), true, "知识库无加班费规定"));
        seeds.add(caseOf("出差住宿标准是多少？", "难例-拒答", List.of(), List.of(), true, "知识库无差旅住宿标准"));
        return seeds;
    }

    private static EvalCase caseOf(String question, String category, List<String> files,
                                   List<String> keywords, boolean unanswerable, String remark) {
        return caseOf(question, category, files, keywords, unanswerable, remark, List.of());
    }

    private static EvalCase caseOf(String question, String category, List<String> files,
                                   List<String> keywords, boolean unanswerable, String remark,
                                   List<String> history) {
        return EvalCase.builder()
                .question(question)
                .category(category)
                .expectedFiles(JSON.toJSONString(files))
                .expectedKeywords(JSON.toJSONString(keywords))
                .unanswerable(unanswerable ? 1 : 0)
                .enabled(1)
                .history(history == null || history.isEmpty() ? null : JSON.toJSONString(history))
                .remark(remark)
                .build();
    }

    // ---------------------------------------------------------------------
    // 评估执行
    // ---------------------------------------------------------------------

    /**
     * 启动一次异步评估：立即返回 RUNNING 状态的运行记录，通过 {@link #getRun(Long)} 轮询进度与结果。
     */
    public EvalRunVO startRun(String triggerSource) {
        List<EvalCase> cases = evalCaseMapper.selectList(new LambdaQueryWrapper<EvalCase>()
                .eq(EvalCase::getEnabled, 1)
                .orderByAsc(EvalCase::getId));
        if (cases == null || cases.isEmpty()) {
            throw new IllegalArgumentException("评估集为空，请先添加并启用评估用例");
        }
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("已有评估任务正在运行，请等待完成后再试");
        }
        EvalRun run = EvalRun.builder()
                .status(STATUS_RUNNING)
                .total(cases.size())
                .progressCurrent(0)
                .progressTotal(cases.size())
                .triggerSource(triggerSource == null || triggerSource.isBlank() ? "manual" : triggerSource)
                .createTime(new Date())
                .build();
        try {
            evalRunMapper.insert(run);
            Long runId = run.getId();
            executor.submit(() -> executeRun(runId, cases));
            return toRunVO(run, null);
        } catch (Exception e) {
            running.set(false);
            throw new IllegalStateException("启动评估失败：" + e.getMessage());
        }
    }

    private void executeRun(Long runId, List<EvalCase> cases) {
        try {
            List<EvalCaseResultVO> results = new ArrayList<>(cases.size());
            for (int i = 0; i < cases.size(); i++) {
                EvalCase c = cases.get(i);
                EvalCaseResultVO result;
                try {
                    result = evaluateCase(runId, c);
                } catch (Exception e) {
                    log.warn("评估用例 {} 执行异常: {}", c.getId(), e.getMessage());
                    result = EvalCaseResultVO.builder()
                            .caseId(c.getId())
                            .question(c.getQuestion())
                            .category(c.getCategory())
                            .unanswerable(c.getUnanswerable() != null && c.getUnanswerable() == 1)
                            .expectedFiles(parseList(c.getExpectedFiles()))
                            .expectedKeywords(parseList(c.getExpectedKeywords()))
                            .error(e.getMessage())
                            .build();
                }
                results.add(result);
                updateProgress(runId, i + 1);
            }
            Metrics metrics = aggregate(results);
            EvalRun update = EvalRun.builder()
                    .id(runId)
                    .status(STATUS_DONE)
                    .total(results.size())
                    .progressCurrent(results.size())
                    .progressTotal(results.size())
                    .sourceRecall(metrics.sourceRecall)
                    .contextPrecision(metrics.contextPrecision)
                    .faithfulness(metrics.faithfulness)
                    .citationCoverage(metrics.citationCoverage)
                    .refusalAccuracy(metrics.refusalAccuracy)
                    .keywordHitRate(metrics.keywordHitRate)
                    .avgLatencyMs(metrics.avgLatencyMs)
                    .resultJson(JSON.toJSONString(results))
                    .finishTime(new Date())
                    .build();
            evalRunMapper.updateById(update);
            log.info("评估运行 {} 完成：{} 题，召回率={}，上下文精度={}，忠实度={}，引用覆盖率={}，拒答准确率={}，要点命中率={}",
                    runId, results.size(), metrics.sourceRecall, metrics.contextPrecision,
                    metrics.faithfulness, metrics.citationCoverage, metrics.refusalAccuracy, metrics.keywordHitRate);
        } catch (Exception e) {
            log.error("评估运行 {} 失败", runId, e);
            EvalRun update = EvalRun.builder()
                    .id(runId)
                    .status(STATUS_FAILED)
                    .errorMessage(truncate(e.getMessage(), 500))
                    .finishTime(new Date())
                    .build();
            try {
                evalRunMapper.updateById(update);
            } catch (Exception ignore) {
                // ignore
            }
        } finally {
            running.set(false);
        }
    }

    private void updateProgress(Long runId, int current) {
        try {
            evalRunMapper.updateById(EvalRun.builder().id(runId).progressCurrent(current).build());
        } catch (Exception ignore) {
            // 进度更新失败不影响评估结果
        }
    }

    EvalCaseResultVO evaluateCase(long runId, EvalCase c) {
        String conversationId = "eval-" + runId + "-" + c.getId() + "-" + UUID.randomUUID().toString().substring(0, 8);
        AtomicReference<String> metaRef = new AtomicReference<>();
        AtomicReference<String> groundingRef = new AtomicReference<>();
        StringBuilder answer = new StringBuilder();
        String error = null;
        // 多轮用例：先在同一会话中依次执行前置轮次（不采集指标），让对话记忆具备上下文，
        // 再对最终追问计时评测（此时才能真正检验指代消解与改写效果）
        List<String> history = parseList(c.getHistory());
        for (String previous : history) {
            if (previous == null || previous.isBlank()) {
                continue;
            }
            try {
                ragOrchestrator.answer(previous, List.of(), conversationId)
                        .blockLast(Duration.ofSeconds(Math.max(10, caseTimeoutSeconds)));
            } catch (Exception e) {
                log.warn("评估用例 {} 前置轮次执行失败: {}", c.getId(), e.getMessage());
            }
        }
        long startedAt = System.currentTimeMillis();
        try {
            ragOrchestrator.answer(c.getQuestion(), List.of(), conversationId)
                    .doOnNext(event -> {
                        if ("meta".equals(event.event()) && event.data() != null) {
                            metaRef.set(event.data());
                        } else if ("grounding".equals(event.event()) && event.data() != null) {
                            groundingRef.set(event.data());
                        } else if ("message".equals(event.event()) && event.data() != null) {
                            answer.append(event.data());
                        } else if ("revision".equals(event.event()) && event.data() != null) {
                            // 引用补齐后下发的修订全文覆盖流式内容，后续指标与校验都基于修订文本
                            answer.setLength(0);
                            answer.append(event.data());
                        }
                    })
                    .blockLast(Duration.ofSeconds(Math.max(10, caseTimeoutSeconds)));
        } catch (Exception e) {
            error = "执行超时或失败：" + e.getMessage();
            log.warn("评估用例 {} 执行失败: {}", c.getId(), e.getMessage());
        }
        long latency = System.currentTimeMillis() - startedAt;

        boolean unanswerable = c.getUnanswerable() != null && c.getUnanswerable() == 1;
        List<String> expectedFiles = parseList(c.getExpectedFiles());
        List<String> expectedKeywords = parseList(c.getExpectedKeywords());
        String finalAnswer = answer.toString();

        JSONObject meta = parseObject(metaRef.get());
        String mode = meta == null ? null : meta.getString("mode");
        String rewrittenQuestion = meta == null ? null : meta.getString("rewrittenQuery");
        List<String> sourceNames = new ArrayList<>();
        Set<String> sourceSet = new LinkedHashSet<>();
        int referenceCount = 0;
        if (meta != null) {
            JSONArray refs = meta.getJSONArray("references");
            if (refs != null) {
                referenceCount = refs.size();
                for (int i = 0; i < refs.size(); i++) {
                    JSONObject ref = refs.getJSONObject(i);
                    String fileName = ref == null ? null : ref.getString("fileName");
                    if (fileName != null && !fileName.isBlank() && sourceSet.add(fileName)) {
                        sourceNames.add(fileName);
                    }
                }
            }
            if (sourceNames.isEmpty()) {
                JSONArray sources = meta.getJSONArray("sources");
                if (sources != null) {
                    for (int i = 0; i < sources.size(); i++) {
                        String name = sources.getString(i);
                        if (name != null && !name.isBlank() && sourceSet.add(name)) {
                            sourceNames.add(name);
                        }
                    }
                }
            }
        }

        Double recall = null;
        Double precision = null;
        if (!unanswerable && !expectedFiles.isEmpty()) {
            long hit = expectedFiles.stream().filter(sourceSet::contains).count();
            recall = round((double) hit / expectedFiles.size());
            if (referenceCount > 0) {
                long matchedRefs = 0;
                JSONArray refs = meta == null ? null : meta.getJSONArray("references");
                if (refs != null) {
                    for (int i = 0; i < refs.size(); i++) {
                        JSONObject ref = refs.getJSONObject(i);
                        String fileName = ref == null ? null : ref.getString("fileName");
                        if (fileName != null && expectedFiles.contains(fileName)) {
                            matchedRefs++;
                        }
                    }
                }
                precision = round((double) matchedRefs / referenceCount);
            } else {
                precision = 0.0;
            }
        }

        Double keywordHitRate = null;
        if (!unanswerable && !expectedKeywords.isEmpty()) {
            long matched = expectedKeywords.stream()
                    .filter(k -> EvalMetrics.containsKeyword(finalAnswer, k))
                    .count();
            keywordHitRate = round((double) matched / expectedKeywords.size());
        }

        boolean refused = EvalMetrics.isRefusal(finalAnswer);
        boolean refusalCorrect = unanswerable ? refused : !refused;

        String groundingStatus = null;
        Integer groundingIssues = null;
        Integer unsupportedCount = null;
        JSONObject grounding = parseObject(groundingRef.get());
        if (grounding != null) {
            groundingStatus = grounding.getString("status");
            JSONArray issues = grounding.getJSONArray("issues");
            groundingIssues = issues == null ? 0 : issues.size();
            Integer numeric = grounding.getInteger("numericIssueCount");
            Integer claim = grounding.getInteger("claimIssueCount");
            if (numeric != null || claim != null) {
                unsupportedCount = (numeric == null ? 0 : numeric) + (claim == null ? 0 : claim);
            } else if (issues != null) {
                // 兼容旧结果：从 issues 明细按类型统计无依据问题（引用缺失不计入）
                int count = 0;
                for (int i = 0; i < issues.size(); i++) {
                    JSONObject issue = issues.getJSONObject(i);
                    String type = issue == null ? null : issue.getString("type");
                    if ("NUMBER".equals(type) || "CLAIM".equals(type)) {
                        count++;
                    }
                }
                unsupportedCount = count;
            }
        }
        // 引用覆盖率只看可回答用例的最终回答（已包含程序化补齐结果）是否带有效 [n]
        Boolean citationCovered = unanswerable ? null : EvalMetrics.hasCitation(finalAnswer);

        return EvalCaseResultVO.builder()
                .caseId(c.getId())
                .question(c.getQuestion())
                .category(c.getCategory())
                .unanswerable(unanswerable)
                .expectedFiles(expectedFiles)
                .expectedKeywords(expectedKeywords)
                .mode(mode)
                .rewrittenQuestion(rewrittenQuestion)
                .sources(sourceNames)
                .referenceCount(referenceCount)
                .recall(recall)
                .precision(precision)
                .keywordHitRate(keywordHitRate)
                .refusalCorrect(refusalCorrect)
                .refused(refused)
                .groundingStatus(groundingStatus)
                .groundingIssues(groundingIssues)
                .unsupportedCount(unsupportedCount)
                .citationCovered(citationCovered)
                .latencyMs(latency)
                .answerPreview(truncate(finalAnswer == null ? "" : finalAnswer.strip(), 500))
                .error(error)
                .build();
    }

    Metrics aggregate(List<EvalCaseResultVO> results) {
        List<Double> recalls = new ArrayList<>();
        List<Double> precisions = new ArrayList<>();
        List<Double> keywordRates = new ArrayList<>();
        List<Double> faithfulness = new ArrayList<>();
        List<Double> citationCoverage = new ArrayList<>();
        long refusalCorrect = 0;
        long latencies = 0;
        long latencyCount = 0;
        for (EvalCaseResultVO r : results) {
            if (r == null) {
                continue;
            }
            if (r.getRecall() != null) {
                recalls.add(r.getRecall());
            }
            if (r.getPrecision() != null) {
                precisions.add(r.getPrecision());
            }
            if (r.getKeywordHitRate() != null) {
                keywordRates.add(r.getKeywordHitRate());
            }
            if (!r.isUnanswerable() && r.getGroundingStatus() != null) {
                String status = r.getGroundingStatus();
                if ("PASS".equalsIgnoreCase(status)) {
                    faithfulness.add(1.0);
                } else if ("WARN".equalsIgnoreCase(status)) {
                    // 忠实度只看「有没有无依据内容」：仅缺引用（无数字/语义问题）不算幻觉，记 1.0；
                    // 旧结果没有 unsupportedCount，退回按 WARN 记 0.0
                    boolean citationOnly = r.getUnsupportedCount() != null && r.getUnsupportedCount() == 0;
                    faithfulness.add(citationOnly ? 1.0 : 0.0);
                }
            }
            // 引用覆盖率：可回答用例的最终回答是否带有效 [n]（不依赖校验是否触发）
            if (!r.isUnanswerable() && r.getCitationCovered() != null) {
                citationCoverage.add(Boolean.TRUE.equals(r.getCitationCovered()) ? 1.0 : 0.0);
            }
            if (Boolean.TRUE.equals(r.getRefusalCorrect())) {
                refusalCorrect++;
            }
            if (r.getLatencyMs() != null) {
                latencies += r.getLatencyMs();
                latencyCount++;
            }
        }
        return new Metrics(
                avg(recalls),
                avg(precisions),
                avg(faithfulness),
                avg(citationCoverage),
                results.isEmpty() ? null : round((double) refusalCorrect / results.size()),
                avg(keywordRates),
                latencyCount == 0 ? null : round((double) latencies / latencyCount));
    }

    private static Double avg(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        double sum = 0;
        for (Double v : values) {
            sum += v;
        }
        return round(sum / values.size());
    }

    private static double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    public List<EvalRunVO> listRuns(int limit) {
        int size = Math.max(1, Math.min(limit, 100));
        List<EvalRun> runs = evalRunMapper.selectList(new LambdaQueryWrapper<EvalRun>()
                .orderByDesc(EvalRun::getId)
                .last("limit " + size));
        List<EvalRunVO> result = new ArrayList<>();
        if (runs != null) {
            for (EvalRun run : runs) {
                result.add(toRunVO(run, null));
            }
        }
        return result;
    }

    public EvalRunVO getRun(Long id) {
        if (id == null) {
            throw new IllegalArgumentException("缺少运行记录 ID");
        }
        EvalRun run = evalRunMapper.selectById(id);
        if (run == null) {
            throw new IllegalArgumentException("评估运行记录不存在");
        }
        List<EvalCaseResultVO> results = null;
        if (run.getResultJson() != null && !run.getResultJson().isBlank()) {
            try {
                results = JSON.parseArray(run.getResultJson(), EvalCaseResultVO.class);
            } catch (Exception e) {
                log.warn("解析评估结果明细失败（runId={}）: {}", id, e.getMessage());
            }
        }
        return toRunVO(run, results);
    }

    private EvalCaseVO toCaseVO(EvalCase c) {
        return EvalCaseVO.builder()
                .id(c.getId())
                .question(c.getQuestion())
                .category(c.getCategory())
                .expectedFiles(parseList(c.getExpectedFiles()))
                .expectedKeywords(parseList(c.getExpectedKeywords()))
                .history(parseList(c.getHistory()))
                .unanswerable(c.getUnanswerable() != null && c.getUnanswerable() == 1)
                .enabled(c.getEnabled() == null || c.getEnabled() == 1)
                .remark(c.getRemark())
                .createTime(c.getCreateTime())
                .updateTime(c.getUpdateTime())
                .build();
    }

    private static EvalRunVO toRunVO(EvalRun run, List<EvalCaseResultVO> results) {
        return EvalRunVO.builder()
                .id(run.getId())
                .status(run.getStatus())
                .total(run.getTotal())
                .progressCurrent(run.getProgressCurrent())
                .progressTotal(run.getProgressTotal())
                .sourceRecall(run.getSourceRecall())
                .contextPrecision(run.getContextPrecision())
                .faithfulness(run.getFaithfulness())
                .citationCoverage(run.getCitationCoverage())
                .refusalAccuracy(run.getRefusalAccuracy())
                .keywordHitRate(run.getKeywordHitRate())
                .avgLatencyMs(run.getAvgLatencyMs())
                .errorMessage(run.getErrorMessage())
                .triggerSource(run.getTriggerSource())
                .createTime(run.getCreateTime())
                .finishTime(run.getFinishTime())
                .results(results)
                .build();
    }

    private static List<String> parseList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = JSON.parseArray(json, String.class);
            return list == null ? List.of() : list;
        } catch (Exception e) {
            return Arrays.stream(json.split(","))
                    .map(String::strip)
                    .filter(s -> !s.isEmpty())
                    .toList();
        }
    }

    private static List<String> cleanList(List<String> list) {
        if (list == null) {
            return List.of();
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String item : list) {
            if (item != null && !item.isBlank()) {
                cleaned.add(item.strip());
            }
        }
        return new ArrayList<>(cleaned);
    }

    private static JSONObject parseObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.parseObject(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    /** 汇总指标 */
    record Metrics(Double sourceRecall, Double contextPrecision, Double faithfulness,
                   Double citationCoverage, Double refusalAccuracy, Double keywordHitRate,
                   Double avgLatencyMs) {
    }
}
