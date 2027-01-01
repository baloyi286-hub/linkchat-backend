package com.linkchat.interfaces.rest;

import com.linkchat.application.ChatApplicationService;
import com.linkchat.application.FileStorageService;
import com.linkchat.application.OwnerNotificationService;
import com.linkchat.application.exception.BusinessRuleException;
import com.linkchat.application.exception.ResourceNotFoundException;
import com.linkchat.domain.model.SenderType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ChatApplicationService app;
    private final FileStorageService storage;
    private final OwnerNotificationService notifications;

    public ChatController(
            ChatApplicationService app,
            FileStorageService storage,
            OwnerNotificationService notifications) {
        this.app = app;
        this.storage = storage;
        this.notifications = notifications;
    }

    public record TokenRequest(@NotBlank(message = "browserToken is required") String browserToken) {
    }

    public record StartRequest(@NotBlank(message = "browserToken is required") String browserToken) {
    }

    public record SendRequest(
            @NotBlank(message = "senderType is required") String senderType,
            @NotBlank(message = "body is required") String body) {
    }

    public record VisitorNotificationRegistration(
            @NotBlank(message = "browserToken is required") String browserToken,
            @NotBlank(message = "installationId is required") String installationId) {
    }

    @PostMapping("/visitors/lookup")
    public Object lookup(@Valid @RequestBody TokenRequest request, @AuthenticationPrincipal Jwt jwt) {
        return app.lookupVisitor(request.browserToken(), jwt == null ? null : jwt.getSubject())
                .<Object>map(visitor -> Map.of("found", true, "visitor", visitor))
                .orElse(Map.of("found", false));
    }

    @PostMapping(value = "/visitors/profile", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object profile(
            @RequestPart String browserToken,
            @RequestPart String displayName,
            @RequestPart(required = false) List<MultipartFile> images,
            @RequestParam(defaultValue = "false") boolean replaceImages,
            @AuthenticationPrincipal Jwt jwt) {
        return app.upsertVisitor(browserToken, displayName, images, replaceImages, jwt == null ? null : jwt.getSubject());
    }

    @PostMapping("/visitors/notifications")
    public void registerVisitorNotifications(@Valid @RequestBody VisitorNotificationRegistration request) {
        notifications.registerVisitor(request.browserToken(), request.installationId());
    }

    @PostMapping("/invites/{code}/conversations/resume")
    public ResponseEntity<?> resume(@PathVariable String code, @Valid @RequestBody TokenRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        Object result = app.resumeConversation(code, request.browserToken(), jwt == null ? null : jwt.getSubject())
                .<Object>map(conversation -> Map.of("found", true, "conversation", conversation))
                .orElse(Map.of("found", false));
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(result);
    }

    public record CheckoutRequest(@NotBlank String browserToken,@NotBlank @jakarta.validation.constraints.Email String email) {}
    @PostMapping("/invites/{code}/payments/checkout")
    public ResponseEntity<?> checkout(@PathVariable String code,@Valid @RequestBody CheckoutRequest request){
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
            .body(app.checkout(code,request.browserToken(),request.email()));
    }

    @PostMapping("/invites/{code}/conversations")
    public Object start(@PathVariable String code, @Valid @RequestBody StartRequest request) {
        return app.startConversation(code, request.browserToken());
    }

    public record TemporaryMediaRequest(String senderType,String browserToken,String pathname,String name,String contentType) {}
    @PostMapping("/conversations/{id}/media/access")
    public ResponseEntity<?> mediaAccess(@PathVariable UUID id,
            @RequestBody Map<String,String> body,@AuthenticationPrincipal Jwt jwt) {
        boolean allowed=app.canAccessConversation(id,body.get("browserToken"),jwt==null?null:jwt.getSubject());
        return allowed?ResponseEntity.ok(Map.of("allowed",true)):ResponseEntity.status(403).body(Map.of("allowed",false));
    }
    @PostMapping("/conversations/{id}/media/registered")
    public ResponseEntity<?> mediaRegistered(@PathVariable UUID id,@RequestBody Map<String,String> body,
            @AuthenticationPrincipal Jwt jwt) {
        if(!app.canAccessConversation(id,body.get("browserToken"),jwt==null?null:jwt.getSubject()))
            return ResponseEntity.status(403).build();
        return ResponseEntity.ok(Map.of("registered",app.isRegisteredTemporaryMedia(id,body.get("pathname"))));
    }
    @PostMapping("/conversations/{id}/media")
    public Object registerMedia(@PathVariable UUID id,@RequestBody TemporaryMediaRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return app.registerTemporaryMedia(id,parseSenderType(request.senderType()),request.browserToken(),
            jwt==null?null:jwt.getSubject(),request.pathname(),request.name(),request.contentType());
    }

    @GetMapping("/conversations/{id}/messages")
    public Object history(@PathVariable UUID id) {
        return app.history(id);
    }

    @PostMapping("/conversations/{id}/messages")
    public Object send(@PathVariable UUID id, @Valid @RequestBody SendRequest request) {
        return app.send(id, parseSenderType(request.senderType()), request.body());
    }

    @GetMapping("/owners/{inviteCode}/conversations")
    public Object inbox(@PathVariable String inviteCode) {
        return app.inbox(inviteCode);
    }

    @PostMapping(value="/conversations/{id}/attachments",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object sendAttachment(@PathVariable UUID id,@RequestParam String senderType,@RequestPart("file") MultipartFile file){
        return app.sendAttachment(id,parseSenderType(senderType),file);
    }

    @GetMapping("/attachments/{key}")
    public ResponseEntity<Resource> attachment(@PathVariable String key){
        var stored=storage.load(key);
        boolean image=stored.contentType().startsWith("image/");
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,(image?"inline":"attachment")+"; filename=\"linkchat-file\"")
            .header("X-Content-Type-Options","nosniff")
            .contentType(MediaType.parseMediaType(stored.contentType()))
            .body(new ByteArrayResource(stored.bytes()));
    }

    @GetMapping("/images/{key}")
    public ResponseEntity<Resource> image(@PathVariable String key) {
        var image = storage.load(key);
        log.debug("Serving image. key={}", key);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .body(new ByteArrayResource(image.bytes()));
    }

    private SenderType parseSenderType(String value) {
        try {
            return SenderType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            throw new BusinessRuleException("senderType must be OWNER or VISITOR");
        }
    }
}
