ALTER TABLE event_tasks
 ADD COLUMN assignment_response VARCHAR(20),
 ADD COLUMN accepted_at TIMESTAMPTZ,
 ADD COLUMN responded_at TIMESTAMPTZ,
 ADD COLUMN response_member_id VARCHAR(20),
 ADD COLUMN rejection_reason VARCHAR(1000),
 ADD COLUMN progress_percent INTEGER NOT NULL DEFAULT 0 CHECK (progress_percent BETWEEN 0 AND 100),
 ADD COLUMN progress_note VARCHAR(2000),
 ADD COLUMN progress_updated_at TIMESTAMPTZ,
 ADD COLUMN completed_at TIMESTAMPTZ,
 ADD CONSTRAINT ck_task_assignment_response CHECK (assignment_response IS NULL OR assignment_response IN ('Pending','Accepted','Rejected'));

-- Completed is authoritative for legacy percentage; historical completion time stays unknown.
UPDATE event_tasks SET progress_percent=100 WHERE status='Completed';
