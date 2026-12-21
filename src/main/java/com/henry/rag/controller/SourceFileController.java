package com.henry.rag.controller;

import com.henry.rag.access.AccessControlService;
import com.henry.rag.access.AuditService;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.exception.BusinessException;
import com.henry.rag.pojo.dto.SourceLocateRequest;
import com.henry.rag.pojo.vo.SourceLocateVO;
import com.henry.rag.service.SourceFileService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 原文件查看、下载与分片定位接口。
 *
 * <p>引用来源面板点击「原文件 / 下载 / 定位原文」时调用；文件内容从 OSS 读取后由后端代理返回，
 * 不暴露桶内直链，鉴权沿用现有 JWT 拦截器。</p>
 */
@Tag(name = "SourceFileController", description = "原文件预览、下载与分片定位")
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/knowledge/source")
@RequiredArgsConstructor
public class SourceFileController {

    private final SourceFileService sourceFileService;
    private final AccessControlService accessControlService;
    private final AuditService auditService;

    @Operation(summary = "preview", description = "内嵌查看原文件（inline，支持 PDF/图片/文本）")
    @GetMapping("/preview")
    public ResponseEntity<byte[]> preview(@RequestParam("id") Long id) {
        return buildFileResponse(id, false);
    }

    @Operation(summary = "download", description = "下载原文件（attachment，保留原始文件名）")
    @GetMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam("id") Long id) {
        return buildFileResponse(id, true);
    }

    @Operation(summary = "locate", description = "在原文件中定位分片位置：PDF 返回页码，文本类返回原文与高亮区间")
    @PostMapping("/locate")
    public BaseResponse<SourceLocateVO> locate(@RequestBody SourceLocateRequest request) {
        if (request == null || request.getFileId() == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "缺少文件 ID");
        }
        Long userId = BaseContext.getCurrentId();
        try {
            AliOssFile file = sourceFileService.requireFile(request.getFileId());
            accessControlService.requireView(userId, file);
            auditService.allow(userId, "FILE_LOCATE", "DOC", AccessControlService.docKeyOf(file),
                    "定位资料「" + file.getFileName() + "」");
            return ResultUtils.success(sourceFileService.locate(request.getFileId(), request.getNeedle()));
        } catch (BusinessException e) {
            return ResultUtils.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            log.warn("原文件定位读取失败: fileId={}, err={}", request.getFileId(), e.getMessage());
            return ResultUtils.error(ErrorCode.SYSTEM_ERROR, e.getMessage());
        } catch (Exception e) {
            log.error("原文件定位失败: fileId={}", request.getFileId(), e);
            return ResultUtils.error(ErrorCode.SYSTEM_ERROR, "原文件定位失败：" + e.getMessage());
        }
    }

    private ResponseEntity<byte[]> buildFileResponse(Long id, boolean attachment) {
        AliOssFile file;
        byte[] bytes;
        try {
            file = sourceFileService.requireFile(id);
            Long userId = BaseContext.getCurrentId();
            try {
                accessControlService.requireView(userId, file);
            } catch (BusinessException e) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, e.getMessage());
            }
            auditService.allow(userId, attachment ? "FILE_DOWNLOAD" : "FILE_PREVIEW", "DOC",
                    AccessControlService.docKeyOf(file), "查看资料「" + file.getFileName() + "」");
            bytes = sourceFileService.loadBytes(file);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("读取原文件失败: fileId={}", id, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "读取原文件失败");
        }
        String fileName = file.getFileName() == null || file.getFileName().isBlank() ? "file" : file.getFileName();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(sourceFileService.mediaTypeOf(fileName));
        headers.setContentDisposition((attachment ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(fileName, StandardCharsets.UTF_8)
                .build());
        headers.setContentLength(bytes.length);
        headers.setCacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate());
        return new ResponseEntity<>(bytes, headers, HttpStatus.OK);
    }
}
