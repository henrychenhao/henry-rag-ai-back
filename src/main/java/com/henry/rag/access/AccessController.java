package com.henry.rag.access;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.henry.rag.annotation.AdminOnly;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.SysAuditLog;
import com.henry.rag.entity.SysRole;
import com.henry.rag.entity.User;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.mapper.UserMapper;
import com.henry.rag.pojo.dto.RoleResourceRequest;
import com.henry.rag.pojo.dto.RoleSaveRequest;
import com.henry.rag.pojo.dto.UserRoleRequest;
import com.henry.rag.utils.DocVersioning;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 访问控制管理接口：
 * <ul>
 *   <li>{@code /me}：当前用户角色、授权文档与可管理资料（前端按此展示）；</li>
 *   <li>角色、角色资料授权、用户角色分配与审计日志查询（仅管理员）。</li>
 * </ul>
 */
@Tag(name = "AccessController", description = "访问控制：角色、资料授权与审计")
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping(ApplicationConstant.API_VERSION + "/access")
public class AccessController {

    private final AccessControlService accessControlService;
    private final AliOssFileMapper aliOssFileMapper;
    private final UserMapper userMapper;

    @Operation(summary = "me", description = "当前用户的有效角色与授权资料范围")
    @GetMapping("/me")
    public BaseResponse<Map<String, Object>> me() {
        Long userId = BaseContext.getCurrentId();
        AccessScope scope = accessControlService.resolve(userId);
        User user = userId == null ? null : userMapper.selectById(userId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", userId);
        result.put("userName", user == null ? null : user.getUserName());
        result.put("name", user == null ? null : user.getName());
        result.put("admin", scope.admin());
        List<Map<String, Object>> roles = new ArrayList<>();
        for (SysRole role : accessControlService.rolesOf(userId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", role.getId());
            m.put("code", role.getCode());
            m.put("name", role.getName());
            roles.add(m);
        }
        result.put("roles", roles);
        result.put("docKeys", scope.admin() ? null : scope.docKeys());

        List<AliOssFile> files = aliOssFileMapper.selectList(null);
        List<Map<String, Object>> docs = new ArrayList<>();
        if (files != null) {
            for (AliOssFile file : files) {
                String docKey = AccessControlService.docKeyOf(file);
                boolean visible = scope.admin() || (docKey != null && scope.docKeys().contains(docKey));
                if (!visible) {
                    continue;
                }
                Map<String, Object> doc = new LinkedHashMap<>();
                doc.put("id", file.getId());
                doc.put("fileName", file.getFileName());
                doc.put("docKey", docKey);
                doc.put("version", file.getVersion());
                doc.put("docStatus", file.getDocStatus());
                // 管理员对全部资料可管理；普通用户仅对本人上传或角色授予 MANAGE 的资料可管理
                boolean canManage = scope.admin() || isManageAllowed(userId, file, docKey);
                doc.put("permission", canManage ? AccessControlService.PERM_MANAGE : AccessControlService.PERM_VIEW);
                docs.add(doc);
            }
        }
        result.put("docs", docs);
        return ResultUtils.success(result);
    }

    private boolean isManageAllowed(Long userId, AliOssFile file, String docKey) {
        if (file.getUploaderId() != null && userId != null && file.getUploaderId().longValue() == userId.longValue()) {
            return true;
        }
        if (docKey == null) {
            return false;
        }
        // 复用 canManage 的语义：构造临时实例避免依赖文件名
        AliOssFile probe = AliOssFile.builder().id(file.getId()).fileName(file.getFileName())
                .docKey(docKey).uploaderId(file.getUploaderId()).build();
        return accessControlService.canManage(userId, probe);
    }

    @Operation(summary = "roles", description = "角色列表（含用户数与授权数）")
    @AdminOnly
    @GetMapping("/roles")
    public BaseResponse<List<Map<String, Object>>> roles() {
        return ResultUtils.success(accessControlService.listRoles());
    }

    @Operation(summary = "saveRole", description = "新增或编辑角色")
    @AdminOnly
    @PostMapping("/role")
    public BaseResponse<SysRole> saveRole(@RequestBody RoleSaveRequest request) {
        try {
            return ResultUtils.success(accessControlService.saveRole(request));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "deleteRole", description = "删除角色（内置角色不可删除）")
    @AdminOnly
    @DeleteMapping("/role")
    public BaseResponse<String> deleteRole(@RequestParam("id") Long id) {
        accessControlService.deleteRole(id);
        return ResultUtils.success("角色已删除");
    }

    @Operation(summary = "roleResources", description = "查询角色的资料授权列表")
    @AdminOnly
    @GetMapping("/role/resources")
    public BaseResponse<List<Map<String, Object>>> roleResources(@RequestParam("roleId") Long roleId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (var r : accessControlService.listRoleResources(roleId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("roleId", r.getRoleId());
            m.put("resourceType", r.getResourceType());
            m.put("resourceId", r.getResourceId());
            m.put("permission", r.getPermission());
            result.add(m);
        }
        return ResultUtils.success(result);
    }

    @Operation(summary = "saveRoleResources", description = "整体替换角色的资料授权（doc_key + VIEW/MANAGE）")
    @AdminOnly
    @PostMapping("/role/resources")
    public BaseResponse<Map<String, Object>> saveRoleResources(@RequestBody RoleResourceRequest request) {
        if (request == null || request.getRoleId() == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "缺少角色 ID");
        }
        int count = accessControlService.replaceRoleResources(request.getRoleId(), request.getItems());
        return ResultUtils.success(Map.of("count", count));
    }

    @Operation(summary = "docs", description = "全部知识库资料（用于授权选择）")
    @AdminOnly
    @GetMapping("/docs")
    public BaseResponse<List<Map<String, Object>>> docs() {
        return ResultUtils.success(accessControlService.listDocsForGrant());
    }

    @Operation(summary = "users", description = "用户列表及其角色绑定")
    @AdminOnly
    @GetMapping("/users")
    public BaseResponse<List<Map<String, Object>>> users() {
        return ResultUtils.success(accessControlService.listUsersWithRoles());
    }

    @Operation(summary = "assignUserRoles", description = "设置用户的角色（全量替换）")
    @AdminOnly
    @PostMapping("/user/roles")
    public BaseResponse<String> assignUserRoles(@RequestBody UserRoleRequest request) {
        if (request == null || request.getUserId() == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "缺少用户 ID");
        }
        accessControlService.assignUserRoles(request.getUserId(), request.getRoleIds());
        return ResultUtils.success("角色分配成功");
    }

    @Operation(summary = "audit", description = "访问审计日志（分页，可按动作与用户过滤）")
    @AdminOnly
    @GetMapping("/audit")
    public BaseResponse<Map<String, Object>> audit(@RequestParam(defaultValue = "1") Integer page,
                                                   @RequestParam(defaultValue = "20") Integer pageSize,
                                                   @RequestParam(required = false) String action,
                                                   @RequestParam(required = false) Long userId) {
        IPage<SysAuditLog> result = accessControlService.listAuditLogs(page, pageSize, action, userId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", result.getTotal());
        data.put("records", result.getRecords());
        return ResultUtils.success(data);
    }

    /**
     * 供资料授权下拉使用：规范化文件名 -> doc_key，保持与入库一致的规则。
     */
    static String normalizeDocKey(String value) {
        return DocVersioning.docKey(value);
    }
}
