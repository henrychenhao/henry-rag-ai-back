package com.henry.rag.pojo.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 原文件定位结果：返回原文展示方式与片段位置。
 *
 * <ul>
 *   <li>{@code pdf}：前端内嵌预览原文件并跳转到 {@code page} 页；</li>
 *   <li>{@code image}：前端直接预览图片；</li>
 *   <li>{@code text}：返回解析后的原文 {@code text} 及高亮区间 {@code [start, end)}；</li>
 *   <li>{@code other}：无法解析的格式，仅提供下载/打开原文件。</li>
 * </ul>
 */
@Data
@Builder
public class SourceLocateVO {

    /** 知识库文件 ID */
    private Long fileId;
    /** 原始文件名 */
    private String fileName;
    /** 文件后缀（小写，不含点） */
    private String ext;
    /** 展示类型：pdf / image / text / other */
    private String fileType;
    /** 是否在内嵌预览器中可预览（pdf / image / text） */
    private Boolean previewable;
    /** 是否成功定位到分片在原文中的位置 */
    private Boolean located;
    /** PDF：命中的页码（从 1 开始），未定位到为 null */
    private Integer page;
    /** PDF：总页数 */
    private Integer totalPages;
    /** 文本类：高亮起始下标（相对返回的 text） */
    private Integer start;
    /** 文本类：高亮结束下标（不含，相对返回的 text） */
    private Integer end;
    /** 文本类：返回文本的总字符数（截断前） */
    private Integer totalChars;
    /** 文本类：原文内容（过长时仅返回定位片段附近的窗口） */
    private String text;
    /** 文本类：是否因原文过长只返回了局部窗口 */
    private Boolean truncated;
    /** 提示信息（未精确定位、解析失败等） */
    private String message;
}
