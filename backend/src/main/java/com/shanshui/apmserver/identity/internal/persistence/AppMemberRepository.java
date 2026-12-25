package com.shanshui.apmserver.identity.internal.persistence;

import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import com.shanshui.apmserver.identity.internal.domain.AppMember;
import com.shanshui.apmserver.identity.internal.domain.AppMemberId;
import com.shanshui.apmserver.identity.internal.domain.AppRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface AppMemberRepository extends JpaRepository<AppMember, AppMemberId> {

    @Query("select m.role from AppMember m where m.id.appId = :appId and m.id.userId = :userId")
    Optional<AppRole> findRole(@Param("appId") UUID appId, @Param("userId") UUID userId);

    /** 仅投影成员显示字段。 */
    String MEMBERS = """
            select u.id as userId, u.displayName as displayName, m.role as role, u.status as status
            from AppMember m join AppUser u on m.id.userId = u.id where m.id.appId = :appId
            """;

    /** 在数据库内排序和截断候选集合。 */
    @Query(MEMBERS + """
            and u.status = 'ACTIVE'
            order by case m.role when 'OWNER' then 0 when 'ADMIN' then 1 when 'DEVELOPER' then 2 else 3 end,
                u.displayName, u.id
            """)
    List<MemberRow> active(@Param("appId") UUID appId, Pageable page);

    /** 单次查询当前应用中指定的成员。 */
    @Query(MEMBERS + " and u.id in :ids")
    List<MemberRow> resolve(@Param("appId") UUID appId, @Param("ids") Set<UUID> ids);

    /** 查询结果只在身份模块内部使用。 */
    interface MemberRow {
        /** 用户标识。 */
        UUID getUserId();
        /** 公开名称。 */
        String getDisplayName();
        /** 应用角色。 */
        AppRole getRole();
        /** 账号状态。 */
        UserStatus getStatus();
    }

    /** 管理列表包含停用账号。 */
    @Query("""
            select new com.shanshui.apmserver.identity.internal.domain.ManagedMember(
                u.id, u.emailNormalized, u.displayName, m.role, u.status, m.createdAt)
            from AppMember m join AppUser u on m.id.userId = u.id
            where m.id.appId = :appId and (:role is null or m.role = :role)
            and (:status is null or u.status = :status)
            and (:pattern = '%%' or lower(u.emailNormalized) like lower(:pattern) escape '!'
                 or lower(u.displayName) like lower(:pattern) escape '!')
            order by case m.role when 'OWNER' then 0 when 'ADMIN' then 1 when 'DEVELOPER' then 2 else 3 end,
                     m.createdAt, u.id
            """)
    org.springframework.data.domain.Page<com.shanshui.apmserver.identity.internal.domain.ManagedMember> manage(
            UUID appId, String pattern, AppRole role, UserStatus status, Pageable pageable);

    /** 必须在应用写锁内统计目标以外的活跃所有者。 */
    @Query("""
            select count(m) from AppMember m join AppUser u on m.id.userId = u.id
            where m.id.appId = :appId and m.role = 'OWNER' and u.status = 'ACTIVE' and u.id <> :excluded
            """)
    long remainingOwners(UUID appId, UUID excluded);
}
