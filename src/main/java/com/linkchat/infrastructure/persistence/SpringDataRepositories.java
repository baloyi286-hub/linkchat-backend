package com.linkchat.infrastructure.persistence;

import com.linkchat.domain.model.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.*;

interface AccountJpaRepository extends JpaRepository<Account, UUID> {
    Optional<Account> findByInviteCode(String inviteCode);
    Optional<Account> findByAuthSubject(String authSubject);
}
interface OwnerImageJpaRepository extends JpaRepository<OwnerImage, UUID> { List<OwnerImage> findByOwnerId(UUID ownerId); void deleteByOwnerId(UUID ownerId); }
interface VisitorJpaRepository extends JpaRepository<VisitorProfile, UUID> { Optional<VisitorProfile> findByBrowserTokenHash(String hash);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from VisitorProfile v where v.browserTokenHash = :hash")
    Optional<VisitorProfile> findByBrowserTokenHashForUpdate(@Param("hash") String hash);
    List<VisitorProfile> findByAccountId(UUID accountId); }
interface VisitorImageJpaRepository extends JpaRepository<VisitorImage, UUID> { List<VisitorImage> findByVisitorId(UUID visitorId); void deleteByVisitorId(UUID visitorId); }
interface ConversationJpaRepository extends JpaRepository<Conversation, UUID> { Optional<Conversation> findFirstByOwnerIdAndVisitorIdOrderByCreatedAtDescIdDesc(UUID ownerId, UUID visitorId); List<Conversation> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId); List<Conversation> findByVisitorIdInOrderByCreatedAtDesc(Collection<UUID> visitorIds); }
interface ChatMessageJpaRepository extends JpaRepository<ChatMessage, UUID> { List<ChatMessage> findByConversationIdOrderByCreatedAtAsc(UUID conversationId); void deleteByConversationId(UUID conversationId); }
