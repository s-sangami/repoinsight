package com.repoinsight.backend;

/** Remembers X-GitHub-Delivery ids so a redelivered webhook is processed once. */
public interface WebhookDeliveryStore {

    /** True if this delivery id was not seen before and is now recorded; false for a repeat. */
    boolean claim(String deliveryId);

    /** Forgets a claimed id, used when the work could not be queued so a redelivery can retry. */
    void release(String deliveryId);
}
