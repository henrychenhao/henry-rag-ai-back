package com.henry.rag.controller;

import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.access.AccessControlService;
import com.henry.rag.access.AuditService;
import com.henry.rag.annotation.AdminOnly;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.PageResult;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.context.BaseContext;
import com.henry.rag.constant.JwtClaimsConstant;
import com.henry.rag.entity.User;
import com.henry.rag.pojo.dto.PasswordDTO;
import com.henry.rag.pojo.dto.UserDTO;
import com.henry.rag.pojo.dto.UserPageQueryDTO;
import com.henry.rag.pojo.vo.UserLoginVO;
import com.henry.rag.config.JwtProperties;
import com.henry.rag.service.UserService;
import com.henry.rag.utils.JwtUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.DigestUtils;
import org.springframework.web.bind.annotation.*;

import javax.security.auth.login.AccountLockedException;
import javax.security.auth.login.AccountNotFoundException;
import java.util.HashMap;
import java.util.Map;

/**
 * @Title: UserController
 * @Author Henry
 * @Package com.Henry.rag.controller
 * @description: 用户控制层
 */

@Tag(name="UserController",description = "用户管理")
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/user")
public class UserController {
    @Autowired
    private UserService userService;
    @Autowired
    private JwtProperties jwtProperties;
    @Autowired
    private AccessControlService accessControlService;
    @Autowired
    private AuditService auditService;


    /**
     * 修改密码
     */
    @PostMapping("/updatePassword")
    @Operation(summary = "updatePassword",description = "修改密码")
    public BaseResponse updatePassword(@RequestBody PasswordDTO passwordDTO) {
        if (passwordDTO == null || passwordDTO.getNewPassword() == null || passwordDTO.getConfirmPassword() == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "参数不能为空");
        }
        if (!passwordDTO.getNewPassword().equals(passwordDTO.getConfirmPassword())) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "新密码与确认密码不一致");
        }
        if (passwordDTO.getNewPassword().length() < 6) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "新密码长度不能少于6位");
        }
        Long currentId = BaseContext.getCurrentId();
        if (currentId == null) {
            return ResultUtils.error(ErrorCode.NOT_LOGIN_ERROR);
        }
        Long targetId = passwordDTO.getId() == null ? currentId : passwordDTO.getId().longValue();
        if (!currentId.equals(targetId) && !accessControlService.isAdmin(currentId)) {
            auditService.deny(currentId, "PASSWORD_CHANGE", "USER", String.valueOf(targetId), "越权修改他人密码");
            return ResultUtils.error(ErrorCode.NO_AUTH_ERROR, "无权修改他人密码");
        }
        log.info("修改密码：当前用户 {} 目标用户 {}", currentId, targetId);
        User user = userService.getById(targetId);
        if (user == null) {
            return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, "用户不存在");
        }
        String oldPassword = passwordDTO.getOldPassword() == null ? "" : passwordDTO.getOldPassword();
        String s = DigestUtils.md5DigestAsHex(oldPassword.getBytes());
        if (!user.getPassword().equals(s)) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "旧密码错误");
        }
        User update = new User();
        update.setId(user.getId());
        update.setPassword(DigestUtils.md5DigestAsHex(passwordDTO.getNewPassword().getBytes()));
        userService.updateById(update);
        auditService.allow(currentId, "PASSWORD_CHANGE", "USER", String.valueOf(targetId),
                currentId.equals(targetId) ? "修改本人密码" : "管理员重置他人密码");
        return ResultUtils.success("修改密码成功");
    }

    /**
     * 注册
     *
     */
    @PostMapping("/register")
    @Operation(summary = "register",description = "注册")
    public BaseResponse register(@RequestBody User user) {
        log.info("注册用户：{}", user == null ? null : user.getUserName());
        if (user == null || user.getUserName() == null || user.getUserName().isBlank()
                || user.getPassword() == null || user.getPassword().length() < 6) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "用户名不能为空且密码长度不能少于6位");
        }

        if (userService.getByUsername(user.getUserName())) {
            return ResultUtils.error("用户名已存在");
        }else {
            userService.register(user);
        }
        return ResultUtils.success("注册成功");
    }


    /**
     * 登录
     *
     * @param
     * @return
     */
    @PostMapping("/login")
    @Operation(summary = "login",description = "登录")
    public BaseResponse login(@RequestParam(value = "userName") String userName,
                                               @RequestParam(value = "password") String password) throws AccountLockedException, AccountNotFoundException {
        if (userName == null || userName.isBlank() || password == null || password.isBlank()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "用户名和密码不能为空");
        }
        log.info("登录：{}", userName);

        User user = userService.login(userName, password);

        //登录成功后，生成jwt令牌
        Map<String, Object> claims = new HashMap<>();
        claims.put(JwtClaimsConstant.USER_ID, user.getId());
        String token = JwtUtil.createJWT(
                jwtProperties.getUserSecretKey(),
                jwtProperties.getUserTtl(),
                claims);

        boolean admin = accessControlService.isAdmin(user.getId().longValue());
        UserLoginVO userLoginVO = UserLoginVO.builder()
                .id(user.getId())
                .userName(user.getUserName())
                .name(user.getName())
                .token(token)
                .roles(accessControlService.roleCodesOf(user.getId().longValue()))
                .isAdmin(admin)
                .build();
        auditService.allow(user.getId().longValue(), "LOGIN", "USER", String.valueOf(user.getId()), "登录成功");

        return ResultUtils.success(userLoginVO);
    }

    /**
     * 退出
     *
     * @return
     */
    @PostMapping("/logout")
    @Operation(summary = "logout",description = "退出")
    public BaseResponse<String> logout() {
        return ResultUtils.success("退出成功");
    }

    /**
     * 新增
     * @param userDTO
     * @return
     */
    @AdminOnly
    @PostMapping("/addUser")
    @Operation(summary = "logout",description = "新增user")
    public BaseResponse save(@RequestBody UserDTO userDTO){
        log.info("新增员工：{}",userDTO);
        userService.saveUser(userDTO);
        return ResultUtils.success("新增成功");
    }

    /**
     * 员工分页查询
     * @param userPageQueryDTO
     * @return
     */
    @AdminOnly
    @GetMapping("/page")
    @Operation(summary = "page",description = "user分页查询")
    public BaseResponse<PageResult> page(UserPageQueryDTO userPageQueryDTO){
        log.info("员工分页查询，参数为：{}", userPageQueryDTO);
        PageResult pageResult = userService.pageQuery(userPageQueryDTO);
        return ResultUtils.success(pageResult);
    }

    /**
     * 启用禁用员工账号
     * @param status
     * @param id
     * @return
     */
    @AdminOnly
    @PostMapping("/status/{status}")
    @Operation(summary = "status",description = "启用禁用账号")
    public BaseResponse startOrStop(@PathVariable("status") Integer status, @RequestParam("id") Integer id){
        log.info("启用禁用员工账号：{},{}",status,id);
        userService.startOrStop(status,id);
        return ResultUtils.success("禁用成功");
    }

    /**
     * 根据id查询员工信息
     * @param id
     * @return
     */
    @AdminOnly
    @GetMapping("/{id}")
    @Operation(summary = "info",description = "根据id查询user信息")
    public BaseResponse<User> getById(@PathVariable("id") Long id){
        User employee = userService.getById(id);
        return ResultUtils.success(employee);
    }

    /**
     * 编辑员工信息
     * @param user
     * @return
     */
    @AdminOnly
    @PutMapping("/update")
    @Operation(summary = "info",description = "编辑user信息")
    public BaseResponse update(@RequestBody User user){
        log.info("编辑员工信息：{}", user);
        userService.updateById(user);
        return ResultUtils.success("编辑成功");
    }
}
