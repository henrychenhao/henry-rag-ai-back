package com.henry.rag.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * @Title: UserLoginVo
 * @Author Henry
 * @Package com.Henry.rag.pojo.vo
 * @Date 2025/2/14 21:47
 * @description: 用户登录VO
 */

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserLoginVO {

    private Integer id;

    private String userName;

    private String name;

    private String token;

    /** 角色编码列表（ADMIN 表示超级管理员） */
    private List<String> roles;

    /** 是否超级管理员 */
    private Boolean isAdmin;
}
