package com.linkchat.application;

import com.linkchat.application.exception.BusinessRuleException;
import com.linkchat.application.exception.ResourceNotFoundException;
import com.linkchat.domain.model.*;
import com.linkchat.domain.repository.*;
import org.slf4j.Logger; import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional; import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@Service
public class ChatApplicationService {
    private static final Logger log=LoggerFactory.getLogger(ChatApplicationService.class); private static final int MAX_IMAGES=4;
    private final AccountRepository accounts; private final VisitorProfileRepository visitors; private final VisitorImageRepository images; private final ConversationRepository conversations; private final ChatMessageRepository messages; private final TokenService tokens; private final FileStorageService storage;
    public ChatApplicationService(AccountRepository accounts,VisitorProfileRepository visitors,VisitorImageRepository images,ConversationRepository conversations,ChatMessageRepository messages,TokenService tokens,FileStorageService storage){this.accounts=accounts;this.visitors=visitors;this.images=images;this.conversations=conversations;this.messages=messages;this.tokens=tokens;this.storage=storage;}
    private PaymentClient payments;
    @org.springframework.beans.factory.annotation.Autowired
    void configurePayments(PaymentClient payments){this.payments=payments;}
    @Transactional(readOnly=true) public PaymentClient.Result checkout(String inviteCode,String browserToken,String email){
        requireBrowserToken(browserToken);
        var owner=ownerForInvite(inviteCode);
        if(!owner.isPaymentEnabled())throw new BusinessRuleException("This chat does not require payment");
        if(payments==null||!payments.enabled())throw new BusinessRuleException("Test payments are not enabled yet");
        var visitor=visitors.findByBrowserTokenHash(tokens.hash(browserToken))
            .orElseThrow(()->new BusinessRuleException("Complete your profile first"));
        if(conversations.findFirstByOwnerIdAndVisitorIdOrderByCreatedAtDescIdDesc(owner.getId(),visitor.getId()).isPresent())
            throw new BusinessRuleException("Conversation already exists. Reopen the invite to resume.");
        if(email==null||email.isBlank()||email.length()>254)throw new BusinessRuleException("A valid email is required for payment");
        return payments.checkout(owner.getId(),visitor.getId(),owner.getChatPrice().movePointRight(2).longValueExact(),email.trim(),inviteCode);
    }
    public record VisitorView(UUID id,String displayName,List<String> imageUrls){} public record StartView(UUID conversationId,VisitorView visitor,String ownerName){} public record MessageView(UUID id,String senderType,String body,String createdAt){}
    @Transactional public Optional<VisitorView> lookupVisitor(String browserToken,String authSubject){requireBrowserToken(browserToken);return visitors.findByBrowserTokenHash(tokens.hash(browserToken)).map(v->{linkVisitor(v,authSubject);return toVisitor(v);});}
    @Transactional public VisitorView upsertVisitor(String browserToken,String name,List<MultipartFile> files,boolean replaceImages,String authSubject){requireBrowserToken(browserToken);validateName(name);validateImages(files);String tokenHash=tokens.hash(browserToken);VisitorProfile visitor=visitors.findByBrowserTokenHash(tokenHash).orElseGet(()->new VisitorProfile(tokenHash,name.trim()));visitor.rename(name.trim());linkVisitor(visitor,authSubject);visitor=visitors.save(visitor);if(replaceImages)images.deleteByVisitorId(visitor.getId());if(files!=null)for(MultipartFile file:files){if(file==null||file.isEmpty())continue;String key=storage.store(file);images.save(new VisitorImage(visitor.getId(),key,file.getOriginalFilename(),file.getContentType()));}return toVisitor(visitor);}
    @Transactional public Optional<StartView> resumeConversation(String inviteCode,String browserToken,String authSubject){
        requireBrowserToken(browserToken);
        var owner=ownerForInvite(inviteCode);
        return visitors.findByBrowserTokenHash(tokens.hash(browserToken)).flatMap(visitor ->
            conversations.findFirstByOwnerIdAndVisitorIdOrderByCreatedAtDescIdDesc(owner.getId(),visitor.getId())
                .map(conversation -> {
                    linkVisitor(visitor,authSubject);
                    return new StartView(conversation.getId(),toVisitor(visitor),owner.getDisplayName());
                }));
    }
    @Transactional public StartView startConversation(String inviteCode,String browserToken){
        requireBrowserToken(browserToken);
        var owner=ownerForInvite(inviteCode);
        // Serialize starts from this visitor so concurrent tabs cannot create duplicate conversations.
        var visitor=visitors.findByBrowserTokenHashForUpdate(tokens.hash(browserToken))
            .orElseThrow(()->new BusinessRuleException("Complete your profile first"));
        var existing=conversations.findFirstByOwnerIdAndVisitorIdOrderByCreatedAtDescIdDesc(owner.getId(),visitor.getId());
        if(existing.isPresent())return new StartView(existing.get().getId(),toVisitor(visitor),owner.getDisplayName());
        if(owner.isPaymentEnabled()&&(payments==null||!payments.enabled()||!payments.paid(owner.getId(),visitor.getId())))throw new BusinessRuleException("Payment must be verified before this chat can start.");
        var conversation=conversations.save(new Conversation(owner.getId(),visitor.getId()));
        for(VisitorImage photo:images.findByVisitorId(visitor.getId())){
            messages.save(new ChatMessage(conversation.getId(),SenderType.VISITOR,"[photo] /api/images/"+photo.getStorageKey()));
        }
        return new StartView(conversation.getId(),toVisitor(visitor),owner.getDisplayName());
    }
    private Account ownerForInvite(String inviteCode){
        if(inviteCode==null||inviteCode.isBlank())throw new BusinessRuleException("Invite code is required");
        return accounts.findByInviteCode(inviteCode).orElseThrow(()->new ResourceNotFoundException("Invite link not found"));
    }
    @Transactional(readOnly=true) public boolean canAccessConversation(UUID conversationId, String browserToken, String authSubject) {
        var conversation=conversations.findById(conversationId).orElseThrow(()->new ResourceNotFoundException("Conversation not found"));
        if(authSubject!=null&&!authSubject.isBlank()) {
            var account=accounts.findByAuthSubject(authSubject);
            if(account.isPresent() && (account.get().getId().equals(conversation.getOwnerId()) ||
                visitors.findById(conversation.getVisitorId()).map(v->account.get().getId().equals(v.getAccountId())).orElse(false)))return true;
        }
        return browserToken!=null&&!browserToken.isBlank() &&
            visitors.findByBrowserTokenHash(tokens.hash(browserToken))
                .map(v->v.getId().equals(conversation.getVisitorId())).orElse(false);
    }
    @Transactional public MessageView registerTemporaryMedia(UUID conversationId, SenderType sender, String browserToken, String authSubject, String pathname, String name, String type) {
        if(!canAccessConversation(conversationId,browserToken,authSubject))throw new BusinessRuleException("Not a participant in this conversation");
        var conversation=conversations.findById(conversationId).orElseThrow(()->new ResourceNotFoundException("Conversation not found"));
        boolean owner=authSubject!=null&&accounts.findByAuthSubject(authSubject).map(a->a.getId().equals(conversation.getOwnerId())).orElse(false);
        if(sender!=(owner?SenderType.OWNER:SenderType.VISITOR))throw new BusinessRuleException("Sender role mismatch");
        if(pathname==null||!pathname.matches("chat-media/[0-9a-fA-F-]{36}/[0-9a-fA-F-]{36}"))throw new BusinessRuleException("Invalid media path");
        if(!pathname.startsWith("chat-media/"+conversationId+"/"))throw new BusinessRuleException("Media belongs to a different conversation");
        if(type==null||!java.util.Set.of("image/jpeg","image/png","image/webp","image/gif","video/mp4","video/webm","video/quicktime").contains(type))throw new BusinessRuleException("Unsupported media type");
        String safeName=Optional.ofNullable(name).orElse("Media").replace("|","_").replace("\\r","_").replace("\\n","_");
        if(safeName.length()>120)safeName=safeName.substring(0,120);
        return toMessage(messages.save(new ChatMessage(conversationId,sender,"[temporary-media] "+pathname+"|"+safeName+"|"+type)));
    }
    @Transactional(readOnly=true) public boolean isRegisteredTemporaryMedia(UUID conversationId,String pathname) {
        return messages.findByConversationIdOrderByCreatedAtAsc(conversationId).stream()
            .anyMatch(m->m.getBody().startsWith("[temporary-media] "+pathname+"|"));
    }
    @Transactional public MessageView sendAttachment(UUID conversationId,SenderType sender,MultipartFile file) {
        if(conversationId==null||sender==null)throw new BusinessRuleException("Conversation and sender are required");
        conversations.findById(conversationId).orElseThrow(()->new ResourceNotFoundException("Conversation not found"));
        String key=storage.storeAttachment(file);
        String name=Optional.ofNullable(file.getOriginalFilename()).orElse("Attachment").replace("|","_").replace("\\r","_").replace("\\n","_");
        if(name.length()>120)name=name.substring(0,120);
        String type=file.getContentType();
        return toMessage(messages.save(new ChatMessage(conversationId,sender,"[file] /api/attachments/"+key+"|"+name+"|"+type)));
    }
    @Transactional public MessageView send(UUID conversationId,SenderType sender,String body){if(conversationId==null)throw new BusinessRuleException("Conversation id is required");if(sender==null)throw new BusinessRuleException("Sender type is required");if(body==null||body.isBlank())throw new BusinessRuleException("Message is empty");conversations.findById(conversationId).orElseThrow(()->new ResourceNotFoundException("Conversation not found"));return toMessage(messages.save(new ChatMessage(conversationId,sender,body.trim())));}
    @Transactional(readOnly=true) public List<MessageView> history(UUID conversationId){conversations.findById(conversationId).orElseThrow(()->new ResourceNotFoundException("Conversation not found"));return messages.findByConversationIdOrderByCreatedAtAsc(conversationId).stream().map(this::toMessage).toList();}
    @Transactional(readOnly=true) public List<Map<String,Object>> inbox(String inviteCode){var owner=accounts.findByInviteCode(inviteCode).orElseThrow(()->new ResourceNotFoundException("Owner invite code not found"));return conversations.findByOwnerIdOrderByCreatedAtDesc(owner.getId()).stream().map(c->{var visitor=visitors.findById(c.getVisitorId()).orElseThrow(()->new ResourceNotFoundException("Visitor profile not found"));Map<String,Object> item=new LinkedHashMap<>();item.put("conversationId",c.getId());item.put("visitorName",visitor.getDisplayName());item.put("createdAt",c.getCreatedAt());item.put("images",toVisitor(visitor).imageUrls());item.put("hidden",c.isHidden());return item;}).toList();}
    @Transactional(readOnly=true) public List<Map<String,Object>> visitorInbox(UUID accountId){List<UUID> ids=visitors.findByAccountId(accountId).stream().map(VisitorProfile::getId).toList();if(ids.isEmpty())return List.of();return conversations.findByVisitorIdInOrderByCreatedAtDesc(ids).stream().map(c->{var owner=accounts.findById(c.getOwnerId()).orElseThrow(()->new ResourceNotFoundException("Owner not found"));Map<String,Object> item=new LinkedHashMap<>();item.put("conversationId",c.getId());item.put("otherName",owner.getDisplayName());item.put("visitorName",owner.getDisplayName());item.put("createdAt",c.getCreatedAt());item.put("role","VISITOR");item.put("hidden",false);return item;}).toList();}
    private void linkVisitor(VisitorProfile visitor,String authSubject){if(authSubject==null||authSubject.isBlank())return;accounts.findByAuthSubject(authSubject).ifPresent(a->{if(visitor.getAccountId()==null||visitor.getAccountId().equals(a.getId())){visitor.linkAccount(a.getId());visitors.save(visitor);}});}
    private VisitorView toVisitor(VisitorProfile visitor){List<String> urls=images.findByVisitorId(visitor.getId()).stream().map(image->"/api/images/"+image.getStorageKey()).toList();return new VisitorView(visitor.getId(),visitor.getDisplayName(),urls);}
    private MessageView toMessage(ChatMessage m){return new MessageView(m.getId(),m.getSenderType().name(),m.getBody(),m.getCreatedAt().toString());}
    private void requireBrowserToken(String token){if(token==null||token.isBlank())throw new BusinessRuleException("Browser token is required");}
    private void validateName(String name){if(name==null||name.isBlank())throw new BusinessRuleException("Name is required");if(name.trim().length()>100)throw new BusinessRuleException("Name cannot exceed 100 characters");}
    private void validateImages(List<MultipartFile> files){if(files==null)return;if(nonEmptyFileCount(files)>MAX_IMAGES)throw new BusinessRuleException("Maximum 4 images");for(MultipartFile file:files){if(file==null||file.isEmpty())continue;String type=file.getContentType();if(type==null||!type.startsWith("image/"))throw new BusinessRuleException("Only image files are allowed");}}
    private long nonEmptyFileCount(List<MultipartFile> files){return files==null?0:files.stream().filter(f->f!=null&&!f.isEmpty()).count();}
}
