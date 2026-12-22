import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import dr


class BackupTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)

        self.path = Path(self.temp.name)
        self.key = self.path / "private.pem"
        self.pub = self.path / "public.pem"

        subprocess.run(
            [
                "openssl",
                "genpkey",
                "-algorithm",
                "RSA",
                "-pkeyopt",
                "rsa_keygen_bits:2048",
                "-out",
                str(self.key),
            ],
            check=True,
            stderr=subprocess.DEVNULL,
        )

        subprocess.run(
            ["openssl", "pkey", "-in", str(self.key), "-pubout", "-out", str(self.pub)],
            check=True,
        )

        for name in dr.FILES:
            (self.path / name).write_bytes(name.encode())

        self.sign()

    def sign(self):
        manifest = self.path / "manifest.json"

        manifest.write_bytes(
            dr.jsonbytes({"format": 1, "files": dr.inventory(self.path)})
        )

        subprocess.run(
            [
                "openssl",
                "dgst",
                "-sha256",
                "-sign",
                str(self.key),
                "-out",
                str(self.path / "manifest.sig"),
                str(manifest),
            ],
            check=True,
        )

    def test_valid(self):
        self.assertEqual(1, dr.verify(self.path, self.pub)["format"])

    def test_modified_artifact(self):
        (self.path / "checkpoint.json.age").write_bytes(b"tampered")

        with self.assertRaisesRegex(RuntimeError, "integrity"):
            dr.verify(self.path, self.pub)

    def test_modified_manifest(self):
        manifest = self.path / "manifest.json"

        manifest.write_bytes(manifest.read_bytes() + b" ")

        with self.assertRaises(subprocess.CalledProcessError):
            dr.verify(self.path, self.pub)


class RecoveryFenceTest(unittest.TestCase):
    def test_deployment_and_cron_are_fenced(self):
        for kind, spec in [
            ("Deployment", {"replicas": 3}),
            ("CronJob", {"suspend": False}),
        ]:
            obj = dr.clean_object(
                {"kind": kind, "metadata": {"name": "test"}, "spec": spec}
            )

            self.assertEqual(
                {"replicas": 0} if kind == "Deployment" else {"suspend": True},
                obj["spec"],
            )

    def test_external_service_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "External service"):
            dr.clean_object(
                {
                    "kind": "Service",
                    "metadata": {"name": "test"},
                    "spec": {"type": "NodePort"},
                }
            )

    def test_wrong_canonical_anchor_rejected(self):
        expected = {
            "chain_id": 1337,
            "contract": "0x" + "1" * 40,
            "signer": "0x" + "2" * 40,
            "genesis": "0x" + "3" * 64,
            "block": "0x10",
            "block_hash": "0x" + "4" * 64,
            "code_sha256": "5" * 64,
            "latest_nonce": 5,
            "pending_nonce": 5,
        }

        with (
            patch.object(dr, "chain_checkpoint", return_value=expected),
            patch.object(dr, "rpc", return_value={"hash": "0x" + "6" * 64}),
        ):
            with self.assertRaisesRegex(RuntimeError, "anchor mismatch"):
                dr.compare_chain(expected)

    def test_post_checkpoint_transaction_rejected(self):
        expected = {
            "chain_id": 1337,
            "contract": "0x" + "1" * 40,
            "signer": "0x" + "2" * 40,
            "genesis": "0x" + "3" * 64,
            "block": "0x10",
            "block_hash": "0x" + "4" * 64,
            "code_sha256": "5" * 64,
            "latest_nonce": 5,
            "pending_nonce": 5,
        }

        actual = {**expected, "block": "0x11"}

        with (
            patch.object(dr, "chain_checkpoint", return_value=actual),
            patch.object(
                dr,
                "rpc",
                side_effect=[
                    {"hash": expected["block_hash"]},
                    {"transactions": ["0x" + "6" * 64]},
                ],
            ),
        ):
            with self.assertRaisesRegex(RuntimeError, "Post-checkpoint transaction"):
                dr.compare_chain(expected)


if __name__ == "__main__":
    unittest.main()
