package com.familyfund.core.storage;

import org.springframework.stereotype.Component;

@Component
public class StorageRegistry {
    private final SupabaseStorageAdapter supabaseStorage;
    private final LocalFileStorageAdapter localStorage;
    private final StorageProperties properties;

    public StorageRegistry(
            SupabaseStorageAdapter supabaseStorage,
            LocalFileStorageAdapter localStorage,
            StorageProperties properties) {
        this.supabaseStorage = supabaseStorage;
        this.localStorage = localStorage;
        this.properties = properties;
    }

    private boolean isLocalProvider() {
        return "local".equalsIgnoreCase(properties.getProvider());
    }

    private boolean isSupabaseConfigured() {
        return properties.getSupabaseUrl() != null
                && properties.getSupabaseUrl().startsWith("https://")
                && properties.getSupabaseServiceKey() != null
                && !properties.getSupabaseServiceKey().isBlank()
                && !properties.getSupabaseServiceKey().startsWith("sb_publishable_");
    }

    public boolean isConfigured() {
        if (isLocalProvider()) {
            return properties.getLocalDir() != null && !properties.getLocalDir().isBlank();
        }
        return isSupabaseConfigured();
    }

    public FileStorage current() {
        if (isLocalProvider()) {
            if (!isConfigured()) {
                throw new IllegalStateException("Local storage requires app.storage.local-dir");
            }
            return localStorage;
        }
        if (!isSupabaseConfigured()) {
            throw new IllegalStateException("Supabase storage requires SUPABASE_URL (HTTPS) and SUPABASE_SERVICE_ROLE_KEY");
        }
        return supabaseStorage;
    }

    public FileStorage get(String provider) {
        if ("LOCAL".equalsIgnoreCase(provider)) {
            if (properties.getLocalDir() == null || properties.getLocalDir().isBlank()) {
                throw new IllegalStateException("Local storage requires app.storage.local-dir");
            }
            return localStorage;
        }
        if ("SUPABASE".equalsIgnoreCase(provider)) {
            if (!isSupabaseConfigured()) {
                throw new IllegalStateException("Supabase storage requires SUPABASE_URL (HTTPS) and SUPABASE_SERVICE_ROLE_KEY");
            }
            return supabaseStorage;
        }
        throw MediaException.unavailable();
    }
}
