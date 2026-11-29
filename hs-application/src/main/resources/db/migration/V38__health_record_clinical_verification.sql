-- Human-in-the-Loop (HITL) clinical verification columns on health_records:
-- Preserves the original AI prediction_label while recording the doctor's verified verdict
-- for clinical agreement monitoring and Active Learning retraining datasets.
ALTER TABLE health_records
    ADD COLUMN IF NOT EXISTS doctor_verified_label VARCHAR(30),
    ADD COLUMN IF NOT EXISTS doctor_verified_by BIGINT REFERENCES user_accounts(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS doctor_verified_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS doctor_verification_note TEXT;

CREATE INDEX IF NOT EXISTS idx_health_record_verified_at
    ON health_records (doctor_verified_at DESC)
    WHERE doctor_verified_label IS NOT NULL;
