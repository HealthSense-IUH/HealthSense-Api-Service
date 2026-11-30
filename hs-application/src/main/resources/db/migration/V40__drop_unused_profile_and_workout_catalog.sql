-- Approved cleanup: sensitive fields live on user_profiles; workout catalogue,
-- favorites and routines are maintained locally by the mobile application.
-- Keep workout_sessions, user_daily_steps and all legacy consultation evidence.
-- Refuse to discard newly populated sensitive data that was absent in the reviewed dump.
DO $$
BEGIN
    IF to_regclass('public.user_sensitive_data') IS NOT NULL THEN
        IF EXISTS (
            SELECT 1 FROM public.user_sensitive_data
            WHERE citizen_id IS NOT NULL OR bank_account IS NOT NULL
               OR health_insurance_number IS NOT NULL OR health_data IS NOT NULL
               OR biometric_data IS NOT NULL
        ) THEN
            RAISE EXCEPTION 'user_sensitive_data contains populated fields; migrate them to user_profiles before cleanup';
        END IF;
    END IF;
END;
$$;

-- No CASCADE: unexpected dependencies must fail the migration for investigation.
DROP TABLE IF EXISTS public.user_sensitive_data;
DROP TABLE IF EXISTS public.user_favorite_exercises;
DROP TABLE IF EXISTS public.workout_routines;
DROP TABLE IF EXISTS public.workout_exercises;
