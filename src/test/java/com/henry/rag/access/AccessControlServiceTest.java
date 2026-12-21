package com.henry.rag.access;

import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.SysRole;
import com.henry.rag.entity.SysRoleResource;
import com.henry.rag.entity.SysUserRole;
import com.henry.rag.entity.User;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.mapper.SysAuditLogMapper;
import com.henry.rag.mapper.SysRoleMapper;
import com.henry.rag.mapper.SysRoleResourceMapper;
import com.henry.rag.mapper.SysUserRoleMapper;
import com.henry.rag.mapper.UserMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccessControlServiceTest {

    @Mock
    private AliOssFileMapper aliOssFileMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private SysRoleMapper roleMapper;
    @Mock
    private SysUserRoleMapper userRoleMapper;
    @Mock
    private SysRoleResourceMapper roleResourceMapper;
    @Mock
    private SysAuditLogMapper auditLogMapper;
    @Mock
    private AuditService auditService;

    @InjectMocks
    private AccessControlService service;

    private static AliOssFile file(int id, String name, Long uploaderId) {
        return AliOssFile.builder().id(id).fileName(name).docKey(name).version(1).uploaderId(uploaderId).build();
    }

    @Test
    void nullContextIsTreatedAsSystemAdmin() {
        assertTrue(service.isAdmin(null));
        AccessScope scope = service.resolve(null);
        assertTrue(scope.admin());
        assertFalse(scope.isEmpty());
    }

    @Test
    void adminUsernameWithoutRoleIsStillAdmin() {
        when(userRoleMapper.selectList(any())).thenReturn(List.of());
        when(userMapper.selectById(666497L)).thenReturn(User.builder().id(666497).userName("admin").build());
        assertTrue(service.isAdmin(666497L));
    }

    @Test
    void resolveUnionsRoleGrantsAndOwnUploadsAndKeepsExistingOnly() {
        long userId = 9L;
        AliOssFile rules = file(1, "企业办公室规章制度.doc", null);
        AliOssFile roster = file(2, "分班.pdf", null);
        AliOssFile mine = file(3, "我上传的笔记.txt", userId);
        when(userRoleMapper.selectList(any())).thenReturn(List.of(SysUserRole.builder().userId(userId).roleId(5L).build()));
        when(roleMapper.selectBatchIds(List.of(5L))).thenReturn(List.of(SysRole.builder().id(5L).code("VIEWER").build()));
        when(userMapper.selectById(userId)).thenReturn(User.builder().id(9).userName("alice").build());
        when(aliOssFileMapper.selectList(null)).thenReturn(List.of(rules, roster, mine));
        when(roleResourceMapper.selectList(any())).thenReturn(List.of(
                SysRoleResource.builder().roleId(5L).resourceType("DOC").resourceId("企业办公室规章制度.doc").permission("VIEW").build(),
                // 授权了已不存在的文档：结果中不应出现
                SysRoleResource.builder().roleId(5L).resourceType("DOC").resourceId("已删除文档.pdf").permission("MANAGE").build()));

        AccessScope scope = service.resolve(userId);

        assertFalse(scope.admin());
        assertEquals(Set.of("企业办公室规章制度.doc", "我上传的笔记.txt"), scope.docKeys());
        assertTrue(scope.canAccess("企业办公室规章制度.doc"));
        assertFalse(scope.canAccess("分班.pdf"));
    }

    @Test
    void resolveReturnsEmptyScopeForUserWithoutRolesOrUploads() {
        long userId = 11L;
        when(userRoleMapper.selectList(any())).thenReturn(List.of());
        when(userMapper.selectById(userId)).thenReturn(User.builder().id(11).userName("bob").build());
        when(aliOssFileMapper.selectList(null)).thenReturn(List.of(file(1, "制度.doc", null)));

        AccessScope scope = service.resolve(userId);

        assertFalse(scope.admin());
        assertTrue(scope.isEmpty());
    }

    @Test
    void uploaderCanManageOwnFileButNotOthers() {
        long alice = 9L;
        AliOssFile mine = file(3, "我上传的笔记.txt", alice);
        AliOssFile other = file(1, "制度.doc", null);
        lenient().when(userRoleMapper.selectList(any())).thenReturn(List.of());
        lenient().when(roleMapper.selectBatchIds(any())).thenReturn(List.of());
        lenient().when(roleResourceMapper.selectList(any())).thenReturn(List.of());

        assertTrue(service.canManage(alice, mine));
        assertFalse(service.canManage(alice, other));
    }

    @Test
    void managePermissionInRoleAllowsManage() {
        long editor = 12L;
        AliOssFile rules = file(1, "制度.doc", null);
        when(userRoleMapper.selectList(any())).thenReturn(List.of(SysUserRole.builder().userId(editor).roleId(6L).build()));
        when(roleMapper.selectBatchIds(List.of(6L))).thenReturn(List.of(SysRole.builder().id(6L).code("EDITOR").build()));
        when(roleResourceMapper.selectList(any())).thenReturn(List.of(
                SysRoleResource.builder().roleId(6L).resourceType("DOC").resourceId("制度.doc").permission("MANAGE").build()));

        assertTrue(service.canManage(editor, rules));
    }

    @Test
    void requireManageAndViewDenyAndAuditWhenNoPermission() {
        long alice = 9L;
        AliOssFile rules = file(1, "制度.doc", null);
        when(userRoleMapper.selectList(any())).thenReturn(List.of());
        lenient().when(userMapper.selectById(alice)).thenReturn(User.builder().id(9).userName("alice").build());
        lenient().when(roleMapper.selectBatchIds(any())).thenReturn(List.of());
        lenient().when(aliOssFileMapper.selectList(null)).thenReturn(List.of(rules));

        com.henry.rag.context.BaseContext.setCurrentId(alice);
        try {
            org.junit.jupiter.api.Assertions.assertThrows(com.henry.rag.exception.BusinessException.class,
                    () -> service.requireManage(rules));
            org.junit.jupiter.api.Assertions.assertThrows(com.henry.rag.exception.BusinessException.class,
                    () -> service.requireView(alice, rules));
        } finally {
            com.henry.rag.context.BaseContext.removeCurrentId();
        }
        verify(auditService).deny(alice, "FILE_MANAGE", AccessControlService.RESOURCE_DOC, "制度.doc",
                "无管理权限：资料「制度.doc」");
        verify(auditService).deny(alice, "FILE_VIEW", AccessControlService.RESOURCE_DOC, "制度.doc",
                "无查看权限：资料「制度.doc」");
    }
}
