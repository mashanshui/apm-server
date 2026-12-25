package com.shanshui.apmserver.identity.internal.persistence;

import com.shanshui.apmserver.identity.internal.domain.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.UUID;

public interface AppUserRepository extends JpaRepository<AppUser, UUID> {

    Optional<AppUser> findByEmailNormalized(String emailNormalized);

    /** 仅按主键检查有效性，不加载密码等字段。 */
    boolean existsByIdAndStatusAndSessionVersion(UUID id,
            com.shanshui.apmserver.identity.internal.domain.UserStatus status, long sessionVersion);

    /** 串行化同一账号的改名、启停和重置。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AppUser u where u.id = :id")
    Optional<AppUser> lockUser(UUID id);

    /** 在数据库完成过滤与稳定分页。 */
    @Query("""
            select u from AppUser u where (:status is null or u.status = :status)
            and (:pattern = '%%' or lower(u.emailNormalized) like lower(:pattern) escape '!'
                 or lower(u.displayName) like lower(:pattern) escape '!')
            order by u.createdAt desc, u.id
            """)
    Page<AppUser> search(String pattern, UserStatus status, Pageable pageable);
}
