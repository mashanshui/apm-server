package com.shanshui.apmserver;

import com.shanshui.apmserver.identity.api.*;
import com.shanshui.apmserver.identity.internal.application.*;
import com.shanshui.apmserver.identity.internal.domain.*;
import com.shanshui.apmserver.identity.internal.persistence.*;
import com.shanshui.apmserver.identity.internal.security.AccountPasswordEncoder;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagementServiceTests {
    /** 模拟操作者在请求中途停用，目标成为最后一个活跃所有者。 */
    @Test
    void checksRemainingOwnersAfterLock() {
        // 隔离仓储，模拟加锁后看到的状态。
        var apps = mock(ApmAppRepository.class);
        var members = mock(AppMemberRepository.class);
        var service = new AppMemberManagementService(null, apps, members, new AppMembershipService(members));
        // 应用、操作者和目标。
        UUID id = UUID.randomUUID(), actor = UUID.randomUUID(), target = UUID.randomUUID();
        var key = new AppMemberId(id, target);
        when(apps.lockApp(id)).thenReturn(Optional.of(mock(ApmApp.class)));
        when(members.findRole(id, actor)).thenReturn(Optional.of(AppRole.OWNER));
        when(members.findById(key)).thenReturn(Optional.of(new AppMember(key, AppRole.OWNER, Instant.now())));
        assertThatThrownBy(() -> service.remove(id, actor, target)).hasMessageContaining("活跃");
        // 先锁后统计。
        var order = inOrder(apps, members);
        order.verify(apps).lockApp(id);
        order.verify(members).remainingOwners(id, target);
        assertThatThrownBy(() -> service.change(id, actor, target, AppRole.ADMIN)).hasMessageContaining("活跃");
        verify(members, never()).delete(any());
        when(members.findRole(id, actor)).thenReturn(Optional.of(AppRole.OWNER), Optional.of(AppRole.VIEWER));
        assertThatThrownBy(() -> service.remove(id, actor, target)).isInstanceOf(AppRoleDeniedException.class);
    }

    /** 服务层验证新旧密码及版本，不依赖容器。 */
    @Test
    void resetAndDisable() {
        // 账号与事务事件替身。
        var users = mock(AppUserRepository.class);
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);
        var encoder = new AccountPasswordEncoder();
        var service = new PlatformUserManagementService(users, mock(PlatformAdminAccess.class), encoder, events);
        var created = service.create(" A@EXAMPLE.org ", " 账号 ", "test-pass");
        // 获取创建时保存的原始实体。
        var saved = org.mockito.ArgumentCaptor.forClass(AppUser.class);
        verify(users).saveAndFlush(saved.capture());
        var user = saved.getValue();
        when(users.lockUser(created.id())).thenReturn(Optional.of(user));
        assertThat(service.rename(created.id(), "新名称").displayName()).isEqualTo("新名称");
        assertThatThrownBy(() -> service.reset(created.id(), " short ")).isInstanceOf(InvalidAppInputException.class);
        assertThatThrownBy(() -> service.status(created.id(), created.id(), UserStatus.DISABLED))
                .isInstanceOf(ManagementException.class);
        service.reset(created.id(), "next-pass");
        assertThat(encoder.matches("next-pass", user.getPasswordHash())).isTrue();
        assertThat(encoder.matches("test-pass", user.getPasswordHash())).isFalse();
        service.status(UUID.randomUUID(), created.id(), UserStatus.DISABLED);
        service.status(UUID.randomUUID(), created.id(), UserStatus.ACTIVE);
        assertThat(user.getSessionVersion()).isEqualTo(2);
        verify(events, times(2)).publishEvent(new UserSessionInvalidator.Revoked("a@example.org"));
        when(users.saveAndFlush(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("重复"));
        assertThatThrownBy(() -> service.create(created.email(), "甲", "test-pass")).hasMessage("该邮箱已注册");
    }
}
