-- Project 09: Enforce separation of duties on human approvals at the database layer.
ALTER TABLE ai_approvals
    ADD CONSTRAINT chk_ai_approvals_no_self_decision
        CHECK (status NOT IN ('APPROVED', 'REJECTED') OR decided_by <> requested_by);
