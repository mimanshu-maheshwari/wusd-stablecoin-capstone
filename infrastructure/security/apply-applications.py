#!/usr/bin/env python3

import json
import subprocess

NAMESPACE = "wusd"
MGMT_PORT = 9091


def kubectl(*args):
    subprocess.run(["kubectl", "-n", NAMESPACE, *args], check=True)


def patch(kind, name, document, patch_type="strategic"):
    kubectl("patch", kind, name, "--type", patch_type, "-p", json.dumps(document))


def env(name, value):
    return {"name": name, "value": value}


def secret_env(name, secret, key):
    return {"name": name, "valueFrom": {"secretKeyRef": {"name": secret, "key": key}}}


def secret_volume(name, secret):
    return {"name": name, "secret": {"secretName": secret, "defaultMode": 288}}


def mount(name, location):
    return {"name": name, "mountPath": location, "readOnly": True}


def management_probe(path):
    return {"httpGet": {"path": path, "port": "management"}}


def common_environment(profiles):
    return [
        env("SPRING_PROFILES_ACTIVE", profiles),
        secret_env("WUSD_METRICS_TOKEN", "management-auth-l23", "WUSD_METRICS_TOKEN"),
        env("SPRING_FLYWAY_ENABLED", "false"),
    ]


def kafka_environment(secret):
    return [secret_env("KAFKA_TLS_PASSWORD", secret, "password")]


def application_container(name, image, environment, mounts):
    return {
        "name": name,
        "image": image,
        "env": environment,
        "ports": [{"name": "management", "containerPort": MGMT_PORT}],
        "volumeMounts": mounts,
        "startupProbe": management_probe("/actuator/health/liveness"),
        "readinessProbe": management_probe("/actuator/health/readiness"),
        "livenessProbe": management_probe("/actuator/health/liveness"),
    }


profiles = "kubernetes,observability,security,kafka-tls"

bridge_env = (
    common_environment(profiles)
    + kafka_environment("bridge-kafka-tls-l23")
    + [
        env("DB_USER", "wusd_runtime"),
        secret_env("DB_PASSWORD", "bridge-runtime-db-l23", "password"),
        secret_env(
            "WUSD_BANK_OPERATION_TOKEN",
            "bridge-bank-auth-l23",
            "WUSD_BANK_OPERATION_TOKEN",
        ),
    ]
)

bridge = application_container(
    "bridge",
    "wusd-bridge:lesson23",
    bridge_env,
    [mount("kafka-tls", "/etc/kafka-tls"), mount("issuer", "/etc/wusd-identity")],
)

bridge["envFrom"] = [
    {"$patch": "replace"},
    {"configMapRef": {"name": "bridge-config"}},
    {"configMapRef": {"name": "chain-config"}},
    {"secretRef": {"name": "mint-signer"}},
]

patch(
    "deployment",
    "bridge",
    {
        "spec": {
            "template": {
                "spec": {
                    "containers": [bridge],
                    "volumes": [
                        secret_volume("kafka-tls", "bridge-kafka-tls-l23"),
                        {
                            "name": "issuer",
                            "configMap": {"name": "incident-issuer-l23"},
                        },
                    ],
                }
            }
        }
    },
)

bank_env = (
    common_environment(profiles)
    + kafka_environment("bank-kafka-tls-l23")
    + [
        env("BANK_DB_USER", "bank_runtime"),
        secret_env("BANK_DB_PASSWORD", "bank-runtime-db-l23", "password"),
    ]
)

bank = application_container(
    "bank", "wusd-bank:lesson23", bank_env, [mount("kafka-tls", "/etc/kafka-tls")]
)

bank["envFrom"] = [
    {"$patch": "replace"},
    {"configMapRef": {"name": "chain-config"}},
    {"secretRef": {"name": "bank-auth-l23"}},
]

patch(
    "deployment",
    "bank",
    {
        "spec": {
            "template": {
                "spec": {
                    "containers": [bank],
                    "volumes": [secret_volume("kafka-tls", "bank-kafka-tls-l23")],
                }
            }
        }
    },
)

observer = application_container(
    "observer",
    "wusd-bridge:lesson23",
    common_environment("kubernetes,observability,security"),
    [],
)

patch(
    "deployment",
    "bridge-ledger-observer",
    {
        "spec": {
            "template": {
                "spec": {
                    "containers": [observer],
                }
            }
        }
    },
)

audit_env = [
    env("SPRING_PROFILES_ACTIVE", "kubernetes,observability,security"),
    env("DB_USER", "wusd_audit_writer"),
    secret_env("DB_PASSWORD", "audit-runtime-db-l23", "password"),
    secret_env("WUSD_AUDIT_BANK_TOKEN", "audit-bank-auth-l23", "WUSD_AUDIT_BANK_TOKEN"),
]

patch(
    "cronjob",
    "independent-audit",
    {
        "spec": {
            "jobTemplate": {
                "spec": {
                    "template": {
                        "spec": {
                            "securityContext": {
                                "runAsNonRoot": True,
                                "runAsUser": 10001,
                                "runAsGroup": 10001,
                                "seccompProfile": {"type": "RuntimeDefault"},
                            },
                            "containers": [
                                {
                                    "name": "audit",
                                    "image": "wusd-bridge:lesson23",
                                    "env": audit_env,
                                }
                            ],
                        }
                    }
                }
            }
        }
    },
)

for service in ["bridge-metrics", "bank-metrics", "bridge-ledger-observer"]:
    patch(
        "service",
        service,
        {
            "spec": {
                "ports": [
                    {"name": "management", "port": MGMT_PORT, "targetPort": MGMT_PORT}
                ]
            }
        },
        "merge",
    )

patch(
    "deployment",
    "prometheus",
    {
        "spec": {
            "template": {
                "spec": {
                    "securityContext": {"fsGroup": 65534},
                    "containers": [
                        {
                            "name": "prometheus",
                            "volumeMounts": [
                                mount("management-auth", "/etc/wusd-management")
                            ],
                        }
                    ],
                    "volumes": [
                        {
                            "name": "management-auth",
                            "secret": {"secretName": "management-auth-l23"},
                        }
                    ],
                }
            }
        }
    },
)

patch(
    "deployment",
    "kafka-exporter",
    {
        "spec": {
            "template": {
                "spec": {
                    "containers": [
                        {
                            "name": "kafka-exporter",
                            "args": [
                                "--kafka.server=kafka:9092",
                                "--kafka.version=3.6.0",
                                "--topic.filter=^fiat.deposited.v1$",
                                "--group.filter=^wusd-bridge$",
                                "--tls.enabled",
                                "--tls.server-name=kafka",
                                "--tls.ca-file=/etc/kafka-tls/ca.crt",
                                "--tls.cert-file=/etc/kafka-tls/client.crt",
                                "--tls.key-file=/etc/kafka-tls/client.key",
                            ],
                            "volumeMounts": [mount("kafka-tls", "/etc/kafka-tls")],
                        }
                    ],
                    "securityContext": {"fsGroup": 1000},
                    "volumes": [secret_volume("kafka-tls", "exporter-kafka-tls-l23")],
                }
            }
        }
    },
)

print(
    "Lesson 23 application patches applied. Review rollout readiness before resuming financial traffic."
)
