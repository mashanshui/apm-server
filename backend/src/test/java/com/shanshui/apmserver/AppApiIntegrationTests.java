package com.shanshui.apmserver;

import com.shanshui.apmserver.identity.internal.domain.AppMember;
import com.shanshui.apmserver.identity.internal.domain.AppMemberId;
import com.shanshui.apmserver.identity.internal.domain.AppRole;
import com.shanshui.apmserver.identity.internal.domain.AppUser;
import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import com.shanshui.apmserver.identity.internal.persistence.AppIngestCredentialRepository;
import com.shanshui.apmserver.identity.internal.persistence.AppMemberRepository;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import com.shanshui.apmserver.identity.internal.persistence.ApmAppRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AppApiIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ApmAppRepository appRepository;

    @Autowired
    private AppUserRepository userRepository;

    @Autowired
    private AppMemberRepository memberRepository;

    @Autowired
    private AppIngestCredentialRepository credentialRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void clearApps() {
        memberRepository.deleteAll();
        credentialRepository.deleteAll();
        appRepository.deleteAll();
    }

    @Test
    void createsListsAndUpdatesAppUsingOnlyPackageName() throws Exception {
        MockHttpSession session = login();
        UUID appId = createApp(session, "com.example.mobile");

        mockMvc.perform(get("/api/v1/apps").param("query", "mobile").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].appId").value(appId.toString()))
                .andExpect(jsonPath("$[0].name").value("com.example.mobile"))
                .andExpect(jsonPath("$[0].packageName").value("com.example.mobile"))
                .andExpect(jsonPath("$[0].appKey").doesNotExist())
                .andExpect(jsonPath("$[0].keyDigest").doesNotExist());

        mockMvc.perform(patch("/api/v1/apps/{appId}", appId)
                        .session(session)
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"移动 APM 生产\",\"description\":\"已更新\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appId").value(appId.toString()))
                .andExpect(jsonPath("$.name").value("移动 APM 生产"))
                .andExpect(jsonPath("$.packageName").value("com.example.mobile"));
    }

    @Test
    void createsAppWithNameAndDescriptionWhilePackageNameRemainsOnlyRequiredField() throws Exception {
        MockHttpSession session = login();

        MvcResult result = postApp(session,
                "{\"name\":\"移动 APM\",\"description\":\"用于创建接口测试\","
                        + "\"packageName\":\"com.example.named\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("移动 APM"))
                .andExpect(jsonPath("$.description").value("用于创建接口测试"))
                .andExpect(jsonPath("$.packageName").value("com.example.named"))
                .andExpect(jsonPath("$.appKey").doesNotExist())
                .andReturn();

        UUID appId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .get("appId").asText());
        mockMvc.perform(get("/api/v1/apps/{appId}", appId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("移动 APM"))
                .andExpect(jsonPath("$.description").value("用于创建接口测试"));
    }

    @Test
    void defaultsOptionalCreateFieldsAndRejectsInvalidOptionalValues() throws Exception {
        MockHttpSession session = login();
        postApp(session, "{\"name\":\"  \",\"description\":\"  \","
                        + "\"packageName\":\"com.example.defaults\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("com.example.defaults"))
                .andExpect(jsonPath("$.description").value(org.hamcrest.Matchers.nullValue()));

        postApp(session, "{\"name\":\"" + "n".repeat(101) + "\","
                        + "\"packageName\":\"com.example.longname\"}")
                .andExpect(status().isBadRequest());
        postApp(session, "{\"description\":\"" + "d".repeat(501) + "\","
                        + "\"packageName\":\"com.example.longdescription\"}")
                .andExpect(status().isBadRequest());
    }

    @Test
    void generatesUuidV4AndRejectsDuplicatePackageNameAndInvisibleApp() throws Exception {
        MockHttpSession session = login();
        UUID appId = createApp(session, "com.example.mobile");
        assertEquals(4, appId.version());

        mockMvc.perform(post("/api/v1/apps")
                        .session(session)
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"packageName\":\"com.example.mobile\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PACKAGE_NAME_CONFLICT"));

        UUID missingAppId = UUID.randomUUID();
        mockMvc.perform(get("/api/v1/apps/{appId}", missingAppId).session(session))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("APP_NOT_FOUND"));
    }

    @Test
    void rejectsInvalidPackageNameAndLegacyCreateFields() throws Exception {
        MockHttpSession session = login();
        postApp(session, "{\"packageName\":\"com.Example.mobile\"}")
                .andExpect(status().isBadRequest());
        postApp(session, "{\"packageName\":\"example\"}")
                .andExpect(status().isBadRequest());
        postApp(session, "{\"appId\":\"legacy\",\"packageName\":\"com.example.legacy\"}")
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAppEditFromDeveloperRole() throws Exception {
        MockHttpSession ownerSession = login();
        UUID appId = createApp(ownerSession, "com.example.mobile");

        MockHttpSession developerSession = createMemberAndLogin(appId, AppRole.DEVELOPER, "developer");
        mockMvc.perform(patch("/api/v1/apps/{appId}", appId)
                        .session(developerSession)
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"越权修改\",\"description\":\"\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void ownerCanReadCredentialButDeveloperCannotAndResponseIsNotCached() throws Exception {
        MockHttpSession ownerSession = login();
        UUID appId = createApp(ownerSession, "com.example.mobile");

        mockMvc.perform(get("/api/v1/apps/{appId}/ingest-credential", appId).session(ownerSession))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(header().string("Pragma", "no-cache"))
                .andExpect(jsonPath("$.appId").value(appId.toString()))
                .andExpect(jsonPath("$.packageName").value("com.example.mobile"))
                .andExpect(jsonPath("$.appKey").value(matchesPattern("apm_ak_[A-Za-z0-9_-]{43}")));

        MockHttpSession developerSession = createMemberAndLogin(appId, AppRole.DEVELOPER, "credential-developer");
        mockMvc.perform(get("/api/v1/apps/{appId}/ingest-credential", appId).session(developerSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.appKey").doesNotExist());
    }

    @Test
    void credentialPermissionsCoverAdminViewerNonMemberAndAnonymous() throws Exception {
        MockHttpSession ownerSession = login();
        UUID appId = createApp(ownerSession, "com.example.mobile");

        MockHttpSession adminSession = createMemberAndLogin(appId, AppRole.ADMIN, "admin");
        mockMvc.perform(get("/api/v1/apps/{appId}/ingest-credential", appId).session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appKey").exists());

        MockHttpSession viewerSession = createMemberAndLogin(appId, AppRole.VIEWER, "viewer");
        mockMvc.perform(get("/api/v1/apps/{appId}/ingest-credential", appId).session(viewerSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        MockHttpSession nonMemberSession = createMemberAndLogin(null, null, "nonmember");
        mockMvc.perform(get("/api/v1/apps/{appId}/ingest-credential", appId).session(nonMemberSession))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("APP_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/apps/{appId}/ingest-credential", appId))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void credentialRemainsStableAndDifferentAppsReceiveDifferentKeys() throws Exception {
        MockHttpSession session = login();
        UUID firstAppId = createApp(session, "com.example.mobile");
        UUID secondAppId = createApp(session, "com.example.mobile.two");

        String firstKey = credential(session, firstAppId);
        String secondRead = credential(session, firstAppId);
        String otherKey = credential(session, secondAppId);
        assertEquals(firstKey, secondRead);
        assertNotEquals(firstKey, otherKey);
        assertEquals(2, credentialRepository.count());
    }

    @Test
    void rejectsImmutableAndUnknownAppUpdateFieldsAndOldRoutes() throws Exception {
        MockHttpSession session = login();
        UUID appId = createApp(session, "com.example.mobile");

        mockMvc.perform(patch("/api/v1/apps/{appId}", appId)
                        .session(session)
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"应用\",\"description\":null,\"packageName\":\"com.other.app\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/apps/{appId}", appId)
                        .session(session)
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"应用\",\"unknown\":\"value\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/apps/{appId}", appId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packageName").value("com.example.mobile"));

        mockMvc.perform(get("/api/v1/projects/{appId}", appId).session(session))
                .andExpect(status().isNotFound());
    }

    /** 字段遗漏保留，显式 null/空白清空；重复请求不更新时间。 */
    @Test
    void patchesOnlyPresentFieldsAndPreservesNoopTimestamp() throws Exception {
        // 建立具有描述的应用，逐次验证独立字段更新。
        MockHttpSession session = login();
        UUID id = createApp(session, "com.example.partial");
        update(session, id, "{\"name\":\"原名称\",\"description\":\"原描述\"}").andExpect(status().isOk());
        update(session, id, "{\"name\":\"新名称\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("原描述"));
        update(session, id, "{\"description\":\"新描述\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("新名称"));
        update(session, id, "{\"description\":null}").andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value(org.hamcrest.Matchers.nullValue()));
        update(session, id, "{\"description\":\"复原\"}").andExpect(status().isOk());
        update(session, id, "{\"description\":\"   \"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value(org.hamcrest.Matchers.nullValue()));
        Instant time = appRepository.findById(id).orElseThrow().getUpdatedAt();
        update(session, id, "{}").andExpect(status().isOk());
        update(session, id, "{\"name\":\" 新名称 \",\"description\":null}").andExpect(status().isOk());
        assertEquals(time, appRepository.findById(id).orElseThrow().getUpdatedAt());
    }

    /** 所有非法字段必须原子拒绝，包括默认可能被强制转换的 JSON 类型。 */
    @Test
    void rejectsInvalidPatchAtomically() throws Exception {
        // 比较数据库实体而非响应副本。
        MockHttpSession session = login();
        UUID id = createApp(session, "com.example.atomic");
        Instant time = appRepository.findById(id).orElseThrow().getUpdatedAt();
        for (String invalid : java.util.List.of("{\"name\":null}", "{\"name\":\"  \"}", "{\"name\":17}",
                "{\"name\":true}", "{\"description\":42}", "{\"description\":[]}", "{\"description\":{}}",
                "{\"name\":\"新名称\",\"description\":\"" + "x".repeat(501) + "\"}",
                "{\"name\":\"新名称\",\"appId\":\"other\"}", "{\"appKey\":\"other\"}",
                "{\"packageName\":\"com.other.package\"}", "{\"unknown\":null}")) {
            update(session, id, invalid).andExpect(status().isBadRequest());
            var app = appRepository.findById(id).orElseThrow();
            assertEquals("com.example.atomic", app.getName());
            assertEquals(null, app.getDescription());
            assertEquals(time, app.getUpdatedAt());
        }
    }

    /** 无操作请求也须经过角色与 CSRF 校验；Admin 可部分更新。 */
    @Test
    void checksPermissionsAndCsrfEvenForEmptyPatch() throws Exception {
        // 管理员可改描述，低权限成员连空对象也不能写。
        MockHttpSession owner = login();
        UUID id = createApp(owner, "com.example.roles");
        MockHttpSession admin = createMemberAndLogin(id, AppRole.ADMIN, "partial-admin");
        update(admin, id, "{\"description\":\"管理员描述\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("com.example.roles"));
        for (AppRole role : java.util.List.of(AppRole.DEVELOPER, AppRole.VIEWER)) {
            MockHttpSession member = createMemberAndLogin(id, role, "partial-" + role.name().toLowerCase(java.util.Locale.ROOT));
            update(member, id, "{}").andExpect(status().isForbidden());
            update(member, id, "{\"name\":\"越权\"}").andExpect(status().isForbidden());
        }
        mockMvc.perform(patch("/api/v1/apps/{appId}", id).session(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        assertEquals("管理员描述", appRepository.findById(id).orElseThrow().getDescription());
    }

    /** 构造合法认证与 CSRF 的 PATCH 请求。 */
    private ResultActions update(MockHttpSession session, UUID id, String content) throws Exception {
        return mockMvc.perform(patch("/api/v1/apps/{appId}", id).session(session)
                .with(SecurityMockMvcRequestPostProcessors.csrf()).contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private ResultActions postApp(MockHttpSession session, String content) throws Exception {
        return mockMvc.perform(post("/api/v1/apps")
                        .session(session)
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(content));
    }

    private UUID createApp(MockHttpSession session, String packageName) throws Exception {
        MvcResult result = postApp(session, "{\"packageName\":\"" + packageName + "\"}")
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/api/v1/apps/")))
                .andExpect(jsonPath("$.packageName").value(packageName))
                .andExpect(jsonPath("$.name").value(packageName))
                .andExpect(jsonPath("$.appKey").doesNotExist())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("appId").asText());
    }

    private String credential(MockHttpSession session, UUID appId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/apps/{appId}/ingest-credential", appId).session(session))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("appKey").asText();
    }

    private MockHttpSession login() throws Exception {
        return login("test@example.com", "Test-password-123!");
    }

    private MockHttpSession login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private MockHttpSession createMemberAndLogin(UUID appId, AppRole role, String prefix) throws Exception {
        String email = prefix + "-" + UUID.randomUUID() + "@example.com";
        String password = "Member-password-123!";
        UUID userId = UUID.randomUUID();
        Instant now = Instant.now();
        userRepository.save(new AppUser(userId, email, prefix,
                passwordEncoder.encode(password), UserStatus.ACTIVE, now, now));
        if (appId != null && role != null) {
            memberRepository.save(new AppMember(new AppMemberId(appId, userId), role, now));
        }
        return login(email, password);
    }

    /** 查看者可以读取本应用公开成员，跨应用和匿名请求被拦截。 */
    @Test
    void listsOnlyCurrentMembers() throws Exception {
        // 两个应用仅共享创建者。
        MockHttpSession owner = login();
        // 验证应用隔离。
        UUID app = createApp(owner, "com.example.members");
        // 另一应用无查看者成员关系。
        UUID other = createApp(owner, "com.example.other");
        // 只读账号。
        MockHttpSession viewer = createMemberAndLogin(app, AppRole.VIEWER, "reader");
        // 成员资源路径。
        String path = "/api/v1/apps/{appId}/members";
        mockMvc.perform(get(path, app)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(path, other).session(viewer)).andExpect(status().isNotFound());
        mockMvc.perform(get(path, app).session(viewer)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].role").value("OWNER"))
                .andExpect(jsonPath("$[0].assignable").value(true))
                .andExpect(jsonPath("$[0].length()").value(4))
                .andExpect(jsonPath("$[1].displayName").value("reader"))
                .andExpect(jsonPath("$[1].assignable").value(false));
    }

    /** 生成正式归组路径。 */
    private String tracking(UUID app) {
        return "/api/v1/apps/" + app + "/issues/jvm/resolved-v1/" + "a".repeat(64) + "/tracking";
    }

    /** 使用已登录会话和真实 CSRF 过滤链提交表单。 */
    private ResultActions saveIssue(MockHttpSession session, String path, long version, String state, String fields)
            throws Exception {
        return mockMvc.perform(put(path).session(session).with(SecurityMockMvcRequestPostProcessors.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":" + version + ",\"status\":\"" + state + "\"" + fields + "}"));
    }

    /** H2 自动建表验证权限、隔离、快照与幂等；生产迁移另由 PostgreSQL 容器验证。 */
    @Test
    void tracksFormalIssues() throws Exception {
        // 当前应用及另一应用共享所有者。
        var owner = login();
        // 目标应用。
        var app = createApp(owner, "com.example.issues");
        // 同指纹跨应用隔离。
        var other = createApp(owner, "com.example.isolated");
        // 当前问题。
        var path = tracking(app);
        // 两种不同权限。
        var viewer = createMemberAndLogin(app, AppRole.VIEWER, "issue-reader");
        // 可写成员。
        var dev = createMemberAndLogin(app, AppRole.DEVELOPER, "issue-dev");
        // 候选人列表按角色排序。
        var members = objectMapper.readTree(mockMvc.perform(get("/api/v1/apps/{id}/members", app).session(dev))
                .andReturn().getResponse().getContentAsString());
        // 全量表单含负责人和修复锚点。
        var fields = ",\"assigneeUserId\":\"" + members.get(1).get("userId").asString()
                + "\",\"fixedAppVersion\":\"1.0\",\"fixedVersionCode\":1,\"fixedBuildId\":\"b\",\"note\":\" abc \"";
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(path).session(viewer)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.tracked").value(false)).andExpect(jsonPath("$.status").value("OPEN"));
        mockMvc.perform(put(path).session(dev).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        saveIssue(viewer, path, 0, "OPEN", "").andExpect(status().isForbidden());
        saveIssue(dev, tracking(other), 0, "OPEN", "").andExpect(status().isNotFound());
        mockMvc.perform(get(tracking(other)).session(dev)).andExpect(status().isNotFound());
        saveIssue(dev, path, 0, "OPEN", ",\"assigneeUserId\":\"" + members.get(2).get("userId").asString() + "\"")
                .andExpect(status().isBadRequest());
        saveIssue(owner, tracking(other), 0, "OPEN", fields).andExpect(status().isBadRequest());
        saveIssue(dev, path, 0, "OPEN", ",\"extra\":1").andExpect(status().isBadRequest());
        saveIssue(dev, path.replace("resolved-v1", "tmp-v1"), 0, "OPEN", "").andExpect(status().isBadRequest());
        mockMvc.perform(get(path.replace("resolved-v1", "tmp-v1")).session(dev)).andExpect(status().isBadRequest());
        // 幂等提交前后的时间和历史都不能改变。
        var created = saveIssue(dev, path, 0, "IN_PROGRESS", fields).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.note").value("abc"))
                .andExpect(jsonPath("$.assignee.displayName").value("issue-dev"))
                .andExpect(jsonPath("$.history[0].actor.displayName").value("issue-dev"))
                .andExpect(jsonPath("$.history[0].after.fixedBuildId").value("b"))
                .andReturn().getResponse().getContentAsString();
        assertEquals(created, saveIssue(owner, path, 1, "IN_PROGRESS", fields.replace(" abc ", "abc"))
                .andReturn().getResponse().getContentAsString());
        saveIssue(owner, path, 1, "RESOLVED", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.fixVerification.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.fixVerification.reasons[0]").value("STORE_UNAVAILABLE"));
        mockMvc.perform(get(path).session(viewer))
                .andExpect(jsonPath("$.fixVerification.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.fixVerification.windowFrom").isNotEmpty())
                .andExpect(jsonPath("$.resolvedAt").isNotEmpty()).andExpect(jsonPath("$.assignee").doesNotExist());
        saveIssue(dev, path, 1, "IGNORED", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ISSUE_TRACKING_CONFLICT"));
        saveIssue(dev, path, 2, "OPEN", "").andExpect(jsonPath("$.resolvedAt").doesNotExist())
                .andExpect(jsonPath("$.fixVerification.status").value("NOT_APPLICABLE"))
                .andExpect(jsonPath("$.history[0].before.resolvedAt").isNotEmpty());
        saveIssue(dev, path, 3, "IGNORED", "").andExpect(status().isOk());
        mockMvc.perform(get(path).session(viewer)).andExpect(jsonPath("$.historyTotal").value(4))
                .andExpect(jsonPath("$.history[0].after.status").value("IGNORED"));
        mockMvc.perform(get(tracking(other)).session(owner)).andExpect(jsonPath("$.version").value(0));
        mockMvc.perform(get(path.replace("jvm/resolved-v1", "anr/anr-v1")).session(owner))
                .andExpect(jsonPath("$.version").value(0));
    }

    /** 原负责人降级或退出后必须显式更换，清空重开只写一次审计。 */
    @Test
    void requiresReplacementForUnassignableOwnerOnReopen() throws Exception {
        // 应用与最初有写权限的负责人。
        var owner = login();
        var app = createApp(owner, "com.example.issue.reopen");
        var path = tracking(app);
        var user = UUID.randomUUID();
        var id = new AppMemberId(app,user);
        var now = Instant.now();
        userRepository.save(new AppUser(user,user+"@example.com","原负责人","unused",UserStatus.ACTIVE,now,now));
        memberRepository.save(new AppMember(id,AppRole.DEVELOPER,now));
        // 保存的身份不随角色变化自动清除。
        var fields = ",\"assigneeUserId\":\""+user+"\"";
        saveIssue(owner,path,0,"RESOLVED",fields).andExpect(status().isOk())
                .andExpect(jsonPath("$.assignee.assignable").value(true));
        memberRepository.save(new AppMember(id,AppRole.VIEWER,now));
        mockMvc.perform(get(path).session(owner)).andExpect(jsonPath("$.assignee.active").value(true))
                .andExpect(jsonPath("$.assignee.assignable").value(false));
        saveIssue(owner,path,1,"OPEN",fields).andExpect(status().isBadRequest());
        memberRepository.deleteById(id);
        mockMvc.perform(get(path).session(owner)).andExpect(jsonPath("$.assignee.member").value(false))
                .andExpect(jsonPath("$.assignee.assignable").value(false));
        saveIssue(owner,path,1,"OPEN",",\"assigneeUserId\":null").andExpect(status().isOk())
                .andExpect(jsonPath("$.assignee").doesNotExist()).andExpect(jsonPath("$.resolvedAt").doesNotExist())
                .andExpect(jsonPath("$.historyTotal").value(2)).andExpect(jsonPath("$.status").value("OPEN"));
    }

    /** 禁用的开发者仍有应用成员关系，但不出现在候选中，也不能通过直接请求被指派。 */
    @Test
    void rejectsDisabledIssueAssigneeWithoutChangingHistory() throws Exception {
        // 应用所有者有合法的写权限。
        var owner = login();
        // 独立的测试应用。
        var app = createApp(owner, "com.example.issue.disabled");
        // 保留可写角色以单独验证账号状态。
        UUID disabled = UUID.randomUUID();
        // 注册时间与角色创建时间保持一致。
        Instant now = Instant.now();
        userRepository.save(new AppUser(disabled, disabled + "@example.com", "禁用成员", "unused",
                UserStatus.DISABLED, now, now));
        memberRepository.save(new AppMember(new AppMemberId(app, disabled), AppRole.DEVELOPER, now));
        mockMvc.perform(get("/api/v1/apps/{id}/members", app).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].role").value("OWNER"));
        // 已有版本不得因失败的指派而发生变化。
        String path = tracking(app);
        saveIssue(owner, path, 0, "OPEN", "").andExpect(status().isOk());
        saveIssue(owner, path, 1, "IN_PROGRESS", ",\"assigneeUserId\":\"" + disabled + "\"")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ISSUE_TRACKING"));
        mockMvc.perform(get(path).session(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN")).andExpect(jsonPath("$.assignee").doesNotExist())
                .andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.history.length()").value(1));
    }

    /** 同时争用首次创建与下一版本，再验证长历史截断。 */
    @Test
    void racesIssueWrites() throws Exception {
        // 两个独立会话提交相同版本。
        var owner = login();
        // 正式 ANR 与 JVM 复用同一写入链路。
        var app = createApp(owner, "com.example.races");
        // 管理员具备写权限。
        var admin = createMemberAndLogin(app, AppRole.ADMIN, "issue-admin");
        // 目标历史超过一页。
        var path = tracking(app).replace("jvm/resolved-v1", "anr/anr-v1");
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            for (long version : java.util.List.of(0L, 1L)) {
                // 两个请求同步起跑，内容均不同于上一版本。
                var start = new java.util.concurrent.CyclicBarrier(2);
                // 并发请求结果。
                var results = java.util.List.of(owner, admin).stream().map(session -> pool.submit(() -> {
                    start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    return saveIssue(session, path, version, session == owner ? "OPEN" : "IGNORED",
                            ",\"note\":\"" + version + "\"").andReturn().getResponse().getStatus();
                })).toList();
                assertEquals(java.util.Set.of(200, 409), java.util.Set.of(results.get(0).get(), results.get(1).get()));
            }
        }
        for (int version = 2; version < 51; version++) {
            saveIssue(owner, path, version, "OPEN", ",\"note\":\"" + version + "\"").andExpect(status().isOk());
        }
        mockMvc.perform(get(path).session(owner)).andExpect(jsonPath("$.historyTotal").value(51))
                .andExpect(jsonPath("$.history.length()").value(50))
                .andExpect(jsonPath("$.history[0].after.note").value("50"));
    }
}
