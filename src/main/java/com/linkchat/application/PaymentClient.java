package com.linkchat.application;

import com.linkchat.application.exception.BusinessRuleException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.time.Duration;
import java.net.URI;
import java.util.Map;
import java.util.UUID;

@Component
public class PaymentClient {
    private final boolean enabled;
    private final RestClient client;
    public PaymentClient(@Value("${PAYMENTS_ENABLED:false}") boolean enabled,
                         @Value("${PAYMENT_SERVICE_URL:}") String url,
                         @Value("${PAYMENT_INTERNAL_SECRET:}") String secret,
                         @Value("${PAYMENTS_MODE:test}") String mode) {
        this.enabled=enabled;
        if (!enabled){client=null;return;}
        // Test-only until live settlement and refunds have been validated.
        if (!"test".equals(mode)||secret.length()<32||!url.startsWith("https://"))
            throw new IllegalStateException("Configure test payment service");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(30));
        client=RestClient.builder().baseUrl(url).requestFactory(factory).defaultHeader("X-Payment-Key",secret).build();
    }
    public record Result(boolean paid,String checkoutUrl,String reference,long amountCents,String mode) {}
    public boolean enabled(){return enabled;}
    public Result checkout(UUID owner,UUID visitor,long cents,String email,String code){
        return request("/internal/v1/checkout",Map.of("ownerId",owner,"visitorId",visitor,"amountCents",cents,"email",email,"inviteCode",code));
    }
    public boolean paid(UUID owner,UUID visitor){
        return enabled&&request("/internal/v1/status",Map.of("ownerId",owner,"visitorId",visitor)).paid();
    }
    private Result request(String path,Map<String,Object> body){
        if(!enabled)throw new BusinessRuleException("Test payments are not enabled yet");
        try{
            Result result=client.post().uri(path).body(body).retrieve().body(Result.class);
            if(result==null||!"test".equals(result.mode()))throw new IllegalStateException("Unexpected payment mode");
            if(result.checkoutUrl()!=null){
                URI uri=URI.create(result.checkoutUrl());
                if(!"https".equals(uri.getScheme())||!"checkout.paystack.com".equals(uri.getHost())||uri.getUserInfo()!=null)
                    throw new IllegalStateException("Unexpected checkout URL");
            }
            return result;
        }catch(org.springframework.web.client.HttpClientErrorException.Conflict e){
            throw new BusinessRuleException("The owner has not configured a payout account yet");
        }catch(Exception e){
            throw new BusinessRuleException("Payment service unavailable or verification pending. Retry safely.");
        }
    }
}
