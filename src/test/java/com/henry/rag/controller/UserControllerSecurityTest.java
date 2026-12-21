package com.henry.rag.controller;

import com.henry.rag.access.AccessControlService;
import com.henry.rag.access.AuditService;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.QaLog;
import com.henry.rag.entity.User;
import com.henry.rag.pojo.dto.FeedbackRequest;
import com.henry.rag.pojo.dto.PasswordDTO;
import com.henry.rag.rag.RagOrchestrator;
import com.henry.rag.service.ChatSessionService;
import com.henry.rag.service.QaLogService;
import com.henry.rag.service.SensitiveWordService;
import com.henry.rag.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.util.DigestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 安全加固回归：改密越权、登录参数、反馈归属校验。
 */
@ExtendWith(MockitoExtension.class)
class UserControllerSecurityTest {

    @Mock
    private UserService userService;
    @Mock
    private AccessControlService accessControlService;
    @Mock
    private AuditService auditService;
    @InjectMocks
    private UserController userController;

    @AfterEach
    void tearDown() {
        BaseContext.removeCurrentId();
    }

    @Test
    void updatePasswordRejectsChangingAnotherUserWhenNotAdmin() {
        BaseContext.setCurrentId(100L);
        when(accessControlService.isAdmin(100L)).thenReturn(false);
        PasswordDTO dto = new PasswordDTO();
        dto.setId(999);
        dto.setOldPassword("123456");
        dto.setNewPassword("newpass1");
        dto.setConfirmPassword("newpass1");

        BaseResponse<?> resp = userController.updatePassword(dto);

        assertEquals(ErrorCode.NO_AUTH_ERROR.getCode(), resp.getCode());
        verify(userService, never()).getById(anyLong());
        verify(userService, never()).updateById(any());
        verify(auditService).deny(eq(100L), eq("PASSWORD_CHANGE"), eq("USER"), eq("999"), anyString());
    }

    @Test
    void updatePasswordMasksIdToCurrentUserWhenIdMissing() {
        BaseContext.setCurrentId(100L);
        User user = new User();
        user.setId(100);
        user.setPassword(DigestUtils.md5DigestAsHex("oldpass".getBytes()));
        when(userService.getById(100L)).thenReturn(user);
        PasswordDTO dto = new PasswordDTO();
        dto.setOldPassword("oldpass");
        dto.setNewPassword("newpass1");
        dto.setConfirmPassword("newpass1");

        BaseResponse<?> resp = userController.updatePassword(dto);

        assertEquals(0, resp.getCode());
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userService).updateById(captor.capture());
        assertEquals(100, captor.getValue().getId());
        assertEquals(DigestUtils.md5DigestAsHex("newpass1".getBytes()), captor.getValue().getPassword());
        verify(auditService).allow(eq(100L), eq("PASSWORD_CHANGE"), eq("USER"), eq("100"), anyString());
    }

    @Test
    void updatePasswordRejectsWrongOldPasswordAndShortNewPassword() {
        BaseContext.setCurrentId(100L);
        PasswordDTO shortPwd = new PasswordDTO();
        shortPwd.setOldPassword("oldpass");
        shortPwd.setNewPassword("123");
        shortPwd.setConfirmPassword("123");
        assertEquals(ErrorCode.PARAMS_ERROR.getCode(), userController.updatePassword(shortPwd).getCode());
        verify(userService, never()).updateById(any());

        User user = new User();
        user.setId(100);
        user.setPassword(DigestUtils.md5DigestAsHex("oldpass".getBytes()));
        when(userService.getById(100L)).thenReturn(user);
        PasswordDTO wrongOld = new PasswordDTO();
        wrongOld.setOldPassword("bad-old");
        wrongOld.setNewPassword("newpass1");
        wrongOld.setConfirmPassword("newpass1");
        assertTrue(userController.updatePassword(wrongOld).getMessage().contains("旧密码错误"));
        verify(userService, never()).updateById(any());
    }

    @Test
    void loginRejectsBlankCredentialsWithoutQueryingUser() throws Exception {
        BaseResponse<?> resp = userController.login("alice", "");
        assertEquals(ErrorCode.PARAMS_ERROR.getCode(), resp.getCode());
        verify(userService, never()).login(anyString(), anyString());
    }

    @Test
    void feedbackRejectsRatingOthersAnswer() {
        AccessControlService acs = org.mockito.Mockito.mock(AccessControlService.class);
        QaLogService qaLogService = org.mockito.Mockito.mock(QaLogService.class);
        AiRagController controller = new AiRagController(
                org.mockito.Mockito.mock(RagOrchestrator.class),
                org.mockito.Mockito.mock(ChatSessionService.class),
                org.mockito.Mockito.mock(SensitiveWordService.class),
                qaLogService,
                acs);
        BaseContext.setCurrentId(100L);
        when(qaLogService.findById(7L)).thenReturn(QaLog.builder().id(7L).userId(200L).build());
        when(acs.isAdmin(100L)).thenReturn(false);
        FeedbackRequest req = new FeedbackRequest();
        req.setId(7L);
        req.setRating("DOWN");

        BaseResponse<String> resp = controller.feedback(req);

        assertEquals(ErrorCode.NO_AUTH_ERROR.getCode(), resp.getCode());
        verify(qaLogService, never()).feedback(anyLong(), anyString(), any());
    }
}
