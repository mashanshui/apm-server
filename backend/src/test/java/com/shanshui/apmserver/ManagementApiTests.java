package com.shanshui.apmserver;

import com.shanshui.apmserver.identity.internal.domain.AppUser;
import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import org.junit.jupiter.api.Test;
import com.shanshui.apmserver.identity.internal.application.*;
import com.shanshui.apmserver.identity.internal.domain.*;
import com.shanshui.apmserver.identity.api.*;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.UUID;
import com.shanshui.apmserver.identity.internal.application.PlatformAdminAccess;
import com.shanshui.apmserver.identity.internal.config.AuthProperties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@SpringBootTest
@AutoConfigureMockMvc
class ManagementApiTests {
    /** 网页请求入口。 */
    @Autowired MockMvc mvc;
    /** 合成账号仓储。 */
    @Autowired AppUserRepository users;
    /** 与实际登录共用编码器。 */
    @Autowired PasswordEncoder encoder;

    /** 检查实时配置与账号状态组合。 */
    @Test
    void adminRequiresActiveConfiguredEmail() {
        // 独立配置避免影响其他测试。
        var config = new AuthProperties();
        config.setBootstrapAdminEmail(" TEST@example.com ");
        // 此处只检查纯匹配逻辑。
        var access = new PlatformAdminAccess(config, null, null);
        assertThat(access.matches("test@example.com", UserStatus.ACTIVE)).isTrue();
        assertThat(access.matches("test@example.com", UserStatus.DISABLED)).isFalse();
        config.setBootstrapAdminEmail("");
        assertThat(access.matches("test@example.com", UserStatus.ACTIVE)).isFalse();
    }

    /** 建立登录并核对两种响应的身份。 */
    private MockHttpSession login(String email) throws Exception {
        // 引导账号是唯一管理员。
        boolean admin = email.equals("test@example.com");
        // 模拟浏览器会话。
        var session = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","password":"Test-password-123!"}
                        """.formatted(email)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.platformAdmin").value(admin))
                .andReturn().getRequest().getSession(false);
        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.platformAdmin").value(admin));
        return session;
    }

    /** 创建隔离账号。 */
    private AppUser account() {
        return users.save(new AppUser(UUID.randomUUID(), UUID.randomUUID()+"@example.org", "成员",
                encoder.encode("Test-password-123!"), UserStatus.ACTIVE, Instant.now(), Instant.now()));
    }

    /** 无 JDBC 仓储时仍能撤销两个终端的会话。 */
    @Test
    void guardsSessionAndBusinessRequests() throws Exception {
        login("test@example.com");
        // 普通账号及两个独立终端。
        var user = account();
        var first = login(user.getEmailNormalized());
        var second = login(user.getEmailNormalized());
        user.changeStatus(UserStatus.DISABLED, Instant.now());
        users.save(user);
        mvc.perform(get("/api/v1/session").session(first)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        user.changeStatus(UserStatus.ACTIVE, Instant.now());
        users.save(user);
        mvc.perform(get("/api/v1/apps").session(second)).andExpect(status().isUnauthorized());
        // 仅改密码也要撤销。
        var third = login(user.getEmailNormalized());
        user.resetPassword(encoder.encode("changed-password"), Instant.now());
        users.save(user);
        mvc.perform(get("/api/v1/session").session(third)).andExpect(status().isUnauthorized());
        assertThat(third.isInvalid()).isTrue();
    }

    /** 管理服务与应用创建入口。 */
    @Autowired PlatformUserManagementService platform;
    /** 建立非平台管理员拥有的应用。 */
    @Autowired AppManagementService apps;
    /** 用户路由。 */
    private static final String USERS = "/api/v1/admin/users";

    /** 创建独立应用。 */
    private UUID app(AppUser owner) {
        return apps.create(owner.getId(), new AppCreateRequest("org.test.a" +
                UUID.randomUUID().toString().replace("-", ""))).appId();
    }

    /** 验证数据库唯一约束、名称、状态和长密码边界。 */
    @Test
    void platformLifecycle() {
        // 长密码最后一位也必须参与校验。
        String password = "密".repeat(128);
        var user = platform.create(" Managed@Example.org ", " 成员 ", password);
        assertThat(user.email()).isEqualTo("managed@example.org");
        assertThat(user.displayName()).isEqualTo("成员");
        // 持久化的密码摘要。
        var hash = users.findById(user.id()).orElseThrow().getPasswordHash();
        assertThat(encoder.matches(password, hash)).isTrue();
        assertThat(encoder.matches("密".repeat(127) + "码", hash)).isFalse();
        assertThatThrownBy(() -> platform.create(user.email(), "重复", password))
                .isInstanceOf(ManagementException.class).hasMessage("该邮箱已注册");
        assertThat(platform.rename(user.id(), "改名").displayName()).isEqualTo("改名");
        for (String invalid : new String[]{"short", " 12345678", "12345678 ", " ".repeat(8), "a".repeat(129)}) {
            assertThatThrownBy(() -> platform.reset(user.id(), invalid)).isInstanceOf(InvalidAppInputException.class);
        }
        assertThatThrownBy(() -> platform.status(user.id(), user.id(), UserStatus.DISABLED))
                .isInstanceOf(ManagementException.class);
        // 不同操作者可以停用并恢复账号。
        UUID actor = UUID.randomUUID();
        platform.status(actor, user.id(), UserStatus.DISABLED);
        assertThat(platform.list("MANAGED@", UserStatus.DISABLED, 1, 20).totalItems()).isOne();
        assertThat(platform.status(actor, user.id(), UserStatus.ACTIVE).status()).isEqualTo(UserStatus.ACTIVE);
    }

    /** 逐层验证身份、分页、CSRF、密码撤销与应用隔离。 */
    @Test
    void platformEndpoints() throws Exception {
        // 引导管理员和另一个应用的所有者。
        var admin = login("test@example.com");
        var user = account();
        var client = login(user.getEmailNormalized());
        String target = USERS + "/" + user.getId();
        mvc.perform(get(USERS)).andExpect(status().isUnauthorized());
        // 没有登录态和 CSRF Cookie 时也要触发前端的会话过期处理。
        mvc.perform(post(USERS)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mvc.perform(patch(target + "/status")).andExpect(status().isUnauthorized());
        mvc.perform(get(USERS).session(client)).andExpect(status().isForbidden());
        mvc.perform(post(USERS).session(admin)).andExpect(status().isForbidden());
        mvc.perform(get(USERS+"?size=101").session(admin)).andExpect(status().isBadRequest());
        mvc.perform(get(USERS+"?page=0").session(admin)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/apps/"+app(user)).session(admin)).andExpect(status().isNotFound());
        mvc.perform(post(USERS).session(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"new-account@example.org","displayName":"成员","password":"test12345"}
                        """)).andExpect(status().isCreated()).andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        mvc.perform(get(USERS).session(admin)).andExpect(header().string("Cache-Control","no-store, private"))
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist());
        mvc.perform(patch(target).session(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"displayName":"新名称"}
                        """)).andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("新名称"));
        mvc.perform(patch(target+"/status").session(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"status":"DISABLED"}
                        """)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/session").session(client)).andExpect(status().isUnauthorized());
        platform.status(UUID.randomUUID(), user.getId(), UserStatus.ACTIVE);
        // 恢复后重新登录。
        var next = login(user.getEmailNormalized());
        mvc.perform(post(target+"/reset-password").session(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"password":"another-password"}
                        """)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/apps").session(next)).andExpect(status().isUnauthorized());
    }

    /** 真实管理服务。 */
    @Autowired AppMemberManagementService members;

    /** 验证管理员层级、自操作和重复添加。 */
    @Test
    void memberMatrix() {
        // 独立应用和账号。
        var owner = account();
        var admin = account();
        var target = account();
        UUID id = app(owner);
        members.add(id, owner.getId(), admin.getEmailNormalized(), AppRole.ADMIN);
        for (AppRole forbidden : new AppRole[]{AppRole.ADMIN, AppRole.OWNER}) {
            assertThatThrownBy(() -> members.add(id, admin.getId(), target.getEmailNormalized(), forbidden))
                    .isInstanceOf(AppRoleDeniedException.class);
        }
        members.add(id, admin.getId(), " " + target.getEmailNormalized().toUpperCase() + " ", AppRole.VIEWER);
        assertThatThrownBy(() -> members.add(id, owner.getId(), target.getEmailNormalized(), AppRole.ADMIN))
                .hasMessage("用户已是应用成员");
        assertThatThrownBy(() -> members.add(id, owner.getId(), "missing-abc@example.org", AppRole.ADMIN))
                .hasMessage("用户不存在");
        assertThatThrownBy(() -> members.remove(id, owner.getId(), owner.getId())).hasMessageContaining("自己");
        assertThatThrownBy(() -> members.change(id, admin.getId(), admin.getId(), AppRole.VIEWER))
                .hasMessageContaining("自己");
        assertThatThrownBy(() -> members.remove(id, admin.getId(), owner.getId())).isInstanceOf(AppRoleDeniedException.class);
        assertThatThrownBy(() -> members.change(id, admin.getId(), target.getId(), AppRole.OWNER))
                .isInstanceOf(AppRoleDeniedException.class);
        members.change(id, owner.getId(), target.getId(), AppRole.ADMIN);
        assertThatThrownBy(() -> members.remove(id, admin.getId(), target.getId())).isInstanceOf(AppRoleDeniedException.class);
        members.change(id, owner.getId(), target.getId(), AppRole.OWNER);
        members.change(id, target.getId(), owner.getId(), AppRole.VIEWER);
        members.remove(id, admin.getId(), owner.getId());
        assertThatThrownBy(() -> members.remove(id, admin.getId(), owner.getId())).hasMessage("应用成员不存在");
    }

    /** 平台可以停用唯一所有者，但恢复前管理员不能修改或移除其他成员。 */
    @Test
    void requiresActiveOwnerForMemberEdits() {
        // 独立应用及三个角色。
        var owner = account();
        var admin = account();
        var viewer = account();
        UUID id = app(owner);
        members.add(id, owner.getId(), admin.getEmailNormalized(), AppRole.ADMIN);
        members.add(id, owner.getId(), viewer.getEmailNormalized(), AppRole.VIEWER);
        // 模拟平台停用唯一所有者。
        UUID operator = UUID.randomUUID();
        platform.status(operator, owner.getId(), UserStatus.DISABLED);
        assertThatThrownBy(() -> members.change(id, admin.getId(), viewer.getId(), AppRole.DEVELOPER))
                .isInstanceOf(ManagementException.class).hasMessageContaining("活跃");
        assertThatThrownBy(() -> members.remove(id, admin.getId(), viewer.getId()))
                .isInstanceOf(ManagementException.class).hasMessageContaining("活跃");
        platform.status(operator, owner.getId(), UserStatus.ACTIVE);
        platform.status(operator, viewer.getId(), UserStatus.DISABLED);
        members.remove(id, owner.getId(), viewer.getId());
        assertThat(members.list(id, owner.getId(), null, null, null, 1, 20).totalItems()).isEqualTo(2);
    }

    /** 验证分页、各角色、轻量指派与移除立即生效。 */
    @Test
    void memberEndpoints() throws Exception {
        // 应用、浏览器和目标用户。
        var owner = account();
        var admin = account();
        var target = account();
        var disabled = account();
        var browser = login(owner.getEmailNormalized());
        UUID id = app(owner);
        String path = "/api/v1/apps/" + id + "/members";
        mvc.perform(delete(path + "/" + target.getId())).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mvc.perform(get(path+"/manage").session(login("test@example.com"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("APP_NOT_FOUND"));
        mvc.perform(post(path).session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","role":"ADMIN"}
                        """.formatted(admin.getEmailNormalized()))).andExpect(status().isCreated());
        members.add(id, owner.getId(), target.getEmailNormalized(), AppRole.VIEWER);
        platform.status(owner.getId(), disabled.getId(), UserStatus.DISABLED);
        mvc.perform(post(path).session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","role":"VIEWER"}
                        """.formatted(disabled.getEmailNormalized()))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_DISABLED"));
        // 每次写入重新检查当前角色。
        var manager = login(admin.getEmailNormalized());
        var client = login(target.getEmailNormalized());
        for (var session : new MockHttpSession[]{browser, manager, client}) {
            mvc.perform(get(path+"/manage?size=1").session(session)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control","no-store, private"))
                    .andExpect(jsonPath("$.totalItems").value(3)).andExpect(jsonPath("$.items[0].role").value("OWNER"));
        }
        for (AppRole role : new AppRole[]{AppRole.VIEWER, AppRole.DEVELOPER}) {
            mvc.perform(patch(path+"/"+target.getId()).session(manager).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"role":"%s"}
                            """.formatted(role))).andExpect(status().isOk());
            mvc.perform(get(path+"/manage?role="+role).session(client)).andExpect(jsonPath("$.totalItems").value(1));
            mvc.perform(delete(path+"/"+admin.getId()).session(client).with(csrf())).andExpect(status().isForbidden());
        }
        mvc.perform(delete(path+"/"+target.getId()).session(manager).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(path+"/manage").session(client)).andExpect(status().isNotFound());
        platform.status(owner.getId(), admin.getId(), UserStatus.DISABLED);
        mvc.perform(get(path+"/manage?status=DISABLED").session(browser)).andExpect(jsonPath("$.totalItems").value(1));
        mvc.perform(get(path).session(browser)).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].assignable").value(true)).andExpect(jsonPath("$[0].email").doesNotExist());
    }
}
