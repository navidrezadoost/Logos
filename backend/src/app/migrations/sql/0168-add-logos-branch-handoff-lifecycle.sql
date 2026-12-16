-- P0-016: durable Handoff decisions and explicit acceptance/cancellation.
-- Historical rows get a neutral import event; no unknown actor is inferred.

ALTER TABLE logos_branch_handoff
  ADD COLUMN accepted_at timestamptz NULL,
  ADD COLUMN accepted_by uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  ADD COLUMN cancelled_at timestamptz NULL,
  ADD COLUMN cancelled_by uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE;

CREATE TABLE logos_branch_handoff_event (
  id                 uuid PRIMARY KEY,
  handoff_id         uuid NOT NULL REFERENCES logos_branch_handoff(id) ON DELETE CASCADE,
  actor_id           uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  event_type         text NOT NULL,
  from_status        text NULL,
  to_status          text NULL,
  from_developer_id  uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  to_developer_id    uuid NULL REFERENCES profile(id) ON DELETE SET NULL DEFERRABLE,
  generation         integer NOT NULL,
  source_revn        bigint NOT NULL,
  base_snapshot_id   uuid NULL,
  preview_digest     text NOT NULL,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT logos_branch_handoff_event__type_valid
    CHECK (event_type IN ('legacy-imported', 'created', 'developer-assigned',
                          'developer-reassigned', 'acknowledged', 'accepted',
                          'cancelled', 'artifact-claim-downgraded'))
);

CREATE INDEX logos_branch_handoff_event__handoff__idx
    ON logos_branch_handoff_event (handoff_id, created_at, id);

-- No acceptance actor was recorded before this migration. Keep only the
-- explicit acknowledgment when it belongs to the currently assigned user;
-- otherwise require the handoff to be acknowledged again.
INSERT INTO logos_branch_handoff_event
  (id, handoff_id, actor_id, event_type, from_status, to_status,
   from_developer_id, to_developer_id, generation, source_revn,
   base_snapshot_id, preview_digest, created_at)
SELECT gen_random_uuid(), id, NULL, 'legacy-imported', status,
       CASE WHEN status = 'accepted' AND acknowledged_by = developer_id
            THEN 'acknowledged'
            WHEN status = 'accepted' AND developer_id IS NOT NULL
            THEN 'requested'
            WHEN status = 'accepted' THEN 'draft'
            ELSE status END,
       developer_id, developer_id, generation, source_revn,
       base_snapshot_id, preview_digest, modified_at
  FROM logos_branch_handoff;

UPDATE logos_branch_handoff
   SET status = CASE WHEN acknowledged_by = developer_id THEN 'acknowledged'
                     WHEN developer_id IS NOT NULL THEN 'requested'
                     ELSE 'draft' END,
       acknowledged_at = CASE WHEN acknowledged_by = developer_id
                              THEN acknowledged_at ELSE NULL END,
       acknowledged_by = CASE WHEN acknowledged_by = developer_id
                              THEN acknowledged_by ELSE NULL END,
       accepted_at = NULL,
       accepted_by = NULL
 WHERE status = 'accepted';

-- A string supplied by the old API was never independently verified proof.
INSERT INTO logos_branch_handoff_event
  (id, handoff_id, actor_id, event_type, from_status, to_status,
   from_developer_id, to_developer_id, generation, source_revn,
   base_snapshot_id, preview_digest, created_at)
SELECT gen_random_uuid(), id, NULL, 'artifact-claim-downgraded', status, status,
       developer_id, developer_id, generation, source_revn,
       base_snapshot_id, preview_digest, now()
  FROM logos_branch_handoff
 WHERE artifact_status = 'verified';

UPDATE logos_branch_handoff
   SET artifact_status = 'not-verified'
 WHERE artifact_status = 'verified';
