package com.henry.rag.common;

import com.alibaba.fastjson2.JSON;
import com.henry.rag.access.AccessControlService;
import com.henry.rag.annotation.AdminOnly;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.constant.JwtClaimsConstant;
import com.henry.rag.context.BaseContext;
import com.henry.rag.config.JwtProperties;
import com.henry.rag.utils.JwtUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;


/**
 * jwt令牌校验的拦截器
 */
@Component
@Slf4j
public class JwtTokenUserInterceptor implements HandlerInterceptor {

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private AccessControlService accessControlService;

    /**
     * 校验jwt
     *
     * @param request
     * @param response
     * @param handler
     * @return
     * @throws Exception
     */
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        //判断当前拦截到的是Controller的方法还是其他资源
        if (!(handler instanceof HandlerMethod)) {
            //当前拦截到的不是动态方法，直接放行
            return true;
        }

        //1、从请求头中获取令牌
        String token = request.getHeader(jwtProperties.getUserTokenName());

        if (token != null && token.startsWith("Bearer ")) {
            token = token.substring(7); // 去除 "Bearer " 前缀
        }

        //2、校验令牌
        try {
            log.info("jwt校验:{}", token == null || token.length() <= 12 ? token : token.substring(0, 8) + "***" + token.substring(token.length() - 4));
            Claims claims = JwtUtil.parseJWT(jwtProperties.getUserSecretKey(), token);
            Long userId = Long.valueOf(claims.get(JwtClaimsConstant.USER_ID).toString());
            log.info("当前用户的id：{}", userId);
            BaseContext.setCurrentId(userId);
            // 管理员接口校验：@AdminOnly 标注的方法或控制器仅超级管理员可访问
            HandlerMethod handlerMethod = (HandlerMethod) handler;
            boolean adminOnly = handlerMethod.hasMethodAnnotation(AdminOnly.class)
                    || handlerMethod.getBeanType().isAnnotationPresent(AdminOnly.class);
            if (adminOnly && !accessControlService.isAdmin(userId)) {
                response.setStatus(403);
                response.setContentType("application/json;charset=UTF-8");
                BaseResponse<?> body = ResultUtils.error(ErrorCode.NO_AUTH_ERROR, "需要管理员权限");
                response.getWriter().write(JSON.toJSONString(body));
                return false;
            }
            //3、通过，放行
            return true;
        }

        catch (ExpiredJwtException ex) {
            response.setStatus(401);

            return false;
        }
        catch (Exception ex) {
            //4、不通过，响应401状态码
            response.setStatus(401);
            return false;
        }
    }
}
