package com.henry.rag.service;

import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.LifecycleNotice;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.mapper.LifecycleNoticeMapper;
import com.henry.rag.pojo.dto.FileMetaUpdateRequest;
import com.henry.rag.pojo.vo.LifecycleScanVO;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.DocVersioning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 资料生命周期服务单测（Mock 持久层）。
 */
@ExtendWith(MockitoExtension.class)
class KbLifecycleServiceTest {

    private static final long DAY = 24L * 60 * 60 * 1000;

    @Mock
    private AliOssFileMapper aliOssFileMapper;
    @Mock
    private LifecycleNoticeMapper noticeMapper;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private LifecycleNotifier lifecycleNotifier;

    private KbLifecycleService service;

    @BeforeEach
    void setUp() {
        service = new KbLifecycleService(aliOssFileMapper, noticeMapper, jdbcTemplate, lifecycleNotifier);
    }

    @Test
    void scanExpiresOverdueAndRemindsExpiringOnly() {
        Date now = new Date();
        AliOssFile overdue = AliOssFile.builder().id(1).fileName("制度.doc")
                .docStatus(DocVersioning.STATUS_ACTIVE).effectiveTo(new Date(now.getTime() - DAY)).build();
        AliOssFile expiring = AliOssFile.builder().id(2).fileName("价格表.csv")
                .docStatus(DocVersioning.STATUS_ACTIVE).effectiveTo(new Date(now.getTime() + 2 * DAY)).build();
        AliOssFile safe = AliOssFile.builder().id(3).fileName("手册.pdf")
                .docStatus(DocVersioning.STATUS_ACTIVE).effectiveTo(new Date(now.getTime() + 30 * DAY)).build();
        when(aliOssFileMapper.selectList(any())).thenReturn(List.of(overdue, expiring, safe));
        when(noticeMapper.selectList(any())).thenReturn(List.of());

        LifecycleScanVO result = service.scan();

        assertEquals(1, result.getExpiredCount());
        assertEquals(1, result.getRemindedCount());
        verify(aliOssFileMapper).updateById(org.mockito.ArgumentMatchers.argThat(
                (AliOssFile f) -> Integer.valueOf(1).equals(f.getId())
                        && DocVersioning.STATUS_EXPIRED.equals(f.getDocStatus())));

        ArgumentCaptor<LifecycleNotice> captor = ArgumentCaptor.forClass(LifecycleNotice.class);
        verify(noticeMapper, times(2)).insert(captor.capture());
        List<LifecycleNotice> notices = captor.getAllValues();
        assertTrue(notices.stream().anyMatch(n -> Long.valueOf(1L).equals(n.getFileId())
                && DocLifecyclePolicy.NOTICE_EXPIRED.equals(n.getNoticeType())
                && DocLifecyclePolicy.NOTICE_PENDING.equals(n.getStatus())));
        assertTrue(notices.stream().anyMatch(n -> Long.valueOf(2L).equals(n.getFileId())
                && DocLifecyclePolicy.NOTICE_EXPIRING.equals(n.getNoticeType())
                && n.getMessage().contains("2 天")));
        assertTrue(notices.stream().noneMatch(n -> Long.valueOf(3L).equals(n.getFileId())));
        verify(lifecycleNotifier).notifyNotices(org.mockito.ArgumentMatchers.argThat(
                list -> list != null && list.size() == 2));
    }

    @Test
    void renewUpdatesExpiryReactivatesAndClosesPendingNotices() {
        Date future = new Date(System.currentTimeMillis() + 30 * DAY);
        AliOssFile file = AliOssFile.builder().id(5).fileName("制度.doc")
                .docStatus(DocVersioning.STATUS_EXPIRED).build();
        when(aliOssFileMapper.selectById(5L)).thenReturn(file);
        LifecycleNotice pending = LifecycleNotice.builder().id(100L).fileId(5L)
                .noticeType(DocLifecyclePolicy.NOTICE_EXPIRED)
                .status(DocLifecyclePolicy.NOTICE_PENDING).build();
        when(noticeMapper.selectList(any())).thenReturn(List.of(pending));

        String message = service.renew(List.of(5L), future, 90, "张三");

        assertTrue(message.contains("已续期 1 份资料"));
        verify(aliOssFileMapper).updateById(org.mockito.ArgumentMatchers.argThat(
                (AliOssFile f) -> DocVersioning.STATUS_ACTIVE.equals(f.getDocStatus())
                        && future.equals(f.getEffectiveTo())
                        && Integer.valueOf(90).equals(f.getReviewCycleDays())
                        && "张三".equals(f.getOwner())));
        verify(noticeMapper).updateById(org.mockito.ArgumentMatchers.argThat(
                (LifecycleNotice n) -> DocLifecyclePolicy.NOTICE_DONE.equals(n.getStatus())
                        && DocLifecyclePolicy.ACTION_RENEW.equals(n.getHandleAction())));
    }

    @Test
    void renewWithoutDateUsesReviewCycleOrDefaultYear() {
        AliOssFile file = AliOssFile.builder().id(6).docStatus(DocVersioning.STATUS_ACTIVE).build();
        when(aliOssFileMapper.selectById(6L)).thenReturn(file);
        when(noticeMapper.selectList(any())).thenReturn(List.of());

        long before = System.currentTimeMillis();
        service.renew(List.of(6L), null, null, null);

        ArgumentCaptor<AliOssFile> captor = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileMapper).updateById(captor.capture());
        long newTo = captor.getValue().getEffectiveTo().getTime();
        long expected = before + DocLifecyclePolicy.DEFAULT_RENEW_DAYS * DAY;
        assertTrue(newTo >= expected && newTo <= expected + 60_000L);
    }

    @Test
    void renewSkipsReplacedOrArchivedFiles() {
        when(aliOssFileMapper.selectById(7L)).thenReturn(AliOssFile.builder().id(7)
                .docStatus(DocVersioning.STATUS_SUPERSEDED).build());

        String message = service.renew(List.of(7L), null, null, null);

        assertTrue(message.contains("没有可续期的资料"));
        verify(aliOssFileMapper, never()).updateById(any(AliOssFile.class));
    }

    @Test
    void renewRejectsPastEffectiveToAndEmptyIds() {
        assertEquals("新的失效时间必须晚于当前时间", assertThrows(IllegalArgumentException.class,
                () -> service.renew(List.of(1L), new Date(System.currentTimeMillis() - DAY), null, null)).getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.renew(List.of(), null, null, null));
        assertThrows(IllegalArgumentException.class, () -> service.offline(null));
    }

    @Test
    void offlineStopsFileImmediatelyAndClosesNotices() {
        AliOssFile file = AliOssFile.builder().id(8).fileName("价格表.csv")
                .docStatus(DocVersioning.STATUS_ACTIVE)
                .effectiveTo(new Date(System.currentTimeMillis() + 30 * DAY)).build();
        when(aliOssFileMapper.selectById(8L)).thenReturn(file);
        LifecycleNotice pending = LifecycleNotice.builder().id(101L).fileId(8L)
                .noticeType(DocLifecyclePolicy.NOTICE_EXPIRING)
                .status(DocLifecyclePolicy.NOTICE_PENDING).build();
        when(noticeMapper.selectList(any())).thenReturn(List.of(pending));

        long before = System.currentTimeMillis();
        String message = service.offline(List.of(8L));

        assertTrue(message.contains("已下线 1 份资料"));
        ArgumentCaptor<AliOssFile> captor = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileMapper).updateById(captor.capture());
        assertEquals(DocVersioning.STATUS_EXPIRED, captor.getValue().getDocStatus());
        assertTrue(captor.getValue().getEffectiveTo().getTime() >= before);
        verify(noticeMapper).updateById(org.mockito.ArgumentMatchers.argThat(
                (LifecycleNotice n) -> DocLifecyclePolicy.NOTICE_DONE.equals(n.getStatus())
                        && DocLifecyclePolicy.ACTION_OFFLINE.equals(n.getHandleAction())));
    }

    @Test
    void updateMetaEditsOwnerCycleAndDates() {
        AliOssFile file = AliOssFile.builder().id(21).fileName("制度.doc")
                .docStatus(DocVersioning.STATUS_ACTIVE).build();
        when(aliOssFileMapper.selectById(21L)).thenReturn(file);

        FileMetaUpdateRequest request = new FileMetaUpdateRequest();
        request.setId(21L);
        request.setOwner(" 李四 ");
        request.setReviewCycleDays(180);
        request.setEffectiveFrom("2026-01-01");
        request.setEffectiveTo("2027-06-30");

        String message = service.updateMeta(request);

        assertEquals("资料信息已更新", message);
        ArgumentCaptor<AliOssFile> captor = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileMapper).updateById(captor.capture());
        AliOssFile updated = captor.getValue();
        assertEquals("李四", updated.getOwner());
        assertEquals(Integer.valueOf(180), updated.getReviewCycleDays());
        assertEquals(0, updated.getEffectiveFrom().toInstant().atZone(java.time.ZoneId.systemDefault()).getHour());
        assertEquals(23, updated.getEffectiveTo().toInstant().atZone(java.time.ZoneId.systemDefault()).getHour());
    }

    @Test
    void updateMetaOnExpiredWithFutureDateReactivates() {
        AliOssFile file = AliOssFile.builder().id(22).fileName("价格表.csv")
                .docStatus(DocVersioning.STATUS_EXPIRED)
                .effectiveTo(new Date(System.currentTimeMillis() - DAY)).build();
        when(aliOssFileMapper.selectById(22L)).thenReturn(file);
        when(noticeMapper.selectList(any())).thenReturn(List.of());

        FileMetaUpdateRequest request = new FileMetaUpdateRequest();
        request.setId(22L);
        request.setEffectiveTo("2099-12-31");

        String message = service.updateMeta(request);

        assertTrue(message.contains("恢复生效"));
        ArgumentCaptor<AliOssFile> captor = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileMapper).updateById(captor.capture());
        assertEquals(DocVersioning.STATUS_ACTIVE, captor.getValue().getDocStatus());
    }

    @Test
    void updateMetaClearsFieldsWithEmptyValues() {
        Date from = new Date(System.currentTimeMillis() - 10 * DAY);
        Date to = new Date(System.currentTimeMillis() + 10 * DAY);
        AliOssFile file = AliOssFile.builder().id(23).fileName("手册.pdf")
                .docStatus(DocVersioning.STATUS_ACTIVE).owner("张三").reviewCycleDays(30)
                .effectiveFrom(from).effectiveTo(to).build();
        when(aliOssFileMapper.selectById(23L)).thenReturn(file);

        FileMetaUpdateRequest request = new FileMetaUpdateRequest();
        request.setId(23L);
        request.setOwner("");
        request.setReviewCycleDays(0);
        request.setEffectiveFrom("");
        request.setEffectiveTo("");

        String message = service.updateMeta(request);

        assertEquals("资料信息已更新", message);
        ArgumentCaptor<AliOssFile> captor = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileMapper).updateById(captor.capture());
        AliOssFile updated = captor.getValue();
        assertEquals(null, updated.getOwner());
        assertEquals(null, updated.getReviewCycleDays());
        assertEquals(null, updated.getEffectiveFrom());
        assertEquals(null, updated.getEffectiveTo());
    }

    @Test
    void updateMetaValidatesStatusAndDateRange() {
        AliOssFile deleted = AliOssFile.builder().id(24).docStatus(DocVersioning.STATUS_DELETED).build();
        when(aliOssFileMapper.selectById(24L)).thenReturn(deleted);
        FileMetaUpdateRequest req = new FileMetaUpdateRequest();
        req.setId(24L);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.updateMeta(req)).getMessage().contains("不能编辑"));

        AliOssFile active = AliOssFile.builder().id(25).docStatus(DocVersioning.STATUS_ACTIVE).build();
        when(aliOssFileMapper.selectById(25L)).thenReturn(active);
        FileMetaUpdateRequest badRange = new FileMetaUpdateRequest();
        badRange.setId(25L);
        badRange.setEffectiveFrom("2027-01-01");
        badRange.setEffectiveTo("2026-01-01");
        assertEquals("失效时间必须晚于生效时间",
                assertThrows(IllegalArgumentException.class, () -> service.updateMeta(badRange)).getMessage());

        FileMetaUpdateRequest past = new FileMetaUpdateRequest();
        past.setId(25L);
        past.setEffectiveTo("2020-01-01");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.updateMeta(past)).getMessage().contains("晚于当前时间"));
        verify(aliOssFileMapper, never()).updateById(any(AliOssFile.class));
    }
}
