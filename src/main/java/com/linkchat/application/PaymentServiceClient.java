package com.linkchat.application;

import com.linkchat.application.exception.BusinessRuleException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import java.time.Duration;
import java.util.UUID;
import java.util.Map;
import java.math.BigDecimal;
import java.net.URI;

@Component
public class PaymentServiceClient {
    private final RestClient client;
    private final boolean enabled;
    private final String mode;
    public PaymentServiceClient(@Value("${PAYMENTS_ENABLED:false}") boolean enabled,
            @Value("${PAYMENT_SERVICE_URL:}") String baseUrl,
            @Value("${PAYMENT_INTERNAL_SECRET:}") String secret,
            @Value("${PAYMENTS_MODE:test}") String mode) {
        this.enabled=enabled;this.mode=mode;
        if(!enabled){client=null;return;}
        if(baseUrl.isBlank()||secret.length()<32||!java.util.Set.of("test","live").contains(mode))
            throw new IllegalStateException("Payment service configuration is incomplete");
        var uri=URI.create(baseUrl);
        if(!"https".equals(uri.getScheme())&&!("http".equals(uri.getScheme())&&uri.getHost()!=null&&(uri.getHost().endsWith(".railway.internal")||"localhost".equals(uri.getHost()))))
            throw new IllegalStateException("Invalid payment service URL");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));factory.setReadTimeout(Duration.ofSeconds(22));
        client=RestClient.builder().baseUrl(baseUrl).requestFactory(factory).defaultHeader("X-Payment-Key",secret).build();
    }
    public boolean isEnabled(){return enabled;}
    public record Result(boolean paid,String checkoutUrl,String reference,long amountCents,String mode){}
    public boolean isPaid(UUID owner,UUID visitor){
        if(!enabled)return false;
        return request("/internal/v1/status",Map.of("ownerId",owner,"visitorId",visitor)).paid();
    }
    public Result checkout(UUID owner,UUID visitor,BigDecimal price,String email,String code){
        if(!enabled)throw new BusinessRuleException("Paid chats are not available yet.");
        return request("/internal/v1/checkout",Map.of("ownerId",owner,"visitorId",visitor,"amountCents",price.movePointRight(2).longValueExact(),"email",email,"inviteCode",code));
    }
    private Result request(String path,Map<String,Object> body){
        try{
            var result=client.post().uri(path).body(body).retrieve().body(Result.class);
            if(result==null||!mode.equals(result.mode()))throw new BusinessRuleException("Payment verification unavailable");
            if(result.checkoutUrl()!=null){var uri=URI.create(result.checkoutUrl());if(!"https".equals(uri.getScheme())||!"checkout.paystack.com".equals(uri.getHost())||uri.getUserInfo()!=null)throw new BusinessRuleException("Unexpected checkout destination");}
            return result;
        }catch(BusinessRuleException e){throw e;}
        catch(RestClientResponseException e){if(e.getStatusCode().value()==409)throw new BusinessRuleException("The owner's payout account is not ready.");throw new BusinessRuleException("Payment could not be verified. Please retry without making another payment.");}
        catch(Exception e){throw new BusinessRuleException("Payment could not be verified. Please retry without making another payment.");}
    }
}
