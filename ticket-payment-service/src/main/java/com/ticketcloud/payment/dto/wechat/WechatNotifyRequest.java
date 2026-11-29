package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

public class WechatNotifyRequest {

    private String id;
    @JsonProperty("event_type")
    private String eventType;
    @JsonProperty("resource_type")
    private String resourceType;
    private Resource resource;

    public static class Resource {
        @JsonProperty("original_type")
        private String originalType;
        private String algorithm;
        private String ciphertext;
        @JsonProperty("associated_data")
        private String associatedData;
        private String nonce;

        public Resource() {}

        public Resource(String originalType, String algorithm, String ciphertext,
                        String associatedData, String nonce) {
            this.originalType = originalType;
            this.algorithm = algorithm;
            this.ciphertext = ciphertext;
            this.associatedData = associatedData;
            this.nonce = nonce;
        }

        public String getOriginalType() { return originalType; }
        public void setOriginalType(String originalType) { this.originalType = originalType; }
        public String getAlgorithm() { return algorithm; }
        public void setAlgorithm(String algorithm) { this.algorithm = algorithm; }
        public String getCiphertext() { return ciphertext; }
        public void setCiphertext(String ciphertext) { this.ciphertext = ciphertext; }
        public String getAssociatedData() { return associatedData; }
        public void setAssociatedData(String associatedData) { this.associatedData = associatedData; }
        public String getNonce() { return nonce; }
        public void setNonce(String nonce) { this.nonce = nonce; }
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getResourceType() { return resourceType; }
    public void setResourceType(String resourceType) { this.resourceType = resourceType; }
    public Resource getResource() { return resource; }
    public void setResource(Resource resource) { this.resource = resource; }
}
