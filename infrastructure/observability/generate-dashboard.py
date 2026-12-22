import json

panels = [
    ("Bank deposit acceptance rate", 'wusd_ledger_bank_deposits_posted_5m{job="bank"} / 300', "ops"),
    ("Bank Kafka publication rate", 'wusd_ledger_bank_outbox_published_5m{job="bank"} / 300', "ops"),
    ("Verified mint throughput", 'wusd_ledger_mint_verified_5m{job="bridge-ledger"} / 300', "ops"),
    ("Acknowledged payout throughput", 'wusd_ledger_payout_acknowledged_5m{job="bridge-ledger"} / 300', "ops"),
    ("Mint backlog", 'wusd_ledger_mint_backlog{job="bridge-ledger"}', "short"),
    ("Oldest mint obligation", 'wusd_ledger_mint_oldest_age_seconds{job="bridge-ledger"}', "s"),
    ("Payout backlog", 'wusd_ledger_payout_backlog{job="bridge-ledger"}', "short"),
    ("Bank outbox backlog", 'wusd_ledger_bank_outbox_backlog{job="bank"}', "short"),
    ("Kafka consumer lag", 'sum(kafka_consumergroup_lag{consumergroup="wusd-bridge",topic="fiat.deposited.v1"})', "short"),
    ("Executor saturation", 'sum by (workload)(wusd_executor_in_flight) / sum by (workload)(wusd_executor_capacity)', "percentunit"),
    ("Executor rejection rate", 'sum by (workload)(rate(wusd_executor_rejected_total[5m]))', "ops"),
    ("Dependency p95", 'histogram_quantile(0.95,sum by (le,dependency)(rate(wusd_dependency_attempt_seconds_bucket[5m])))', "s"),
    ("Open dependency circuits", 'sum by (name)(resilience4j_circuitbreaker_state{state="open"})', "short"),
    ("Hikari pending connections", 'hikaricp_connections_pending{job=~"bridge|bank"}', "short"),
    ("CPU throttled periods", 'rate(wusd_cgroup_cpu_throttled_periods_total[5m])/clamp_min(rate(wusd_cgroup_cpu_periods_total[5m]),0.001)', "percentunit"),
    ("Container memory usage", 'wusd_cgroup_memory_current_bytes', "bytes"),
    ("Heap usage", 'sum by (pod)(jvm_memory_used_bytes{area="heap",job="bridge"})', "bytes"),
    ("GC pause p95", 'histogram_quantile(0.95,sum by (le)(rate(jvm_gc_pause_seconds_bucket{job="bridge"}[5m])))', "s"),
    ("Independent audit PASS", 'wusd_ledger_audit_latest_pass{job="bridge-ledger"}', "short"),
    ("Independent audit BLOCKED", 'wusd_ledger_audit_latest_blocked{job="bridge-ledger"}', "short"),
    ("Independent audit exceptions", 'wusd_ledger_audit_latest_exceptions{job="bridge-ledger"}', "short"),
    ("Independent audit coverage age", 'time()-wusd_ledger_audit_latest_cutoff_timestamp_seconds{job="bridge-ledger"}', "s"),
    ("Unresolved incidents", 'wusd_ledger_incident_unresolved{job="bridge-ledger"}', "short"),
    ("Uncertain remediation", 'wusd_ledger_remediation_uncertain{job="bridge-ledger"}', "short"),
    ("Ledger sampling health", 'wusd_ledger_sample_success', "short"),
    ("Bridge scrape availability", 'up{job="bridge"}', "short"),
]

dashboard = {
    "uid": "wusd-lesson22",
    "title": "wUSD Financial Processing and Reliability",
    "tags": ["wusd", "lesson22"],
    "schemaVersion": 39,
    "version": 1,
    "refresh": "15s",
    "time": {"from": "now-1h", "to": "now"},
    "timezone": "browser",
    "panels": []
}

for index, (title, expression, unit) in enumerate(panels):
    dashboard["panels"].append({
        "id": index + 1,
        "type": "timeseries",
        "title": title,
        "datasource": {"type": "prometheus", "uid": "prometheus"},
        "gridPos": {"x": (index % 2) * 12, "y": (index // 2) * 8, "w": 12, "h": 8},
        "targets": [{
            "refId": "A",
            "expr": expression,
            "datasource": {"type": "prometheus", "uid": "prometheus"}
        }],
        "fieldConfig": {
            "defaults": {
                "unit": unit,
                "custom": {"drawStyle": "line", "lineWidth": 2, "fillOpacity": 8}
            },
            "overrides": []
        }
    })

print(json.dumps(dashboard, indent=2))
