package com.manacommunity.api.payments.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "app.razorpay")
public class RazorpayProperties {
    private boolean enabled = false;
    private String keyId = "";
    private String keySecret = "";
    private String webhookSecret = "";
    private String currency = "INR";
}