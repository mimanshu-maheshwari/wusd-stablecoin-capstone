#!/usr/bin/env python3
"""Offline checkpoint rehearsal for the single-node dependency wUSD lab."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess as sp
import time
import urllib.request
from datetime import datetime, timezone

NS = "wusd"

PVC = {
    "bridge-db": "data-bridge-db-0",
    "bank-db": "data-bank-db-0",
    "kafka": "kafka-data-kafka-0",
    "besu": "besu-data-besu-0",
}

DB = {"bridge-db": "wusd", "bank-db": "bank"}
TOPICS = ("fiat.deposited.v1", "fiat.deposited.v1-dlt")

FILES = (
    {"objects.json.age", "checkpoint.json.age"}
    | {v + ".tar.age" for v in PVC.values()}
    | {f"{db}.{suffix}.age" for db in DB.values() for suffix in ("dump", "globals.sql")}
)

RESOURCES = "configmaps,secrets,serviceaccounts,services,networkpolicies,poddisruptionbudgets,deployments,statefulsets,cronjobs"

ADDR = re.compile(r"0x[0-9a-fA-F]{40}")
HASH = re.compile(r"0x[0-9a-fA-F]{64}")
NAME = re.compile(r"[a-z_][a-z0-9_]*")


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def run(cmd, data=None):
    return sp.run(cmd, input=data, stdout=sp.PIPE, check=True).stdout


def jsonbytes(obj):
    return (json.dumps(obj, sort_keys=True, indent=2) + "\n").encode()


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inventory(directory):
    return {
        name: {
            "bytes": (directory / name).stat().st_size,
            "sha256": digest(directory / name),
        }
        for name in sorted(FILES)
    }


def verify(directory, public_key):
    manifest = directory / "manifest.json"
    run(
        [
            "openssl",
            "dgst",
            "-sha256",
            "-verify",
            str(public_key),
            "-signature",
            str(directory / "manifest.sig"),
            str(manifest),
        ]
    )

    document = json.loads(manifest.read_bytes())

    require(document.get("format") == 1, "Unsupported backup format")
    require(set(document["files"]) == FILES, "Unexpected artifact inventory")
    require(document["files"] == inventory(directory), "Artifact integrity mismatch")

    return document


class Cluster:
    def __init__(self, context):
        self.context = context

    def cmd(self, *args):
        return ["kubectl", "--context", self.context, "-n", NS, *args]

    def k(self, *args, data=None):
        return run(self.cmd(*args), data)

    def get(self, resources, *args):
        return json.loads(self.k("get", resources, *args, "-o", "json"))

    def uid(self):
        return self.get("namespace", "kube-system")["metadata"]["uid"]

    def exec(self, workload, *args):
        return self.cmd("exec", workload, "--", *args)

    def psql(self, workload, sql):
        db = DB[workload]

        return self.exec(
            workload + "-0",
            "env",
            "PGOPTIONS=-c timezone=UTC -c DateStyle=ISO,YMD",
            "psql",
            "-X",
            "-qAt",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            db,
            "-d",
            db,
            "-c",
            sql,
        )

    def fenced(self, dependencies=True):
        for obj in self.get("deployments")["items"]:
            require(obj["spec"]["replicas"] == 0, "Deployment still enabled")

        for obj in self.get("cronjobs")["items"]:
            require(obj["spec"].get("suspend") is True, "CronJob still enabled")

        require(not self.get("hpa")["items"], "HPA can restart writers")

        for obj in self.get("jobs")["items"]:
            require(not obj["status"].get("active", 0), "Job still active")

        expected = {name + "-0" for name in PVC} if dependencies else set()
        observed = set()

        for pod in self.get("pods")["items"]:
            if pod["metadata"].get("deletionTimestamp"):
                raise RuntimeError("Pod still terminating")

            if pod["status"].get("phase") in ("Succeeded", "Failed"):
                continue

            name = pod["metadata"]["name"]

            require(name in expected, "Unexpected running pod")

            owners = pod["metadata"].get("ownerReferences", [])

            require(
                any(
                    o["kind"] == "StatefulSet" and o["name"] + "-0" == name
                    for o in owners
                ),
                "Unexpected pod owner",
            )
            require(
                pod["status"].get("phase") == "Running", "Dependency is not running"
            )

            observed.add(name)

        require(observed == expected, "Unexpected dependency pod set")

    def stop_storage(self):
        self.k("scale", "statefulset", *PVC, "--replicas=0")

        deadline = time.monotonic() + 360

        while time.monotonic() < deadline:
            pods = self.get("pods")["items"]

            if all(
                p["status"].get("phase") in ("Succeeded", "Failed")
                and not p["metadata"].get("deletionTimestamp")
                for p in pods
            ):
                self.fenced(False)
                return

            time.sleep(2)

        raise RuntimeError("Storage shutdown exceeded deadline; do not force-delete")


def clean_object(obj):
    kind = obj["kind"]
    m = obj["metadata"]

    if (kind == "ConfigMap" and m["name"] == "kube-root-ca.crt") or (
        kind == "ServiceAccount" and m["name"] == "default"
    ):
        return None

    if kind == "Secret" and obj.get("type") == "kubernetes.io/service-account-token":
        return None

    require(
        not m.get("ownerReferences"),
        "Controller-owned resource requires manual restore",
    )

    result = {k: v for k, v in obj.items() if k not in ("metadata", "status")}
    result["metadata"] = {k: m[k] for k in ("name", "namespace", "labels") if k in m}

    if kind in ("Deployment", "StatefulSet"):
        result["spec"]["replicas"] = 0

    elif kind == "CronJob":
        result["spec"]["suspend"] = True

    elif kind == "Service":
        spec = result["spec"]

        require(
            spec.get("type", "ClusterIP") == "ClusterIP"
            and not spec.get("externalIPs"),
            "External service not allowed in lab",
        )

        if spec.get("clusterIP") != "None":
            spec.pop("clusterIP", None)
            spec.pop("clusterIPs", None)
        else:
            spec["clusterIPs"] = ["None"]

        for key in ("ipFamilies", "ipFamilyPolicy", "healthCheckNodePort"):
            spec.pop(key, None)

    elif kind == "ServiceAccount":
        result.pop("secrets", None)

    return result


def encrypt_bytes(data, path, recipient):
    with path.open("xb") as out:
        sp.run(["age", "-r", recipient], input=data, stdout=out, check=True)


def encrypt_command(cmd, path, recipient):
    with path.open("xb") as out, sp.Popen(cmd, stdout=sp.PIPE) as source:
        enc = sp.run(["age", "-r", recipient], stdin=source.stdout, stdout=out)

        source.stdout.close()

        require(source.wait() == 0 and enc.returncode == 0, "Archive capture failed")


def decrypt(path, identity):
    return run(["age", "-d", "-i", str(identity), str(path)])


def decrypt_to_command(path, identity, cmd):
    with sp.Popen(
        ["age", "-d", "-i", str(identity), str(path)], stdout=sp.PIPE
    ) as source:
        target = sp.run(cmd, stdin=source.stdout)

        source.stdout.close()

        require(source.wait() == 0 and target.returncode == 0, "Archive restore failed")


def command_hash(cmd):
    with sp.Popen(cmd, stdout=sp.PIPE) as source:
        value = hashlib.file_digest(source.stdout, "sha256").hexdigest()

        require(source.wait() == 0, "Database fingerprint query failed")

        return value


def fingerprints(cluster):
    result = {}

    for workload in DB:
        table_sql = "SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename"
        tables = run(cluster.psql(workload, table_sql)).decode().splitlines()

        require("flyway_schema_history" in tables, "Missing migrated database")

        seq_sql = "SELECT sequencename FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename"
        sequences = run(cluster.psql(workload, seq_sql)).decode().splitlines()

        entries = {}

        for table in tables:
            require(NAME.fullmatch(table), "Unexpected SQL identifier")

            sql = f'COPY (SELECT row_to_json(t)::text FROM public."{table}" t ORDER BY row_to_json(t)::text COLLATE "C") TO STDOUT'

            entries["table:" + table] = command_hash(cluster.psql(workload, sql))

        for seq in sequences:
            require(NAME.fullmatch(seq), "Unexpected sequence identifier")

            entries["sequence:" + seq] = command_hash(
                cluster.psql(
                    workload, f'SELECT last_value,is_called FROM public."{seq}"'
                )
            )

        result[workload] = entries

    return result


def kafka_state(cluster):
    def kafka(tool, *args):
        return run(
            cluster.exec(
                "kafka-0",
                "/opt/kafka/bin/" + tool,
                "--bootstrap-server",
                "kafka:9092",
                "--command-config",
                "/etc/kafka-tls/admin.properties",
                *args,
            )
        ).decode()

    state = {"topics": {}, "group": {}}

    for topic in TOPICS:
        description = kafka("kafka-topics.sh", "--describe", "--topic", topic)

        ids = re.findall(r"TopicId:\s*(\S+)", description)

        require(len(ids) == 1, "Topic ID unavailable")

        offsets = {}

        for label, when in (("earliest", "-2"), ("latest", "-1")):
            lines = kafka(
                "kafka-get-offsets.sh", "--topic", topic, "--time", when
            ).splitlines()

            values = {
                p.split(":")[1]: int(p.split(":")[2])
                for p in lines
                if p.startswith(topic + ":")
            }

            require(
                set(values) == {str(i) for i in range(6)}, "Expected six partitions"
            )

            offsets[label] = values

        state["topics"][topic] = {"id": ids[0], **offsets}

    for line in kafka(
        "kafka-consumer-groups.sh", "--describe", "--group", "wusd-bridge"
    ).splitlines():
        p = line.split()

        if len(p) >= 6 and p[0] == "wusd-bridge" and p[1] == TOPICS[0]:
            state["group"][p[2]] = None if p[3] == "-" else int(p[3])

    return state


def rpc(method, params):
    data = jsonbytes({"jsonrpc": "2.0", "id": 1, "method": method, "params": params})

    request = urllib.request.Request(
        "http://127.0.0.1:18545",
        data=data,
        headers={"Content-Type": "application/json"},
    )

    with urllib.request.urlopen(request, timeout=10) as response:
        result = json.load(response)

    require(
        "error" not in result and result.get("result") is not None,
        "RPC evidence unavailable: " + method,
    )

    return result["result"]


def code_hash(code):
    require(
        isinstance(code, str) and code.startswith("0x") and len(code) > 2,
        "Contract code unavailable",
    )

    return hashlib.sha256(bytes.fromhex(code[2:])).hexdigest()


def chain_checkpoint(chain_id, contract, signer, genesis):
    require(
        ADDR.fullmatch(contract) and ADDR.fullmatch(signer) and HASH.fullmatch(genesis),
        "Invalid chain parameters",
    )

    require(int(rpc("eth_chainId", []), 16) == chain_id, "Chain ID mismatch")

    require(
        rpc("eth_getBlockByNumber", ["0x0", False])["hash"].lower() == genesis.lower(),
        "Genesis mismatch",
    )

    block = rpc("eth_getBlockByNumber", ["latest", False])
    number = block["number"]

    return {
        "chain_id": chain_id,
        "contract": contract.lower(),
        "signer": signer.lower(),
        "genesis": genesis.lower(),
        "block": number,
        "block_hash": block["hash"].lower(),
        "code_sha256": code_hash(rpc("eth_getCode", [contract, number])),
        "latest_nonce": int(rpc("eth_getTransactionCount", [signer, "latest"]), 16),
        "pending_nonce": int(rpc("eth_getTransactionCount", [signer, "pending"]), 16),
    }


def compare_chain(expected):
    actual = chain_checkpoint(
        expected["chain_id"],
        expected["contract"],
        expected["signer"],
        expected["genesis"],
    )

    require(
        int(actual["block"], 16) >= int(expected["block"], 16),
        "Chain behind checkpoint",
    )

    anchor = rpc("eth_getBlockByNumber", [expected["block"], False])

    require(
        anchor["hash"].lower() == expected["block_hash"], "Canonical anchor mismatch"
    )

    for field in ("code_sha256", "latest_nonce", "pending_nonce"):
        require(actual[field] == expected[field], "Chain checkpoint mismatch: " + field)

    start = int(expected["block"], 16)
    end = int(actual["block"], 16)

    require(
        end - start <= 2000, "Too many new blocks for local rehearsal; manual review"
    )

    for height in range(start + 1, end + 1):
        require(
            not rpc("eth_getBlockByNumber", [hex(height), False])["transactions"],
            "Post-checkpoint transaction detected",
        )


def helper(cluster, claim, readonly, action):
    name = "dr-volume-helper"

    obj = {
        "apiVersion": "v1",
        "kind": "Pod",
        "metadata": {"name": name},
        "spec": {
            "restartPolicy": "Never",
            "automountServiceAccountToken": False,
            "containers": [
                {
                    "name": "tar",
                    "image": "debian:bookworm-slim",
                    "command": ["sleep", "86400"],
                    "securityContext": {
                        "runAsUser": 0,
                        "allowPrivilegeEscalation": False,
                        "readOnlyRootFilesystem": True,
                    },
                    "volumeMounts": [
                        {"name": "disk", "mountPath": "/volume", "readOnly": readonly}
                    ],
                }
            ],
            "volumes": [
                {
                    "name": "disk",
                    "persistentVolumeClaim": {"claimName": claim, "readOnly": readonly},
                }
            ],
        },
    }

    cluster.k("create", "-f", "-", data=jsonbytes(obj))

    try:
        cluster.k("wait", "--for=condition=Ready", "pod/" + name, "--timeout=180s")

        action(name)

    finally:
        cluster.k("delete", "pod", name, "--wait=true", "--timeout=180s")


def backup(args, cluster):
    cluster.fenced()

    directory = args.directory

    require(not directory.exists(), "Backup directory must be new")

    directory.mkdir(mode=0o700, parents=True)

    objects = []

    for obj in cluster.get(RESOURCES)["items"]:
        clean = clean_object(obj)

        if clean is not None:
            objects.append(clean)

    encrypt_bytes(jsonbytes(objects), directory / "objects.json.age", args.recipient)

    chain = chain_checkpoint(args.chain_id, args.contract, args.signer, args.genesis)

    checkpoint = {
        "chain": chain,
        "db": fingerprints(cluster),
        "kafka": kafka_state(cluster),
    }

    encrypt_bytes(
        jsonbytes(checkpoint), directory / "checkpoint.json.age", args.recipient
    )

    for workload, db in DB.items():
        encrypt_command(
            cluster.exec(workload + "-0", "pg_dump", "-U", db, "-d", db, "-Fc"),
            directory / f"{db}.dump.age",
            args.recipient,
        )

        encrypt_command(
            cluster.exec(workload + "-0", "pg_dumpall", "-U", db, "--globals-only"),
            directory / f"{db}.globals.sql.age",
            args.recipient,
        )

    require(
        checkpoint["db"] == fingerprints(cluster), "Database changed during capture"
    )
    require(checkpoint["kafka"] == kafka_state(cluster), "Kafka changed during capture")

    compare_chain(chain)

    cluster.fenced()
    cluster.stop_storage()

    for claim in PVC.values():
        helper(
            cluster,
            claim,
            True,
            lambda pod: encrypt_command(
                cluster.exec(
                    pod, "tar", "--numeric-owner", "-cpf", "-", "-C", "/volume", "."
                ),
                directory / (claim + ".tar.age"),
                args.recipient,
            ),
        )

    document = {
        "format": 1,
        "source_uid": cluster.uid(),
        "source_context": cluster.context,
        "created_at": datetime.now(timezone.utc).isoformat(),
        "commit": run(["git", "rev-parse", "HEAD"]).decode().strip(),
        "files": inventory(directory),
    }

    (directory / "manifest.json").write_bytes(jsonbytes(document))

    run(
        [
            "openssl",
            "dgst",
            "-sha256",
            "-sign",
            str(args.sign_key),
            "-out",
            str(directory / "manifest.sig"),
            str(directory / "manifest.json"),
        ]
    )

    print("CHECKPOINT SEALED. Source remains stopped.")


def restore(args, cluster):
    document = verify(args.directory, args.public_key)

    require(
        cluster.context == "k3d-wusd-dr" and cluster.uid() != document["source_uid"],
        "Restore requires a distinct lab cluster",
    )

    require(
        NS not in {n["metadata"]["name"] for n in cluster.get("namespaces")["items"]},
        "Target namespace already exists",
    )

    objects = json.loads(decrypt(args.directory / "objects.json.age", args.identity))

    states = {
        obj["metadata"]["name"]: obj for obj in objects if obj["kind"] == "StatefulSet"
    }

    require(set(states) == set(PVC), "Unexpected StatefulSet inventory")

    for obj in objects:
        require(obj["metadata"].get("namespace") == NS, "Unexpected namespace")

        if obj["kind"] in ("Deployment", "StatefulSet"):
            require(obj["spec"]["replicas"] == 0, "Workload is not fenced")

        if obj["kind"] == "CronJob":
            require(obj["spec"].get("suspend") is True, "CronJob not suspended")

    cluster.k("create", "namespace", NS)

    for obj in objects:
        cluster.k("create", "-f", "-", data=jsonbytes(obj))

    for workload, claim in PVC.items():
        templates = states[workload]["spec"]["volumeClaimTemplates"]

        require(
            len(templates) == 1
            and templates[0]["metadata"]["name"] + "-" + workload + "-0" == claim,
            "PVC template mismatch",
        )

        obj = {
            "apiVersion": "v1",
            "kind": "PersistentVolumeClaim",
            "metadata": {"name": claim},
            "spec": templates[0]["spec"],
        }

        cluster.k("create", "-f", "-", data=jsonbytes(obj))

        def extract(pod):
            require(
                not run(cluster.exec(pod, "ls", "-A", "/volume")).strip(),
                "Target disk is not empty",
            )

            command = cluster.cmd(
                "exec",
                "-i",
                pod,
                "--",
                "tar",
                "--numeric-owner",
                "-xpf",
                "-",
                "-C",
                "/volume",
            )

            decrypt_to_command(
                args.directory / (claim + ".tar.age"), args.identity, command
            )

        helper(cluster, claim, False, extract)

    print("VOLUMES RESTORED. All applications and dependencies remain stopped.")


def compare(args, cluster):
    document = verify(args.directory, args.public_key)

    require(
        cluster.context == "k3d-wusd-dr" and cluster.uid() != document["source_uid"],
        "Expected distinct restore cluster",
    )

    cluster.fenced()

    checkpoint = json.loads(
        decrypt(args.directory / "checkpoint.json.age", args.identity)
    )

    require(checkpoint["db"] == fingerprints(cluster), "Database fingerprint mismatch")
    require(
        checkpoint["kafka"] == kafka_state(cluster), "Kafka identity/offset mismatch"
    )

    compare_chain(checkpoint["chain"])

    print("CHECKPOINT MATCH. This is NOT authorization to resume financial processing.")


def main():
    os.umask(0o077)

    parser = argparse.ArgumentParser()

    parser.add_argument("command", choices=("backup", "verify", "restore", "compare"))
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--context")
    parser.add_argument("--recipient")
    parser.add_argument("--identity", type=Path)
    parser.add_argument("--sign-key", type=Path)
    parser.add_argument("--public-key", type=Path)
    parser.add_argument("--chain-id", type=int, default=1337)
    parser.add_argument("--contract")
    parser.add_argument("--signer")
    parser.add_argument("--genesis")

    args = parser.parse_args()

    if args.command == "backup":
        require(
            all(
                (
                    args.context,
                    args.recipient,
                    args.sign_key,
                    args.contract,
                    args.signer,
                    args.genesis,
                )
            ),
            "Missing backup parameters",
        )

        backup(args, Cluster(args.context))

    else:
        require(args.public_key, "Trusted public key is required")

        if args.command == "verify":
            verify(args.directory, args.public_key)

            print("SIGNATURE AND ARTIFACTS VERIFIED")

        else:
            require(
                args.context and args.identity,
                "Restore context and decryption identity required",
            )

            {"restore": restore, "compare": compare}[args.command](
                args, Cluster(args.context)
            )


if __name__ == "__main__":
    main()
