package com.henry.rag.service;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.repository.CrudRepository;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.henry.rag.entity.SensitiveWord;
import com.henry.rag.mapper.SensitiveWordMapper;
import com.henry.rag.service.impl.SensitiveWordServiceImpl;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SensitiveWordServiceImpl 集成测试：直连本机 MySQL（连接三元组取自
 * src/main/resources/application.yml 的 spring.datasource 节点，测试源码不落密码），
 * 不启动 Spring 容器，手动装配 MyBatis-Plus（含分页拦截器，与生产 MyBatisPlusConfig 对齐），
 * 真实读写 sensitive_word 表，@AfterEach 按记录 id 清理测试数据。
 */
class SensitiveWordServiceImplTest {

    private static String jdbcUrl;
    private static String dbUsername;
    private static String dbPassword;

    private SqlSession sqlSession;
    private SensitiveWordServiceImpl service;
    /** 收集本次测试插入的所有 id，@AfterEach 统一清理，不留脏数据 */
    private final List<Integer> insertedIds = new ArrayList<>();

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void loadDataSourceConfig() {
        try (InputStream in = SensitiveWordServiceImplTest.class.getClassLoader().getResourceAsStream("application.yml")) {
            assertNotNull(in, "classpath 下应存在 application.yml");
            Map<String, Object> root = new Yaml().load(in);
            Map<String, Object> datasource = (Map<String, Object>) ((Map<String, Object>) root.get("spring")).get("datasource");
            jdbcUrl = (String) datasource.get("url");
            dbUsername = (String) datasource.get("username");
            dbPassword = (String) datasource.get("password");
            assertNotNull(jdbcUrl, "spring.datasource.url 不能为空");
            assertFalse(dbPassword.startsWith("${"), "datasource 密码仍是占位符，请检查配置加载方式");
        } catch (Exception e) {
            throw new IllegalStateException("解析 application.yml 失败", e);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        UnpooledDataSource dataSource = new UnpooledDataSource(
                "com.mysql.cj.jdbc.Driver", jdbcUrl, dbUsername, dbPassword);
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        // 分页拦截器：与生产 MybatisPlusConfig 注册的保持一致，
        // 验证「拦截器落地后删 setTotal，total 由 count 得出」的正确行为
        MybatisPlusInterceptor mybatisPlusInterceptor = new MybatisPlusInterceptor();
        mybatisPlusInterceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        factoryBean.setPlugins(mybatisPlusInterceptor);
        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        // 手动装配需显式注册 mapper（MyBatis 不会自动扫描），同时触发 MP 的实体注解解析
        sqlSessionFactory.getConfiguration().addMapper(SensitiveWordMapper.class);
        sqlSession = sqlSessionFactory.openSession(true);
        SensitiveWordMapper mapper = sqlSession.getMapper(SensitiveWordMapper.class);

        service = new SensitiveWordServiceImpl();
        // baseMapper 原由 Spring @Autowired 注入（定义在 MP 3.5.10 的 CrudRepository），纯手动装配下反射注入
        Field baseMapperField = CrudRepository.class.getDeclaredField("baseMapper");
        baseMapperField.setAccessible(true);
        baseMapperField.set(service, mapper);
    }

    @AfterEach
    void tearDown() {
        if (!insertedIds.isEmpty()) {
            service.removeByIds(new ArrayList<>(insertedIds));
        }
        insertedIds.clear();
        if (sqlSession != null) {
            sqlSession.close();
        }
    }

    /** 构造测试敏感词并落库（记入清理清单），status 默认启用 "1" */
    private SensitiveWord insertWord(String word, String status) {
        SensitiveWord entity = new SensitiveWord();
        entity.setWord(word);
        entity.setCategory("test");
        entity.setStatus(status);
        entity.setCreatedAt(LocalDate.now().toString());
        entity.setUpdatedAt(LocalDate.now().toString());
        assertTrue(service.save(entity), "插入应成功：" + word);
        insertedIds.add(entity.getId());
        return entity;
    }

    // ---------- 1. IdType.AUTO 根治验证：自增 id 回填 ----------

    @Test
    void save_shouldBackfillAutoIncrementId() {
        // 修复前：实体缺 IdType.AUTO，MP 默认雪花 ID 塞 int 列必然新增失败
        SensitiveWord first = insertWord("测试自增甲", "1");
        SensitiveWord second = insertWord("测试自增乙", "1");

        assertNotNull(first.getId(), "AUTO 模式下 save 后 id 应回填");
        assertNotNull(second.getId(), "AUTO 模式下 save 后 id 应回填");
        assertTrue(second.getId() > first.getId(), "自增主键应严格递增");
    }

    // ---------- 2. findFirstHit：命中 / 未命中 / 禁用过滤 / 空值防御 ----------

    @Test
    void findFirstHit_shouldReturnHitWord() {
        insertWord("赌博", "1");
        Optional<SensitiveWord> hit = service.findFirstHit("我要去赌博了怎么办");
        assertTrue(hit.isPresent(), "文本包含启用状态的敏感词应命中");
        assertEquals("赌博", hit.get().getWord());
    }

    @Test
    void findFirstHit_shouldReturnEmptyWhenNoHit() {
        // 负对照：无敏感词的正常提问不拦截
        insertWord("赌博", "1");
        assertTrue(service.findFirstHit("今天天气怎么样").isEmpty(), "不包含敏感词的文本不应命中");
    }

    @Test
    void findFirstHit_shouldIgnoreDisabledWord() {
        // 负对照：禁用（status != 1）的敏感词不应参与拦截
        insertWord("测试禁用词", "0");
        assertTrue(service.findFirstHit("我的名字叫测试禁用词").isEmpty(),
                "禁用状态的敏感词不应命中——修复前全量 list() 无 status 过滤，禁用词也会拦截");
    }

    @Test
    void findFirstHit_withNullAndBlankText_shouldReturnEmpty() {
        // 异常输入防御：null / 空串 / 纯空白
        insertWord("赌博", "1");
        assertTrue(service.findFirstHit(null).isEmpty());
        assertTrue(service.findFirstHit("").isEmpty());
        assertTrue(service.findFirstHit("   ").isEmpty());
    }

    // ---------- 3. existsByWord：去重 / strip 归一化 / 负对照 ----------

    @Test
    void existsByWord_shouldDetectDuplicate() {
        insertWord("诈骗", "1");
        assertTrue(service.existsByWord("诈骗"), "已存在的词应返回 true");
        assertTrue(service.existsByWord("  诈骗  "), "带首尾空格的输入应 strip 后命中，防止绕过应用层去重");
    }

    @Test
    void existsByWord_shouldReturnFalseForAbsentWord() {
        // 负对照：不存在的词返回 false
        insertWord("诈骗", "1");
        assertFalse(service.existsByWord("不存在的词"));
        assertFalse(service.existsByWord(null), "null 输入应返回 false");
        assertFalse(service.existsByWord("  "), "空白输入应返回 false");
    }

    // ---------- 4. 分页 total 修复的负对照 ----------

    @Test
    void page_shouldReturnRealTotalNotPageSize() {
        // 表内可能已有运行时真实数据，用基线差值断言而非绝对值，对环境免疫
        long totalBefore = service.count();

        insertWord("测试分页甲", "1");
        insertWord("测试分页乙", "1");
        insertWord("测试分页丙", "1");

        Page<SensitiveWord> page = service.page(new Page<>(1, 2));
        assertEquals(2, page.getRecords().size(), "size=2 时本页应只有 2 条");
        assertEquals(totalBefore + 3, page.getTotal(),
                "total 应为基线+新增3条的真实总数——修复前 setTotal(records.size()) 用本页条数覆盖了总数");
    }
}
