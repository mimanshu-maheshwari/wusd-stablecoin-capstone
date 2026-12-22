SELECT
    r.status AS reservation_status,
    o.status AS work_status,
    count(*) AS obligations
FROM signer_nonce_reservation r
JOIN mint_outbox o ON o.id = r.outbox_id
LEFT JOIN mint_verification v ON v.outbox_id = o.id
WHERE r.chain_id = :'chain_id'::bigint
  AND r.signer_address = lower(:'old_signer')
  AND (o.status <> 'VERIFIED' OR v.outbox_id IS NULL)
GROUP BY r.status, o.status
ORDER BY r.status, o.status;

SELECT NOT EXISTS (
    SELECT 1
    FROM signer_nonce_reservation r
    JOIN mint_outbox o ON o.id = r.outbox_id
    LEFT JOIN mint_verification v ON v.outbox_id = o.id
    WHERE r.chain_id = :'chain_id'::bigint
      AND r.signer_address = lower(:'old_signer')
      AND (o.status <> 'VERIFIED' OR v.outbox_id IS NULL)
) AS rotation_candidate;
