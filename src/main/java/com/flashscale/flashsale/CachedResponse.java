package com.flashscale.flashsale;

import tools.jackson.databind.ObjectMapper;

public record CachedResponse(int status, String body, String fingerprint) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public String toJson() {
        return MAPPER.writeValueAsString(this);
    }

    public static CachedResponse fromJson(String json) {
        return MAPPER.readValue(json, CachedResponse.class);
    }
}
