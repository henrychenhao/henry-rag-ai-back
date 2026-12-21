package com.henry.rag.access;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.SysAuditLog;
import com.henry.rag.entity.SysRole;
import com.henry.rag.entity.SysRoleResource;
import com.henry.rag.entity.SysUserRole;
import com.henry.rag.entity.User;
import com.henry.rag.exception.BusinessException;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.mapper.SysAuditLogMapper;
import com.henry.rag.mapper.SysRoleMapper;
import com.henry.rag.mapper.SysRoleResourceMapper;
import com.henry.rag.mapper.SysUserRoleMapper;
import com.henry.rag.mapper.UserMapper;
import com.henry.rag.pojo.dto.RoleResourceItem;
import com.henry.rag.pojo.dto.RoleSaveRequest;
import com.henry.rag.utils.DocVersioning;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 访问控制核心服务：RBAC（用户-角色）+ 文档级 ACL（角色-资源-动作）。
 *
 * <ul>
 *   <li>权限动作：VIEW 可检索 / 引用 / 查看原文；MANAGE 可上传换版 / 改元数据 / 下线 / 删除；</li>
 *   <li>授权资源使用稳定标识 {@code doc_key}（同一资料换版后不变），不按文件名；</li>
 *   <li>资料上传人（uploader_id）是所上传资料的隐式管理者；</li>
 *   <li>系统内部调用（评估任务、定时任务，BaseContext 为空）按管理员处理；</li>
 *   <li>权限实时查库，变更后立即生效；鉴权失败抛 {@link BusinessException}（NO_AUTH_ERROR）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccessControlService {

    public static final String PERM_VIEW = "VIEW";
    public static final String PERM_MANAGE = "MANAGE";
    public static final String ROLE_ADMIN_CODE = "ADMIN";
    public static final String RESOURCE_DOC = "DOC";

    private static final Pattern ROLE_CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_]{1,31}");

    private final AliOssFileMapper aliOssFileMapper;
    private final UserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysRoleResourceMapper roleResourceMapper;
    private final SysAuditLogMapper auditLogMapper;
    private final AuditService auditService;

    // ---------------------------------------------------------------------
    // 身份与权限解析
    // ---------------------------------------------------------------------

    public boolean isAdmin(Long userId) {
        if (userId == null) {
            // 系统内部调用（评估任务等）没有登录上下文，按管理员处理
            return true;
        }
        for (SysRole role : rolesOf(userId)) {
            if (ROLE_ADMIN_CODE.equalsIgnoreCase(role.getCode())) {
                return true;
            }
        }
        // 兼容历史账号：用户名为 admin 的账号默认超级管理员
        User user = userMapper.selectById(userId);
        return user != null && "admin".equalsIgnoreCase(user.getUserName());
    }

    public List<SysRole> rolesOf(Long userId) {
        if (userId == null) {
            return List.of();
        }
        List<SysUserRole> bindings = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        if (bindings == null || bindings.isEmpty()) {
            return List.of();
        }
        List<Long> roleIds = bindings.stream().map(SysUserRole::getRoleId).filter(Objects::nonNull).distinct().toList();
        if (roleIds.isEmpty()) {
            return List.of();
        }
        List<SysRole> roles = roleMapper.selectBatchIds(roleIds);
        return roles == null ? List.of() : roles;
    }

    public List<String> roleCodesOf(Long userId) {
        return rolesOf(userId).stream().map(SysRole::getCode).filter(Objects::nonNull).distinct().toList();
    }

    /**
     * 解析用户的有效访问范围（只包含当前仍存在的文档）。
     */
    public AccessScope resolve(Long userId) {
        if (isAdmin(userId)) {
            return new AccessScope(userId, true, Set.of());
        }
        List<AliOssFile> files = aliOssFileMapper.selectList(null);
        if (files == null) {
            files = List.of();
        }
        Set<String> existing = new LinkedHashSet<>();
        Set<String> owned = new LinkedHashSet<>();
        for (AliOssFile file : files) {
            String docKey = docKeyOf(file);
            if (docKey == null) {
                continue;
            }
            existing.add(docKey);
            if (file.getUploaderId() != null && userId != null
                    && file.getUploaderId().longValue() == userId.longValue()) {
                owned.add(docKey);
            }
        }
        Set<String> allowed = new LinkedHashSet<>();
        // 1) 角色资源授权（VIEW / MANAGE 均包含查看与检索）
        List<Long> roleIds = rolesOf(userId).stream().map(SysRole::getId).filter(Objects::nonNull).distinct().toList();
        if (!roleIds.isEmpty()) {
            List<SysRoleResource> resources = roleResourceMapper.selectList(
                    new LambdaQueryWrapper<SysRoleResource>().in(SysRoleResource::getRoleId, roleIds));
            if (resources != null) {
                for (SysRoleResource r : resources) {
                    if (r == null || r.getResourceId() == null || r.getResourceId().isBlank()) {
                        continue;
                    }
                    if (!RESOURCE_DOC.equalsIgnoreCase(r.getResourceType())) {
                        continue;
                    }
                    String docKey = DocVersioning.docKey(r.getResourceId());
                    if (docKey != null) {
                        allowed.add(docKey);
                    }
                }
            }
        }
        // 2) 本人上传的资料（所有者）
        allowed.addAll(owned);
        // 3) 只保留当前存在的文档
        allowed.retainAll(existing);
        return new AccessScope(userId, false, allowed);
    }

    public boolean canView(Long userId, AliOssFile file) {
        if (isAdmin(userId)) {
            return true;
        }
        if (file == null) {
            return false;
        }
        String docKey = docKeyOf(file);
        return docKey != null && resolve(userId).docKeys().contains(docKey);
    }

    public boolean canManage(Long userId, AliOssFile file) {
        if (isAdmin(userId)) {
            return true;
        }
        if (file == null) {
            return false;
        }
        if (file.getUploaderId() != null && userId != null
                && file.getUploaderId().longValue() == userId.longValue()) {
            return true;
        }
        String docKey = docKeyOf(file);
        if (docKey == null || userId == null) {
            return false;
        }
        List<Long> roleIds = rolesOf(userId).stream().map(SysRole::getId).filter(Objects::nonNull).distinct().toList();
        if (roleIds.isEmpty()) {
            return false;
        }
        List<SysRoleResource> resources = roleResourceMapper.selectList(
                new LambdaQueryWrapper<SysRoleResource>()
                        .in(SysRoleResource::getRoleId, roleIds)
                        .eq(SysRoleResource::getResourceType, RESOURCE_DOC)
                        .eq(SysRoleResource::getPermission, PERM_MANAGE));
        if (resources == null) {
            return false;
        }
        for (SysRoleResource r : resources) {
            if (r != null && docKey.equals(DocVersioning.docKey(r.getResourceId()))) {
                return true;
            }
        }
        return false;
    }

    public void requireAdmin() {
        Long userId = BaseContext.getCurrentId();
        if (!isAdmin(userId)) {
            throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "需要管理员权限");
        }
    }

    public void requireManage(AliOssFile file) {
        Long userId = BaseContext.getCurrentId();
        if (!canManage(userId, file)) {
            String docKey = file == null ? null : docKeyOf(file);
            auditService.deny(userId, "FILE_MANAGE", RESOURCE_DOC, docKey,
                    "无管理权限：资料「" + (file == null ? "" : file.getFileName()) + "」");
            throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "无权限操作该资料，请联系管理员授予管理权限");
        }
    }

    public void requireView(Long userId, AliOssFile file) {
        if (canView(userId, file)) {
            return;
        }
        String docKey = file == null ? null : docKeyOf(file);
        auditService.deny(userId, "FILE_VIEW", RESOURCE_DOC, docKey,
                "无查看权限：资料「" + (file == null ? "" : file.getFileName()) + "」");
        throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "无权访问该资料");
    }

    public static String docKeyOf(AliOssFile file) {
        if (file == null) {
            return null;
        }
        String key = file.getDocKey();
        if (key != null && !key.isBlank()) {
            return DocVersioning.docKey(key);
        }
        return DocVersioning.docKey(file.getFileName());
    }

    // ---------------------------------------------------------------------
    // 管理接口：角色 / 授权 / 用户角色
    // ---------------------------------------------------------------------

    public List<Map<String, Object>> listRoles() {
        List<SysRole> roles = roleMapper.selectList(
                new LambdaQueryWrapper<SysRole>().orderByAsc(SysRole::getId));
        List<Map<String, Object>> result = new ArrayList<>();
        if (roles == null) {
            return result;
        }
        Map<Long, Integer> userCounts = new LinkedHashMap<>();
        List<SysUserRole> bindings = userRoleMapper.selectList(null);
        if (bindings != null) {
            for (SysUserRole b : bindings) {
                if (b.getRoleId() != null) {
                    userCounts.merge(b.getRoleId(), 1, Integer::sum);
                }
            }
        }
        Map<Long, Integer> resourceCounts = new LinkedHashMap<>();
        List<SysRoleResource> resources = roleResourceMapper.selectList(null);
        if (resources != null) {
            for (SysRoleResource r : resources) {
                if (r.getRoleId() != null) {
                    resourceCounts.merge(r.getRoleId(), 1, Integer::sum);
                }
            }
        }
        for (SysRole role : roles) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", role.getId());
            m.put("code", role.getCode());
            m.put("name", role.getName());
            m.put("description", role.getDescription());
            m.put("builtIn", role.getBuiltIn() != null && role.getBuiltIn() == 1);
            m.put("userCount", userCounts.getOrDefault(role.getId(), 0));
            m.put("resourceCount", resourceCounts.getOrDefault(role.getId(), 0));
            result.add(m);
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public SysRole saveRole(RoleSaveRequest request) {
        if (request == null || request.getName() == null || request.getName().isBlank()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "角色名称不能为空");
        }
        String name = request.getName().strip();
        if (request.getId() == null) {
            if (request.getCode() == null || !ROLE_CODE.matcher(request.getCode().strip()).matches()) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "角色编码需以字母开头，仅含字母、数字、下划线，长度 2-32");
            }
            String code = request.getCode().strip().toUpperCase();
            if (ROLE_ADMIN_CODE.equals(code)) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "ADMIN 为内置角色编码");
            }
            Long exists = roleMapper.selectCount(new LambdaQueryWrapper<SysRole>().eq(SysRole::getCode, code));
            if (exists != null && exists > 0) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "角色编码已存在");
            }
            SysRole role = SysRole.builder()
                    .code(code)
                    .name(name)
                    .description(request.getDescription())
                    .builtIn(0)
                    .createTime(LocalDateTime.now())
                    .updateTime(LocalDateTime.now())
                    .build();
            roleMapper.insert(role);
            auditService.allow(BaseContext.getCurrentId(), "ROLE_CREATE", "ROLE", String.valueOf(role.getId()), "创建角色 " + code);
            return role;
        }
        SysRole existing = roleMapper.selectById(request.getId());
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "角色不存在");
        }
        existing.setName(name);
        existing.setDescription(request.getDescription());
        existing.setUpdateTime(LocalDateTime.now());
        roleMapper.updateById(existing);
        auditService.allow(BaseContext.getCurrentId(), "ROLE_UPDATE", "ROLE", String.valueOf(existing.getId()), "更新角色 " + existing.getCode());
        return existing;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteRole(Long roleId) {
        SysRole role = roleMapper.selectById(roleId);
        if (role == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "角色不存在");
        }
        if (role.getBuiltIn() != null && role.getBuiltIn() == 1) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "内置角色不可删除");
        }
        roleResourceMapper.delete(new LambdaQueryWrapper<SysRoleResource>().eq(SysRoleResource::getRoleId, roleId));
        userRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, roleId));
        roleMapper.deleteById(roleId);
        auditService.allow(BaseContext.getCurrentId(), "ROLE_DELETE", "ROLE", String.valueOf(roleId), "删除角色 " + role.getCode());
    }

    public List<SysRoleResource> listRoleResources(Long roleId) {
        if (roleId == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "缺少角色 ID");
        }
        List<SysRoleResource> list = roleResourceMapper.selectList(
                new LambdaQueryWrapper<SysRoleResource>()
                        .eq(SysRoleResource::getRoleId, roleId)
                        .orderByAsc(SysRoleResource::getId));
        return list == null ? List.of() : list;
    }

    @Transactional(rollbackFor = Exception.class)
    public int replaceRoleResources(Long roleId, List<RoleResourceItem> items) {
        SysRole role = roleMapper.selectById(roleId);
        if (role == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "角色不存在");
        }
        if (ROLE_ADMIN_CODE.equalsIgnoreCase(role.getCode())) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "超级管理员默认拥有全部资料权限，无需分配资源");
        }
        roleResourceMapper.delete(new LambdaQueryWrapper<SysRoleResource>().eq(SysRoleResource::getRoleId, roleId));
        int inserted = 0;
        if (items != null) {
            Set<String> dedupe = new LinkedHashSet<>();
            for (RoleResourceItem item : items) {
                if (item == null || item.getResourceId() == null || item.getResourceId().isBlank()) {
                    continue;
                }
                String docKey = DocVersioning.docKey(item.getResourceId());
                String perm = item.getPermission() == null || item.getPermission().isBlank()
                        ? PERM_VIEW : item.getPermission().strip().toUpperCase();
                if (!PERM_VIEW.equals(perm) && !PERM_MANAGE.equals(perm)) {
                    throw new BusinessException(ErrorCode.PARAMS_ERROR, "不支持的权限动作：" + perm);
                }
                if (docKey == null || !dedupe.add(docKey + "|" + perm)) {
                    continue;
                }
                roleResourceMapper.insert(SysRoleResource.builder()
                        .roleId(roleId)
                        .resourceType(RESOURCE_DOC)
                        .resourceId(docKey)
                        .permission(perm)
                        .createTime(LocalDateTime.now())
                        .build());
                inserted++;
            }
        }
        auditService.allow(BaseContext.getCurrentId(), "ROLE_GRANT", "ROLE", String.valueOf(roleId),
                "更新角色 " + role.getCode() + " 资料授权，共 " + inserted + " 条");
        return inserted;
    }

    public List<Map<String, Object>> listUsersWithRoles() {
        List<User> users = userMapper.selectList(null);
        List<Map<String, Object>> result = new ArrayList<>();
        if (users == null) {
            return result;
        }
        List<SysUserRole> bindings = userRoleMapper.selectList(null);
        List<SysRole> roles = roleMapper.selectList(null);
        Map<Long, SysRole> roleById = new LinkedHashMap<>();
        if (roles != null) {
            for (SysRole r : roles) {
                roleById.put(r.getId(), r);
            }
        }
        Map<Long, List<Long>> roleIdsByUser = new LinkedHashMap<>();
        Map<Long, List<String>> roleNamesByUser = new LinkedHashMap<>();
        if (bindings != null) {
            for (SysUserRole b : bindings) {
                SysRole role = roleById.get(b.getRoleId());
                if (role == null) {
                    continue;
                }
                roleIdsByUser.computeIfAbsent(b.getUserId(), k -> new ArrayList<>()).add(role.getId());
                roleNamesByUser.computeIfAbsent(b.getUserId(), k -> new ArrayList<>()).add(role.getName());
            }
        }
        for (User user : users) {
            Map<String, Object> m = new LinkedHashMap<>();
            Long uid = user.getId() == null ? null : user.getId().longValue();
            m.put("id", user.getId());
            m.put("userName", user.getUserName());
            m.put("name", user.getName());
            m.put("status", user.getStatus());
            m.put("admin", "admin".equalsIgnoreCase(user.getUserName()));
            m.put("roleIds", roleIdsByUser.getOrDefault(uid, List.of()));
            m.put("roleNames", roleNamesByUser.getOrDefault(uid, List.of()));
            result.add(m);
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public void assignUserRoles(Long userId, List<Long> roleIds) {
        User user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "用户不存在");
        }
        if ("admin".equalsIgnoreCase(user.getUserName())) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "内置管理员账号的角色不可调整");
        }
        userRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        Set<Long> applied = new LinkedHashSet<>();
        if (roleIds != null) {
            for (Long roleId : roleIds) {
                if (roleId == null || !applied.add(roleId)) {
                    continue;
                }
                if (roleMapper.selectById(roleId) == null) {
                    continue;
                }
                userRoleMapper.insert(SysUserRole.builder()
                        .userId(userId)
                        .roleId(roleId)
                        .createTime(LocalDateTime.now())
                        .build());
            }
        }
        auditService.allow(BaseContext.getCurrentId(), "USER_ROLE_ASSIGN", "USER", String.valueOf(userId),
                "分配角色 " + applied);
    }

    public List<Map<String, Object>> listDocsForGrant() {
        List<AliOssFile> files = aliOssFileMapper.selectList(
                new LambdaQueryWrapper<AliOssFile>().orderByAsc(AliOssFile::getId));
        List<Map<String, Object>> result = new ArrayList<>();
        if (files == null) {
            return result;
        }
        for (AliOssFile file : files) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", file.getId());
            m.put("fileName", file.getFileName());
            m.put("docKey", docKeyOf(file));
            m.put("version", file.getVersion());
            m.put("docStatus", file.getDocStatus());
            m.put("uploaderId", file.getUploaderId());
            result.add(m);
        }
        return result;
    }

    public Page<SysAuditLog> listAuditLogs(Integer page, Integer pageSize, String action, Long userId) {
        int p = page == null || page < 1 ? 1 : page;
        int size = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        LambdaQueryWrapper<SysAuditLog> wrapper = new LambdaQueryWrapper<>();
        if (action != null && !action.isBlank()) {
            wrapper.eq(SysAuditLog::getAction, action.strip());
        }
        if (userId != null) {
            wrapper.eq(SysAuditLog::getUserId, userId);
        }
        wrapper.orderByDesc(SysAuditLog::getId);
        return auditLogMapper.selectPage(new Page<>(p, size), wrapper);
    }
}
