package com.linkchat.application.owner;
import com.linkchat.application.FileStorageService; import com.linkchat.application.exception.*; import com.linkchat.domain.model.*; import com.linkchat.domain.repository.AccountRepository; import com.linkchat.infrastructure.persistence.OwnerImageRepositoryFacade;
import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional; import org.springframework.web.multipart.MultipartFile; import java.math.BigDecimal; import java.util.*;
@Service public class OwnerProfileService {
 private final AccountRepository accounts; private final OwnerImageRepositoryFacade images; private final FileStorageService storage;
 public OwnerProfileService(AccountRepository a,OwnerImageRepositoryFacade i,FileStorageService s){accounts=a;images=i;storage=s;}
 @Transactional(readOnly=true) public ProfileView profile(String subject){return view(owner(subject));}
 @Transactional public ProfileView update(String subject,BigDecimal price,List<MultipartFile> files,boolean replaceImages,Boolean paymentEnabled){Account a=owner(subject);if(price==null||price.compareTo(new BigDecimal("25.00"))<0)throw new BusinessRuleException("Minimum chat price is R25.00");if(price.scale()>2)price=price.setScale(2,java.math.RoundingMode.HALF_UP);a.setChatPrice(price);if(paymentEnabled!=null)a.setPaymentEnabled(paymentEnabled);accounts.save(a);if(replaceImages)images.deleteByOwnerId(a.getId());if(files!=null){long count=files.stream().filter(f->f!=null&&!f.isEmpty()).count();if(count>6)throw new BusinessRuleException("Maximum 6 profile images");for(MultipartFile f:files){if(f==null||f.isEmpty())continue;if(f.getContentType()==null||!f.getContentType().startsWith("image/"))throw new BusinessRuleException("Only image files are allowed");String key=storage.store(f);images.save(new OwnerImage(a.getId(),key,f.getOriginalFilename(),f.getContentType()));}}return view(a);}
 @Transactional public ProfileView addBlobImage(String subject,String url){
  Account a=owner(subject);
  java.net.URI uri;
  try { uri=java.net.URI.create(url); } catch(Exception e){throw new BusinessRuleException("Invalid image URL");}
  String host=uri.getHost();
  if(!"https".equalsIgnoreCase(uri.getScheme()) || host==null || !host.endsWith(".public.blob.vercel-storage.com"))
    throw new BusinessRuleException("Image must be hosted on Vercel Blob");
  if(images.findByOwnerId(a.getId()).size()>=6)throw new BusinessRuleException("Maximum 6 profile images");
  images.save(new OwnerImage(a.getId(),url,"profile-image","image/*"));
  return view(a);
 }
 @Transactional public ProfileView removeImage(String subject,String url){
  Account account=owner(subject);
  if(url==null||url.isBlank())throw new BusinessRuleException("Image URL is required");
  OwnerImage image=images.findByOwnerId(account.getId()).stream()
    .filter(item->url.equals(item.getStorageKey())||url.equals("/api/images/"+item.getStorageKey()))
    .findFirst().orElseThrow(()->new ResourceNotFoundException("Image not found on your profile"));
  images.delete(image);
  return view(account);
 }
 @Transactional(readOnly=true) public ProfileView publicProfile(String code){return view(accounts.findByInviteCode(code).orElseThrow(()->new ResourceNotFoundException("Invite link not found")));}
 private Account owner(String s){return accounts.findByAuthSubject(s).orElseThrow(()->new ResourceNotFoundException("Owner profile not created yet"));}
 private ProfileView view(Account a){return new ProfileView(a.getId(),a.getDisplayName(),a.getInviteCode(),a.getChatPrice(),a.isPaymentEnabled(),images.findByOwnerId(a.getId()).stream().map(x->x.getStorageKey().startsWith("https://")?x.getStorageKey():"/api/images/"+x.getStorageKey()).toList());}
 public record ProfileView(UUID ownerId,String displayName,String inviteCode,BigDecimal chatPrice,boolean paymentEnabled,List<String> imageUrls){}
}