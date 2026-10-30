package com.repoinsight.backend;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Delivery ids kept in memory for a TTL; forgotten on restart. Swap for a JPA table to survive that. */
@Component
public class InMemoryWebhookDeliveryStore implements WebhookDeliveryStore {

    private final Duration ttl;
    private final Map<String, Instant> seen = new ConcurrentHashMap<>();

    public InMemoryWebhookDeliveryStore(@Value("${github.webhook.delivery-ttl:24h}") Duration ttl) {
        this.ttl = ttl;
    }

    @Override
    public boolean claim(String deliveryId) {
        Instant now = Instant.now();
        seen.values().removeIf(at -> at.isBefore(now.minus(ttl)));
        return seen.putIfAbsent(deliveryId, now) == null;
    }

    @Override
    public void release(String deliveryId) {
        seen.remove(deliveryId);
    }
}
