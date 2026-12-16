-- Allow LOCAL storage provider again alongside SUPABASE for local/demo deployments.
ALTER TABLE stored_files DROP CONSTRAINT IF EXISTS stored_files_cloud_provider_check;
ALTER TABLE stored_files ADD CONSTRAINT stored_files_provider_check
    CHECK (provider IN ('LOCAL', 'SUPABASE'));
