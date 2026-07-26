-- Stage 6: guarantee that one Step/Tool Call can contribute at most one model-visible result.
-- MySQL UNIQUE keys allow multiple NULL values, so non-tool transcript entries remain unrestricted.
ALTER TABLE agent_transcript
    ADD COLUMN tool_result_call_key VARCHAR(255)
        GENERATED ALWAYS AS (
            CASE WHEN entry_type = 'TOOL_RESULT' THEN call_id ELSE NULL END
        ) STORED,
    ADD UNIQUE KEY uk_agent_transcript_step_tool_result (
        step_id,
        tool_result_call_key
    );
