import hashlib
import io
import json
import stat
import tempfile
import unittest
import zipfile
from datetime import datetime, timedelta, timezone
from email.utils import format_datetime
from pathlib import Path
from unittest.mock import Mock, patch

from scripts.ci import osv_snapshot


class OsvSnapshotTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.archive = self.root / "snapshot.zip"
        self.output = self.root / "report"
        self.published = (datetime.now(timezone.utc) - timedelta(hours=1)).replace(microsecond=0)

    def record(self, id="EXAMPLE-1", ecosystem="Maven"):
        return json.dumps({
            "id": id,
            "modified": self.published.isoformat(),
            "affected": [{
                "package": {"ecosystem": ecosystem, "name": "example:common"},
                "versions": ["1"],
            }],
        })

    def write_zip(self, entries):
        with zipfile.ZipFile(self.archive, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for name, data in entries:
                archive.writestr(name, data)

    def acquire(self, **kwargs):
        return osv_snapshot.acquire(
            self.output, archive=self.archive, published_at=self.published.isoformat(), **kwargs,
        )

    def test_local_fresh_snapshot_preserves_bytes_and_provenance(self):
        original = self.record()
        self.write_zip([("EXAMPLE-1.json", original)])
        result = self.acquire()

        self.assertEqual("snapshot.zip", result["source"])
        self.assertEqual("local-file", result["source_kind"])
        self.assertEqual("supplied", result["date_source"])
        self.assertEqual(self.published.isoformat().replace("+00:00", "Z"), result["published_at"])
        self.assertEqual(hashlib.sha256(self.archive.read_bytes()).hexdigest(), result["sha256"])
        self.assertEqual(1, result["record_count"])
        self.assertEqual("fresh", result["status"])
        self.assertEqual(original, (self.output / "advisories/EXAMPLE-1.json").read_text())

    def test_stale_snapshot_keeps_provenance(self):
        self.published -= timedelta(days=3)
        self.write_zip([("EXAMPLE-1.json", self.record())])
        result = self.acquire(max_age_hours=24)
        self.assertEqual("stale", result["status"])
        self.assertEqual(1, result["record_count"])

    def test_rejects_missing_and_future_publication_times(self):
        self.write_zip([("EXAMPLE-1.json", self.record())])
        with self.assertRaisesRegex(ValueError, "requires an ISO 8601 UTC"):
            osv_snapshot.acquire(self.output, archive=self.archive)
        self.published = datetime.now(timezone.utc) + timedelta(hours=2)
        with self.assertRaisesRegex(ValueError, "future"):
            self.acquire()
        self.assertFalse((self.output / "advisories").exists())

    def test_rejects_unsafe_and_duplicate_entries_transactionally(self):
        symlink = zipfile.ZipInfo("link.json")
        symlink.external_attr = (stat.S_IFLNK | 0o777) << 16
        for name in ["../escape.json", "/absolute.json", r"..\escape.json", "example-1.json", symlink]:
            with self.subTest(name=name):
                self.write_zip([("EXAMPLE-1.json", self.record()), (name, self.record("EXAMPLE-2"))])
                with self.assertRaisesRegex(ValueError, "regular JSON files|Duplicate advisory filename"):
                    self.acquire()
                self.assertFalse((self.output / "advisories").exists())
                self.assertEqual([], list(self.output.iterdir()))
                self.assertFalse((self.root / "escape.json").exists())

    def test_rejects_corrupt_empty_or_semantically_invalid_archive(self):
        self.archive.write_bytes(b"not a zip")
        with self.assertRaisesRegex(ValueError, "Invalid Maven OSV ZIP"):
            self.acquire()
        self.write_zip([])
        with self.assertRaisesRegex(ValueError, "empty"):
            self.acquire()
        self.write_zip([("entry.json", self.record(ecosystem="Go"))])
        with self.assertRaisesRegex(ValueError, "did not contain Maven records"):
            self.acquire()
        self.write_zip([("entry.json", self.record()), ("copy.json", self.record())])
        with self.assertRaisesRegex(ValueError, "Duplicate advisory ID"):
            self.acquire()
        self.write_zip([("entry.json", '{"id":"duplicate","id":"invalid"}')])
        with self.assertRaisesRegex(ValueError, "duplicate JSON key"):
            self.acquire()
        self.assertFalse((self.output / "advisories").exists())

    def test_enforces_archive_and_expanded_size_limits(self):
        self.write_zip([("EXAMPLE-1.json", self.record())])
        for limit, message in [
            ("MAX_ARCHIVE_BYTES", "compressed size"),
            ("MAX_EXPANDED_BYTES", "expanded size"),
            ("MAX_RECORD_BYTES", "too large"),
        ]:
            with self.subTest(limit=limit), patch.object(osv_snapshot, limit, 10):
                with self.assertRaisesRegex(ValueError, message):
                    self.acquire()
                self.assertFalse((self.output / "advisories").exists())

    def test_existing_advisory_output_is_not_overwritten(self):
        self.write_zip([("EXAMPLE-1.json", self.record())])
        destination = self.output / "advisories"
        destination.mkdir(parents=True)
        marker = destination / "keep.txt"
        marker.write_text("existing")
        with self.assertRaises(FileExistsError):
            self.acquire()
        self.assertEqual("existing", marker.read_text())

    def test_remote_source_uses_last_modified_and_disables_redirects(self):
        self.write_zip([("EXAMPLE-1.json", self.record())])
        response = Mock(status=200)
        response.headers = {"Last-Modified": format_datetime(self.published, usegmt=True)}
        response.geturl.return_value = osv_snapshot.OSV_URL
        response.read.side_effect = io.BytesIO(self.archive.read_bytes()).read
        with patch.object(osv_snapshot, "build_opener") as opener:
            opener.return_value.open.return_value.__enter__.return_value = response
            result = osv_snapshot.acquire(self.output)
            request = opener.return_value.open.call_args.args[0]
            self.assertEqual(osv_snapshot.OSV_URL, request.full_url)
            self.assertEqual(30, opener.return_value.open.call_args.kwargs["timeout"])
            with self.assertRaisesRegex(ValueError, "attempted a redirect"):
                opener.call_args.args[0].redirect_request(
                    request, None, 302, "", {}, "http://example.invalid"
                )

        self.assertEqual("http-last-modified", result["date_source"])
        self.assertEqual("osv-public", result["source_kind"])
        self.assertEqual(self.published.isoformat().replace("+00:00", "Z"), result["published_at"])

    def test_remote_publication_date_is_required(self):
        response = Mock(status=200, headers={})
        response.geturl.return_value = osv_snapshot.OSV_URL
        with patch.object(osv_snapshot, "build_opener") as opener:
            opener.return_value.open.return_value.__enter__.return_value = response
            with self.assertRaisesRegex(ValueError, "omitted Last-Modified"):
                osv_snapshot.acquire(self.output)
        response.read.assert_not_called()
        self.assertFalse((self.output / "advisories").exists())


if __name__ == "__main__":
    unittest.main()
