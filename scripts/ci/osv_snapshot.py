"""Acquire and validate a local or official Maven OSV snapshot."""

import hashlib
import json
import re
import stat
import tempfile
import zipfile
import zlib
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from http.client import HTTPException
from pathlib import Path
from urllib.request import HTTPRedirectHandler, Request, build_opener

OSV_URL = "https://storage.googleapis.com/osv-vulnerabilities/Maven/all.zip"
MAX_ARCHIVE_BYTES = 64 * 1024 * 1024
MAX_RECORD_BYTES = 4 * 1024 * 1024
MAX_EXPANDED_BYTES = 128 * 1024 * 1024
MAX_RECORDS = 20_000
CHUNK_BYTES = 64 * 1024
MEMBER_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]*\.json")
UTC_TIMESTAMP = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|\+00:00)")


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ValueError("The official OSV archive URL attempted a redirect")


def acquire(
    output: Path, *, archive: Path | None = None, published_at: str | None = None,
    max_age_hours: int = 72,
) -> dict:
    """Validate and publish an advisory directory, then return snapshot provenance."""
    if isinstance(max_age_hours, bool) or not isinstance(max_age_hours, int) or max_age_hours <= 0:
        raise ValueError("Snapshot maximum age must be a positive number of hours")
    if archive is None and published_at is not None:
        raise ValueError("Provide a publication time only with a local advisory archive")
    if archive is not None:
        publication = _local_publication_time(published_at)
        if not archive.is_file():
            raise ValueError("The local advisory archive must be a regular file")
        source = archive.name
        source_kind = "local-file"
        date_source = "supplied"
    else:
        source = OSV_URL
        source_kind = "osv-public"
        date_source = "http-last-modified"

    output.mkdir(parents=True, exist_ok=True)
    destination = output / "advisories"
    if destination.exists() or destination.is_symlink():
        raise FileExistsError(f"Advisory output already exists: {destination}")

    with tempfile.TemporaryDirectory(prefix=".osv-", dir=output) as staging:
        temporary = Path(staging)
        payload = temporary / "snapshot.zip"
        if archive is None:
            publication, digest = _download(payload)
        else:
            with archive.open("rb") as incoming:
                digest = _copy_archive(incoming, payload)
        retrieved = datetime.now(timezone.utc)
        age = retrieved - publication
        if age.total_seconds() < 0:
            raise ValueError("Advisory snapshot publication time is in the future")

        records = temporary / "advisories"
        records.mkdir()
        record_count = _extract(payload, records)
        if destination.exists() or destination.is_symlink():
            raise FileExistsError(f"Advisory output already exists: {destination}")
        records.rename(destination)

    return {
        "source": source,
        "source_kind": source_kind,
        "date_source": date_source,
        "published_at": _utc_text(publication),
        "retrieved_at": _utc_text(retrieved),
        "sha256": digest,
        "record_count": record_count,
        "status": "stale" if age.total_seconds() / 3600 > max_age_hours else "fresh",
    }


def _utc_text(value):
    return value.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


def _local_publication_time(value):
    if value is None or not UTC_TIMESTAMP.fullmatch(value):
        raise ValueError("A local advisory archive requires an ISO 8601 UTC publication time")
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError as error:
        raise ValueError("Invalid local advisory archive publication time") from error


def _download(payload):
    request = Request(OSV_URL, headers={"Accept": "application/zip", "Accept-Encoding": "identity"})
    try:
        with build_opener(_NoRedirect()).open(request, timeout=30) as response:
            if response.status != 200 or response.geturl() != OSV_URL:
                raise ValueError("Unexpected response from the official Maven OSV archive URL")
            publication = _publication_header(response.headers.get("Last-Modified"))
            return publication, _copy_archive(response, payload)
    except HTTPException as error:
        raise OSError("Could not read the official Maven OSV archive response") from error


def _publication_header(last_modified):
    if not last_modified:
        raise ValueError("The official Maven OSV archive omitted Last-Modified")
    try:
        publication = parsedate_to_datetime(last_modified)
    except (TypeError, ValueError, OverflowError) as error:
        raise ValueError("The official Maven OSV archive returned an invalid Last-Modified") from error
    if publication.tzinfo is None:
        raise ValueError("OSV Last-Modified did not include a time zone")
    return publication


def _copy_archive(source, payload):
    digest = hashlib.sha256()
    size = 0
    with payload.open("xb") as output:
        while chunk := source.read(CHUNK_BYTES):
            size += len(chunk)
            if size > MAX_ARCHIVE_BYTES:
                raise ValueError("Advisory archive exceeds the compressed size limit")
            digest.update(chunk)
            output.write(chunk)
    return digest.hexdigest()


def _extract(payload, directory):
    try:
        with zipfile.ZipFile(payload) as archive:
            entries = archive.infolist()
            _check_entries(entries)
            ids = set()
            has_maven = False
            for entry in entries:
                with archive.open(entry) as member:
                    data = member.read(MAX_RECORD_BYTES + 1)
                if len(data) > MAX_RECORD_BYTES or len(data) != entry.file_size:
                    raise ValueError(f"Advisory record size exceeds limits or is inconsistent: {entry.filename}")
                advisory_id, is_maven = _validate_record(data, entry.filename)
                if advisory_id in ids:
                    raise ValueError(f"Duplicate advisory ID in snapshot: {advisory_id}")
                ids.add(advisory_id)
                has_maven |= is_maven
                (directory / entry.filename).write_bytes(data)
    except (zipfile.BadZipFile, EOFError, RuntimeError, UnicodeError, zlib.error) as error:
        raise ValueError(f"Invalid Maven OSV ZIP archive: {error}") from error

    if not has_maven:
        raise ValueError("Advisory archive did not contain Maven records")
    return len(ids)


def _check_entries(entries):
    if not entries or len(entries) > MAX_RECORDS:
        raise ValueError("Advisory archive is empty or exceeds the record count limit")
    names = set()
    expanded = 0
    for entry in entries:
        name = entry.orig_filename
        mode = stat.S_IFMT(entry.external_attr >> 16)
        if not MEMBER_NAME.fullmatch(name) or entry.is_dir() or mode not in (0, stat.S_IFREG):
            raise ValueError("Advisory ZIP entries must be regular JSON files with flat names")
        key = name.lower()
        if key in names:
            raise ValueError(f"Duplicate advisory filename in archive: {name}")
        names.add(key)
        if entry.flag_bits & 1 or entry.file_size > MAX_RECORD_BYTES:
            raise ValueError(f"Advisory ZIP member is encrypted or too large: {name}")
        expanded += entry.file_size
        if expanded > MAX_EXPANDED_BYTES:
            raise ValueError("Advisory archive exceeds the expanded size limit")


def _validate_record(data, name):
    try:
        advisory = json.loads(
            data.decode("utf-8"), object_pairs_hook=_unique_keys, parse_constant=_invalid_constant
        )
        if not isinstance(advisory, dict):
            raise ValueError("record must be an object")
        advisory_id = _required_text(advisory, "id")
        _record_time(advisory, "modified")
        if "withdrawn" in advisory:
            _record_time(advisory, "withdrawn")
        affected = advisory.get("affected", [] if "withdrawn" in advisory else None)
        if not isinstance(affected, list):
            raise ValueError("affected must be an array")
        has_maven = False
        for item in affected:
            if not isinstance(item, dict):
                raise ValueError("affected entries must be objects")
            if "package" in item:
                package = item["package"]
                if not isinstance(package, dict):
                    raise ValueError("affected package must be an object")
                ecosystem = _required_text(package, "ecosystem")
                _required_text(package, "name")
                has_maven |= ecosystem == "Maven" or ecosystem.startswith("Maven:")
        return advisory_id, has_maven
    except (ValueError, RecursionError) as error:
        raise ValueError(f"Invalid advisory JSON in {name}: {error}") from error


def _required_text(record, key):
    value = record.get(key)
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"{key} must be a non-blank string")
    return value


def _record_time(record, key):
    text = _required_text(record, key)
    date = datetime.fromisoformat(text.replace("Z", "+00:00"))
    if date.tzinfo is None:
        raise ValueError(f"{key} must include a time zone")


def _unique_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate JSON key {key}")
        result[key] = value
    return result


def _invalid_constant(value):
    raise ValueError(f"invalid JSON number {value}")
